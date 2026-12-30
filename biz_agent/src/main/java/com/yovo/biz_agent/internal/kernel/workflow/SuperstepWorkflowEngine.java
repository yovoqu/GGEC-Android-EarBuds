package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.WorkflowPort;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.workflow.CompensationRecord;
import com.yovo.biz_agent.model.workflow.WorkflowCheckpoint;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowInterrupt;
import com.yovo.biz_agent.model.workflow.WorkflowInterruptException;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunEvent;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;
import com.yovo.biz_agent.spi.WorkflowNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 生产级纯 Java 21 Pregel Superstep 状态图工作流引擎：
 * <ul>
 *   <li>完整 {@link WorkflowRunState} 与 {@link WorkflowNodeState} 双层状态机；</li>
 *   <li>并发扇出/扇入（WAIT_ALL / WAIT_ANY / QUORUM）与 {@code StateReducer} 确定性归约；</li>
 *   <li>条件路由与有界循环（{@code maxSupersteps} 越界安全终止）；</li>
 *   <li>节点级超时与指数退避重试 + Saga 逆序补偿回滚栈；</li>
 *   <li>一等 {@code interrupt()} 原子落盘 + {@code PendingApproval} 桥接 + 跨实例断点续跑；</li>
 *   <li>{@code cancel(runId)} 级联终止在途分支 + {@code forkFromSuperstep} 时间旅行重放。</li>
 * </ul>
 */
public final class SuperstepWorkflowEngine implements WorkflowPort {

    public static final TopicId WORKFLOW_TOPIC = new TopicId("topic.workflow", "lifecycle");

    private static final String TAG = "SuperstepWorkflowEngine";

    private final DurableWorkflowCheckpointStore checkpointStore;
    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private final AgentEventBus eventBus;
    private final AgentFaultPort faultPort;
    private final MemoryApi memoryApi;
    private final WorkflowExecutionContext.ModelInvoker modelInvoker;
    private final WorkflowExecutionContext.ToolInvoker toolInvoker;
    private final WorkflowExecutionContext.SubAgentInvoker subAgentInvoker;

    private final GraphValidator graphValidator = new GraphValidator();
    private final TypedStateReducerEngine reducerEngine = new TypedStateReducerEngine();
    private final WorkflowInterruptBridge interruptBridge;
    private final RetryAndSagaController retryAndSagaController;

    private final ExecutorService workflowExecutor;
    private final ExecutorService branchExecutor;
    private final ExecutorService nodeWorkerExecutor;
    private final boolean ownsExecutors;

    private final ConcurrentHashMap<String, WorkflowDefinition> graphs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ActiveRunControl> activeRuns = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> runLocks = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<EventSubscriptionEntry> eventListeners = new CopyOnWriteArrayList<>();

    private SuperstepWorkflowEngine(@NonNull Builder builder) {
        this.checkpointStore = builder.checkpointStore != null
                ? builder.checkpointStore
                : DurableWorkflowCheckpointStore.inMemory();
        this.clock = builder.clock != null ? builder.clock : System::currentTimeMillis;
        this.logger = builder.logger != null ? builder.logger : AgentLogger.SILENT;
        this.eventBus = builder.eventBus;
        this.faultPort = builder.faultPort != null ? builder.faultPort : AgentFaultPort.NO_OP;
        this.memoryApi = builder.memoryApi != null ? builder.memoryApi : NoOpMemoryApi.INSTANCE;
        this.modelInvoker = builder.modelInvoker != null
                ? builder.modelInvoker
                : req -> {
                    throw new UnsupportedOperationException("ModelInvoker is not configured in workflow engine");
                };
        this.toolInvoker = builder.toolInvoker != null
                ? builder.toolInvoker
                : (toolName, args) -> new ToolOutcome.Failure(
                        "TOOL_UNAVAILABLE", "ToolInvoker is not configured for tool: " + toolName);
        this.subAgentInvoker = builder.subAgentInvoker != null
                ? builder.subAgentInvoker
                : req -> new WorkflowExecutionContext.SubAgentInvocationResult(
                        false, "", Map.of(), "SubAgentInvoker is not configured");

        TypedJsonCheckpointCodec codec = new TypedJsonCheckpointCodec();
        this.interruptBridge = new WorkflowInterruptBridge(codec, builder.approvalPublisher, this.logger);

        if (builder.workflowExecutor != null
                && builder.branchExecutor != null
                && builder.nodeWorkerExecutor != null) {
            this.workflowExecutor = builder.workflowExecutor;
            this.branchExecutor = builder.branchExecutor;
            this.nodeWorkerExecutor = builder.nodeWorkerExecutor;
            this.ownsExecutors = false;
        } else {
            int cpus = Math.max(2, Runtime.getRuntime().availableProcessors());
            this.workflowExecutor = newBoundedPool("wf-loop-", Math.min(4, Math.max(2, cpus)), this.faultPort);
            this.branchExecutor = newBoundedPool("wf-branch-", Math.min(8, Math.max(4, cpus)), this.faultPort);
            this.nodeWorkerExecutor = newBoundedPool("wf-node-", Math.min(8, Math.max(4, cpus)), this.faultPort);
            this.ownsExecutors = true;
        }
        this.retryAndSagaController = new RetryAndSagaController(
                this.nodeWorkerExecutor, this.clock, this.logger, builder.compensationTimeoutMs);
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @Override
    public void registerGraph(@NonNull WorkflowDefinition graph) {
        Objects.requireNonNull(graph, "graph");
        graphValidator.validateOrThrow(graph);
        graphs.put(graph.graphId(), graph);
    }

    @Nullable
    @Override
    public WorkflowDefinition findGraph(@NonNull String graphId) {
        return graphs.get(Objects.requireNonNull(graphId, "graphId"));
    }

    @NonNull
    @Override
    public String start(@NonNull String graphId, @NonNull Map<String, Object> initialInput) {
        WorkflowDefinition graph = requireGraph(graphId);
        return startInternal(graph, Objects.requireNonNull(initialInput, "initialInput"));
    }

    @NonNull
    @Override
    public String start(@NonNull WorkflowDefinition graph, @NonNull Map<String, Object> initialInput) {
        registerGraph(graph);
        return startInternal(graph, Objects.requireNonNull(initialInput, "initialInput"));
    }

    @Override
    public void dispatch(@NonNull String runId, @NonNull WorkflowCommand command) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(command, "command");
        if (command instanceof WorkflowCommand.Resume resumeCmd) {
            resume(runId, resumeCmd);
        } else if (command instanceof WorkflowCommand.Cancel cancelCmd) {
            cancel(runId, cancelCmd.reason());
        }
    }

    @Override
    public void resume(@NonNull String runId, @NonNull WorkflowCommand.Resume command) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(command, "command");

        Object runLock = runLocks.computeIfAbsent(runId, k -> new Object());
        WorkflowDefinition graph;
        WorkflowCheckpoint runningCheckpoint;
        WorkflowInterrupt pending;
        ActiveRunControl control;
        Map<String, Map<Integer, Object>> updatedResumeValues;
        WorkflowCheckpoint.ParallelForkCheckpoint forkCheckpoint;

        synchronized (runLock) {
            WorkflowCheckpoint latest = checkpointStore.loadLatest(runId);
            if (latest == null) {
                throw new IllegalArgumentException("Workflow checkpoint not found for runId=" + runId);
            }
            if (latest.state() != WorkflowRunState.SUSPENDED_FOR_INPUT) {
                throw new IllegalStateException(
                        "Workflow runId=" + runId + " is not suspended for input; current state=" + latest.state());
            }
            pending = latest.pendingInterrupt();
            if (pending == null) {
                throw new IllegalStateException("Suspended workflow runId=" + runId + " has no pendingInterrupt");
            }
            if (!pending.interruptId().equals(command.interruptId())) {
                throw new IllegalArgumentException(
                        "Interrupt ID mismatch for runId=" + runId + ": expected="
                                + pending.interruptId() + ", actual=" + command.interruptId());
            }

            graph = requireGraph(latest.graphId());
            updatedResumeValues = copyResumeValues(latest.nodeResumeValues());
            Map<Integer, Object> perNode = updatedResumeValues.computeIfAbsent(
                    pending.nodeId(), k -> new LinkedHashMap<>());
            perNode.put(perNode.size(), command.payload());

            forkCheckpoint = latest.parallelForkState();
            Set<String> active = new LinkedHashSet<>(latest.activeNodeIds());
            if (active.isEmpty()) {
                active.add(pending.nodeId());
            }
            Map<String, WorkflowNodeState> nodeStatesCopy = new LinkedHashMap<>(latest.nodeStates());
            List<CompensationRecord> compStackCopy = new ArrayList<>(latest.compensationStack());

            long now = clock.nowMs();
            runningCheckpoint = new WorkflowCheckpoint(
                    runId,
                    graph.graphId(),
                    latest.superstep(),
                    WorkflowRunState.RUNNING,
                    active,
                    latest.typedState(),
                    null,
                    nodeStatesCopy,
                    compStackCopy,
                    null,
                    now,
                    forkCheckpoint,
                    updatedResumeValues);
            // 在提交执行前原子落盘 RUNNING 状态，杜绝并发双重 resume 竞态
            checkpointStore.save(runningCheckpoint);

            control = activeRuns.computeIfAbsent(runId, k -> new ActiveRunControl());
            control.prepareForResume();
        }

        emitEvent(new WorkflowRunEvent.RunResumed(
                runId, graph.graphId(), runningCheckpoint.superstep(),
                pending.interruptId(), pending.nodeId(), clock.nowMs()));

        Set<String> active = new LinkedHashSet<>(runningCheckpoint.activeNodeIds());
        Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>(runningCheckpoint.nodeStates());
        List<CompensationRecord> compStack = new ArrayList<>(runningCheckpoint.compensationStack());
        Map<String, Map<Integer, Object>> resumeValuesForRun = copyResumeValues(updatedResumeValues);
        WorkflowCheckpoint.ParallelForkCheckpoint resumeFork = forkCheckpoint;

        workflowExecutor.submit(() -> executeLoop(
                runId,
                graph,
                runningCheckpoint.superstep(),
                active,
                runningCheckpoint.typedState(),
                nodeStates,
                compStack,
                resumeValuesForRun,
                resumeFork,
                control));
    }

    @Override
    public void pause(@NonNull String runId, @NonNull String reason) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(reason, "reason");

        ActiveRunControl control = activeRuns.get(runId);
        if (control != null && !control.isQuiescent()) {
            control.requestPause(reason);
            return;
        }

        Object runLock = runLocks.computeIfAbsent(runId, k -> new Object());
        WorkflowStateSnapshot pausedSnap = null;
        synchronized (runLock) {
            WorkflowCheckpoint latest = checkpointStore.loadLatest(runId);
            if (latest == null) {
                throw new IllegalArgumentException("Workflow checkpoint not found for runId=" + runId);
            }
            if (latest.state().isTerminal()
                    || latest.state() == WorkflowRunState.PAUSED
                    || latest.state() == WorkflowRunState.SUSPENDED_FOR_INPUT
                    || latest.state() == WorkflowRunState.COMPENSATING) {
                return;
            }
            long now = clock.nowMs();
            WorkflowCheckpoint pausedCp = new WorkflowCheckpoint(
                    runId,
                    latest.graphId(),
                    latest.superstep(),
                    WorkflowRunState.PAUSED,
                    latest.activeNodeIds(),
                    latest.typedState(),
                    null,
                    latest.nodeStates(),
                    latest.compensationStack(),
                    reason,
                    now,
                    latest.parallelForkState(),
                    latest.nodeResumeValues());
            checkpointStore.save(pausedCp);
            pausedSnap = pausedCp.toSnapshot();
        }
        if (control != null && pausedSnap != null) {
            control.markQuiescent(pausedSnap);
        }
    }

    @Override
    public void resumePaused(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");

        Object runLock = runLocks.computeIfAbsent(runId, k -> new Object());
        WorkflowDefinition graph;
        WorkflowCheckpoint runningCheckpoint;
        ActiveRunControl control;

        synchronized (runLock) {
            WorkflowCheckpoint latest = checkpointStore.loadLatest(runId);
            if (latest == null) {
                throw new IllegalArgumentException("Workflow checkpoint not found for runId=" + runId);
            }
            if (latest.state() != WorkflowRunState.PAUSED) {
                throw new IllegalStateException(
                        "Workflow runId=" + runId + " is not paused; current state=" + latest.state());
            }
            graph = requireGraph(latest.graphId());

            Set<String> active = new LinkedHashSet<>(latest.activeNodeIds());
            Map<String, WorkflowNodeState> nodeStatesCopy = new LinkedHashMap<>(latest.nodeStates());
            List<CompensationRecord> compStackCopy = new ArrayList<>(latest.compensationStack());
            Map<String, Map<Integer, Object>> resumeValuesCopy = copyResumeValues(latest.nodeResumeValues());

            long now = clock.nowMs();
            runningCheckpoint = new WorkflowCheckpoint(
                    runId,
                    graph.graphId(),
                    latest.superstep(),
                    WorkflowRunState.RUNNING,
                    active,
                    latest.typedState(),
                    null,
                    nodeStatesCopy,
                    compStackCopy,
                    null,
                    now,
                    latest.parallelForkState(),
                    resumeValuesCopy);
            // 提交执行前原子落盘 RUNNING 状态，防止并发重复 resumePaused 竞态
            checkpointStore.save(runningCheckpoint);

            control = activeRuns.computeIfAbsent(runId, k -> new ActiveRunControl());
            control.prepareForResume();
        }

        Set<String> active = new LinkedHashSet<>(runningCheckpoint.activeNodeIds());
        Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>(runningCheckpoint.nodeStates());
        List<CompensationRecord> compStack = new ArrayList<>(runningCheckpoint.compensationStack());
        Map<String, Map<Integer, Object>> resumeValuesForRun = copyResumeValues(runningCheckpoint.nodeResumeValues());
        WorkflowCheckpoint.ParallelForkCheckpoint resumeFork = runningCheckpoint.parallelForkState();

        workflowExecutor.submit(() -> executeLoop(
                runId,
                graph,
                runningCheckpoint.superstep(),
                active,
                runningCheckpoint.typedState(),
                nodeStates,
                compStack,
                resumeValuesForRun,
                resumeFork,
                control));
    }

    @NonNull
    @Override
    public List<String> recoverRunningInstances() {
        List<WorkflowCheckpoint> runs = checkpointStore.listRuns();
        List<String> recovered = new ArrayList<>();
        for (WorkflowCheckpoint candidate : runs) {
            if (candidate.state() != WorkflowRunState.RUNNING) {
                continue;
            }
            String runId = candidate.runId();
            ActiveRunControl existingControl = activeRuns.get(runId);
            if (existingControl != null && !existingControl.isQuiescent()) {
                continue;
            }
            WorkflowDefinition graph = graphs.get(candidate.graphId());
            if (graph == null) {
                logger.w(TAG, "Skipping crash recovery for runId=" + runId
                        + ": graph '" + candidate.graphId() + "' is not registered");
                continue;
            }

            Object runLock = runLocks.computeIfAbsent(runId, k -> new Object());
            WorkflowCheckpoint toRecover;
            ActiveRunControl control;
            synchronized (runLock) {
                WorkflowCheckpoint latest = checkpointStore.loadLatest(runId);
                if (latest == null || latest.state() != WorkflowRunState.RUNNING) {
                    continue;
                }
                ActiveRunControl liveControl = activeRuns.get(runId);
                if (liveControl != null && !liveControl.isQuiescent()) {
                    continue;
                }
                toRecover = latest;
                control = activeRuns.computeIfAbsent(runId, k -> new ActiveRunControl());
                control.prepareForResume();
            }

            Set<String> active = new LinkedHashSet<>(toRecover.activeNodeIds());
            Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>(toRecover.nodeStates());
            List<CompensationRecord> compStack = new ArrayList<>(toRecover.compensationStack());
            Map<String, Map<Integer, Object>> resumeValues = copyResumeValues(toRecover.nodeResumeValues());
            WorkflowCheckpoint.ParallelForkCheckpoint forkState = toRecover.parallelForkState();

            recovered.add(runId);
            workflowExecutor.submit(() -> executeLoop(
                    runId,
                    graph,
                    toRecover.superstep(),
                    active,
                    toRecover.typedState(),
                    nodeStates,
                    compStack,
                    resumeValues,
                    forkState,
                    control));
        }
        return List.copyOf(recovered);
    }

    @NonNull
    @Override
    public List<PendingApproval> listSuspendedInterrupts() {
        List<WorkflowCheckpoint> runs = checkpointStore.listRuns();
        List<PendingApproval> out = new ArrayList<>();
        for (WorkflowCheckpoint cp : runs) {
            if (cp.state() == WorkflowRunState.SUSPENDED_FOR_INPUT && cp.pendingInterrupt() != null) {
                out.add(interruptBridge.toPendingApproval(
                        cp.runId(), cp.graphId(), cp.superstep(), cp.pendingInterrupt()));
            }
        }
        return List.copyOf(out);
    }

    @Override
    public void cancel(@NonNull String runId, @NonNull String reason) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(reason, "reason");

        ActiveRunControl control = activeRuns.get(runId);
        if (control != null && !control.isQuiescent()) {
            control.requestCancel(reason);
            return;
        }

        Object runLock = runLocks.computeIfAbsent(runId, k -> new Object());
        WorkflowStateSnapshot finalSnap = null;
        WorkflowDefinition sagaGraph = null;
        int sagaStep = 0;
        Map<String, Object> sagaState = null;
        Map<String, WorkflowNodeState> sagaNodeStates = null;
        List<CompensationRecord> sagaCompStack = null;
        long sagaTriggerTimeMs = 0L;

        synchronized (runLock) {
            WorkflowCheckpoint latest = checkpointStore.loadLatest(runId);
            if (latest == null || latest.state().isTerminal() || latest.state() == WorkflowRunState.COMPENSATING) {
                if (control != null && (latest == null || latest.state().isTerminal())) {
                    activeRuns.remove(runId, control);
                }
                if (latest == null || latest.state().isTerminal()) {
                    runLocks.remove(runId, runLock);
                }
                return;
            }

            Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>(latest.nodeStates());
            for (String activeId : latest.activeNodeIds()) {
                WorkflowNodeState st = nodeStates.get(activeId);
                if (st == null || !st.isTerminal()) {
                    nodeStates.put(activeId, WorkflowNodeState.CANCELLED);
                }
            }
            int cancelStep = latest.superstep() + 1;
            WorkflowDefinition graph = graphs.get(latest.graphId());
            if (graph != null && graph.sagaRollbackEnabled() && !latest.compensationStack().isEmpty()) {
                // 仅在锁内原子落盘 COMPENSATING 过渡态，实际补偿执行放到锁外避免长耗时阻塞调用方
                long now = clock.nowMs();
                List<CompensationRecord> compCopy = new ArrayList<>(latest.compensationStack());
                WorkflowCheckpoint compensatingCp = new WorkflowCheckpoint(
                        runId, graph.graphId(), cancelStep, WorkflowRunState.COMPENSATING,
                        Set.of(), latest.typedState(), null, nodeStates, compCopy, reason, now);
                checkpointStore.save(compensatingCp);

                sagaGraph = graph;
                sagaStep = cancelStep;
                sagaState = latest.typedState();
                sagaNodeStates = nodeStates;
                sagaCompStack = compCopy;
                sagaTriggerTimeMs = now;
            } else {
                long now = clock.nowMs();
                WorkflowCheckpoint cancelled = new WorkflowCheckpoint(
                        runId,
                        latest.graphId(),
                        cancelStep,
                        WorkflowRunState.CANCELLED,
                        Set.of(),
                        latest.typedState(),
                        null,
                        nodeStates,
                        latest.compensationStack(),
                        reason,
                        now);
                checkpointStore.save(cancelled);
                emitEvent(new WorkflowRunEvent.RunFinished(
                        runId, latest.graphId(), cancelStep, WorkflowRunState.CANCELLED, reason, now));
                finalSnap = cancelled.toSnapshot();
            }
        }

        if (sagaGraph != null && sagaState != null && sagaNodeStates != null && sagaCompStack != null) {
            ActiveRunControl sagaControl = control != null ? control : new ActiveRunControl();
            sagaControl.requestCancel(reason);
            finalSnap = completeSagaCompensation(
                    runId,
                    sagaGraph,
                    sagaStep,
                    "CANCEL",
                    reason,
                    sagaState,
                    sagaNodeStates,
                    sagaCompStack,
                    sagaTriggerTimeMs,
                    sagaControl);
        }

        if (control != null && finalSnap != null) {
            activeRuns.remove(runId, control);
            runLocks.remove(runId, runLock);
            control.markQuiescent(finalSnap);
        } else {
            runLocks.remove(runId, runLock);
        }
    }

    @NonNull
    @Override
    public String forkFromSuperstep(
            @NonNull String sourceRunId,
            int superstep,
            @Nullable Map<String, Object> stateOverrides) {
        Objects.requireNonNull(sourceRunId, "sourceRunId");
        WorkflowCheckpoint source = checkpointStore.loadAtSuperstep(sourceRunId, superstep);
        if (source == null) {
            throw new IllegalArgumentException(
                    "Checkpoint not found for time-travel replay: runId=" + sourceRunId + " superstep=" + superstep);
        }
        if (source.activeNodeIds().isEmpty()) {
            throw new IllegalStateException(
                    "Cannot fork from terminal checkpoint with no active nodes: runId="
                            + sourceRunId + " superstep=" + superstep + " state=" + source.state());
        }

        WorkflowDefinition graph = requireGraph(source.graphId());
        String forkedRunId = createRunId();
        Map<String, Object> forkedState = source.typedState();
        if (stateOverrides != null && !stateOverrides.isEmpty()) {
            forkedState = reducerEngine.applyPatch(
                    forkedState, WorkflowNode.StatePatch.of(stateOverrides), graph);
        }

        long now = clock.nowMs();
        Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>(source.nodeStates());
        List<CompensationRecord> compStack = new ArrayList<>(source.compensationStack());
        Set<String> active = new LinkedHashSet<>(source.activeNodeIds());
        WorkflowCheckpoint.ParallelForkCheckpoint forkState = source.parallelForkState();
        Map<String, Map<Integer, Object>> resumeValues = copyResumeValues(source.nodeResumeValues());

        WorkflowCheckpoint initialCheckpoint = new WorkflowCheckpoint(
                forkedRunId,
                graph.graphId(),
                source.superstep(),
                WorkflowRunState.RUNNING,
                active,
                forkedState,
                null,
                nodeStates,
                compStack,
                null,
                now,
                forkState,
                copyResumeValues(resumeValues));
        checkpointStore.save(initialCheckpoint);

        ActiveRunControl control = new ActiveRunControl();
        activeRuns.put(forkedRunId, control);
        emitEvent(new WorkflowRunEvent.RunStarted(forkedRunId, graph.graphId(), now));

        Map<String, Object> startState = forkedState;
        workflowExecutor.submit(() -> executeLoop(
                forkedRunId,
                graph,
                source.superstep(),
                active,
                startState,
                nodeStates,
                compStack,
                resumeValues,
                forkState,
                control));
        return forkedRunId;
    }

    @Nullable
    @Override
    public WorkflowStateSnapshot getRunSnapshot(@NonNull String runId) {
        WorkflowCheckpoint cp = checkpointStore.loadLatest(Objects.requireNonNull(runId, "runId"));
        return cp != null ? cp.toSnapshot() : null;
    }

    @Nullable
    @Override
    public WorkflowStateSnapshot getRunSnapshotAtSuperstep(@NonNull String runId, int superstep) {
        WorkflowCheckpoint cp = checkpointStore.loadAtSuperstep(
                Objects.requireNonNull(runId, "runId"), superstep);
        return cp != null ? cp.toSnapshot() : null;
    }

    @NonNull
    @Override
    public List<WorkflowStateSnapshot> listRuns() {
        List<WorkflowCheckpoint> runs = checkpointStore.listRuns();
        List<WorkflowStateSnapshot> snapshots = new ArrayList<>(runs.size());
        for (WorkflowCheckpoint cp : runs) {
            snapshots.add(cp.toSnapshot());
        }
        return List.copyOf(snapshots);
    }

    @NonNull
    @Override
    public AgentSubscription subscribeRunEvents(
            @Nullable String runId,
            @NonNull Consumer<WorkflowRunEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        EventSubscriptionEntry entry = new EventSubscriptionEntry(runId, listener);
        eventListeners.add(entry);
        return () -> eventListeners.remove(entry);
    }

    @NonNull
    @Override
    public WorkflowStateSnapshot awaitRun(@NonNull String runId, long timeoutMs) throws InterruptedException {
        Objects.requireNonNull(runId, "runId");
        ActiveRunControl control = activeRuns.get(runId);
        if (control == null) {
            WorkflowStateSnapshot existing = getRunSnapshot(runId);
            if (existing != null && (existing.state().isTerminal()
                    || existing.state() == WorkflowRunState.SUSPENDED_FOR_INPUT
                    || existing.state() == WorkflowRunState.PAUSED)) {
                return existing;
            }
            throw new IllegalArgumentException("Unknown workflow runId=" + runId);
        }
        WorkflowStateSnapshot result = control.awaitQuiescent(timeoutMs);
        if (result == null) {
            throw new IllegalStateException("Timed out waiting for workflow runId=" + runId + " after " + timeoutMs + "ms");
        }
        return result;
    }

    /** 内部测试观测：当前尚未进入终态的活跃运行实例数量。 */
    int activeRunCount() {
        return activeRuns.size();
    }

    @Override
    public void shutdown() {
        if (ownsExecutors) {
            workflowExecutor.shutdownNow();
            branchExecutor.shutdownNow();
            nodeWorkerExecutor.shutdownNow();
        }
    }

    @NonNull
    private String startInternal(@NonNull WorkflowDefinition graph, @NonNull Map<String, Object> initialInput) {
        String entry = graph.entryNodeId();
        if (entry == null) {
            throw new IllegalStateException("Workflow graph has no entry node: " + graph.graphId());
        }
        String runId = createRunId();
        long now = clock.nowMs();
        Map<String, Object> immutableInput = reducerEngine.deepImmutableMap(initialInput);
        Map<String, WorkflowNodeState> initialNodeStates = new LinkedHashMap<>();
        for (String nodeId : graph.nodes().keySet()) {
            initialNodeStates.put(nodeId, WorkflowNodeState.PENDING);
        }
        Set<String> initialActive = new LinkedHashSet<>();
        initialActive.add(entry);

        WorkflowCheckpoint createdCheckpoint = new WorkflowCheckpoint(
                runId,
                graph.graphId(),
                0,
                WorkflowRunState.CREATED,
                initialActive,
                immutableInput,
                null,
                initialNodeStates,
                List.of(),
                null,
                now);
        checkpointStore.save(createdCheckpoint);

        ActiveRunControl control = new ActiveRunControl();
        activeRuns.put(runId, control);
        emitEvent(new WorkflowRunEvent.RunStarted(runId, graph.graphId(), now));

        workflowExecutor.submit(() -> executeLoop(
                runId,
                graph,
                0,
                initialActive,
                immutableInput,
                initialNodeStates,
                new ArrayList<>(),
                new LinkedHashMap<>(),
                null,
                control));
        return runId;
    }

    private void executeLoop(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            int startingSuperstep,
            @NonNull Set<String> startingActiveNodes,
            @NonNull Map<String, Object> startingState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues,
            @Nullable WorkflowCheckpoint.ParallelForkCheckpoint initialForkCheckpoint,
            @NonNull ActiveRunControl control) {
        int currentSuperstep = startingSuperstep;
        Set<String> activeNodes = new LinkedHashSet<>(startingActiveNodes);
        Map<String, Object> currentState = reducerEngine.deepImmutableMap(startingState);
        WorkflowCheckpoint.ParallelForkCheckpoint pendingForkResume = initialForkCheckpoint;
        final Object nodeStateLock = new Object();
        WorkflowStateSnapshot finalSnapshot = null;

        control.attachLoopThread(Thread.currentThread());
        try {
            while (true) {
                if (control.isCancelled() || Thread.currentThread().isInterrupted()) {
                    finalSnapshot = finishCancelledWithOptionalSaga(
                            runId, graph, currentSuperstep + 1,
                            activeNodes, currentState, nodeStates, compensationStack,
                            control.cancelReason(), control, nodeStateLock);
                    return;
                }

                if (control.isPauseRequested()) {
                    finalSnapshot = finishPaused(
                            runId, graph.graphId(), currentSuperstep,
                            activeNodes, currentState, nodeStates, compensationStack,
                            nodeResumeValues, pendingForkResume, control.pauseReason(), nodeStateLock);
                    return;
                }

                if (activeNodes.isEmpty()) {
                    finalSnapshot = finishCompleted(
                            runId, graph.graphId(), currentSuperstep,
                            currentState, nodeStates, compensationStack, nodeStateLock);
                    return;
                }

                int nextSuperstep = currentSuperstep + 1;
                if (nextSuperstep > graph.maxSupersteps()) {
                    String err = "Max supersteps exceeded (" + graph.maxSupersteps() + ") in graph " + graph.graphId();
                    finalSnapshot = finishFailedWithOptionalSaga(
                            runId, graph, nextSuperstep, "MAX_SUPERSTEPS",
                            err, currentState, nodeStates, compensationStack, control, nodeStateLock);
                    return;
                }

                // 判定当前活跃集合是否为 ParallelFork（支持从中断的并行扇出断点续跑）
                WorkflowDefinition.ParallelForkSpec forkSpec = pendingForkResume != null
                        ? graph.parallelForks().get(pendingForkResume.forkId())
                        : resolveActiveParallelFork(graph, activeNodes);
                if (forkSpec != null) {
                    WorkflowCheckpoint.ParallelForkCheckpoint resumeFork = pendingForkResume;
                    pendingForkResume = null;
                    ParallelStepResult forkResult = executeParallelFork(
                            runId, graph, forkSpec, nextSuperstep,
                            currentState, nodeStates, compensationStack,
                            nodeResumeValues, resumeFork, control, nodeStateLock);
                    if (forkResult instanceof ParallelStepResult.Completed completed) {
                        currentState = completed.nextState();
                        currentSuperstep = nextSuperstep;
                        Set<String> nextActive = new LinkedHashSet<>();
                        nextActive.add(forkSpec.joinNodeId());

                        boolean pauseAfterFork = control.isPauseRequested();
                        WorkflowRunState nextRunState = pauseAfterFork
                                ? WorkflowRunState.PAUSED
                                : WorkflowRunState.RUNNING;
                        Map<String, WorkflowNodeState> nodeStatesCopy = snapshotNodeStates(nodeStates, nodeStateLock);
                        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
                        WorkflowCheckpoint cp = new WorkflowCheckpoint(
                                runId, graph.graphId(), nextSuperstep,
                                nextRunState, nextActive, currentState,
                                null, nodeStatesCopy, compCopy,
                                pauseAfterFork ? control.pauseReason() : null,
                                clock.nowMs(),
                                null, copyResumeValues(nodeResumeValues));
                        checkpointStore.save(cp);
                        emitEvent(new WorkflowRunEvent.SuperstepCompleted(
                                runId, graph.graphId(), nextSuperstep,
                                completed.succeededBranchIds(), nextActive, cp.updatedAtMs()));
                        if (pauseAfterFork) {
                            finalSnapshot = cp.toSnapshot();
                            return;
                        }
                        activeNodes = nextActive;
                        continue;
                    } else if (forkResult instanceof ParallelStepResult.Suspended suspended) {
                        finalSnapshot = suspended.snapshot();
                        return;
                    } else if (forkResult instanceof ParallelStepResult.Cancelled cancelled) {
                        finalSnapshot = cancelled.snapshot();
                        return;
                    } else if (forkResult instanceof ParallelStepResult.Failed failed) {
                        finalSnapshot = failed.snapshot();
                        return;
                    }
                }

                // 单节点执行路径
                String nodeId = activeNodes.iterator().next();
                WorkflowDefinition.NodeSpec nodeSpec = graph.requireNode(nodeId);
                WorkflowNodeState prevNodeState;
                synchronized (nodeStateLock) {
                    prevNodeState = nodeStates.getOrDefault(nodeId, WorkflowNodeState.PENDING);
                }
                NodeResumeCursor resumeCursor = new NodeResumeCursor(
                        nodeResumeValues.getOrDefault(nodeId, Map.of()));

                WorkflowExecutionContext nodeCtx = buildExecutionContext(
                        runId, graph.graphId(), nodeId, nextSuperstep, currentState, control, resumeCursor);

                RetryAndSagaController.NodeExecutionOutcome outcome = retryAndSagaController.executeNode(
                        nodeSpec,
                        nodeCtx,
                        prevNodeState,
                        control,
                        (id, prev, next, attempt, detail) -> {
                            synchronized (nodeStateLock) {
                                nodeStates.put(id, next);
                            }
                            emitEvent(new WorkflowRunEvent.NodeStateChanged(
                                    runId, graph.graphId(), nextSuperstep, id, prev, next,
                                    attempt, detail, clock.nowMs()));
                        });

                if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Succeeded succeeded) {
                    nodeResumeValues.remove(nodeId);
                    currentState = reducerEngine.applyPatch(currentState, succeeded.patch(), graph);
                    if (nodeSpec.compensationHandler() != null) {
                        synchronized (nodeStateLock) {
                            compensationStack.add(new CompensationRecord(
                                    nodeId, nextSuperstep, succeeded.patch().updates(), clock.nowMs()));
                        }
                    }
                    Set<String> nextActive;
                    try {
                        nextActive = resolveNextActiveNodes(graph, nodeId, currentState);
                    } catch (RuntimeException routeEx) {
                        String err = "Routing failed after node '" + nodeId + "': " + routeEx.getMessage();
                        finalSnapshot = finishFailedWithOptionalSaga(
                                runId, graph, nextSuperstep, nodeId, err,
                                currentState, nodeStates, compensationStack, control, nodeStateLock);
                        return;
                    }

                    currentSuperstep = nextSuperstep;
                    long now = clock.nowMs();
                    boolean pauseAfterStep = !nextActive.isEmpty() && control.isPauseRequested();
                    WorkflowRunState nextRunState = nextActive.isEmpty()
                            ? WorkflowRunState.COMPLETED
                            : (pauseAfterStep ? WorkflowRunState.PAUSED : WorkflowRunState.RUNNING);
                    Map<String, WorkflowNodeState> nodeStatesCopy = snapshotNodeStates(nodeStates, nodeStateLock);
                    List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
                    WorkflowCheckpoint cp = new WorkflowCheckpoint(
                            runId, graph.graphId(), nextSuperstep,
                            nextRunState, nextActive, currentState,
                            null, nodeStatesCopy, compCopy,
                            pauseAfterStep ? control.pauseReason() : null,
                            now,
                            null, copyResumeValues(nodeResumeValues));
                    checkpointStore.save(cp);
                    emitEvent(new WorkflowRunEvent.SuperstepCompleted(
                            runId, graph.graphId(), nextSuperstep, Set.of(nodeId), nextActive, now));

                    if (nextRunState == WorkflowRunState.COMPLETED) {
                        emitEvent(new WorkflowRunEvent.RunFinished(
                                runId, graph.graphId(), nextSuperstep, WorkflowRunState.COMPLETED, null, now));
                        finalSnapshot = cp.toSnapshot();
                        return;
                    }
                    if (nextRunState == WorkflowRunState.PAUSED) {
                        finalSnapshot = cp.toSnapshot();
                        return;
                    }
                    activeNodes = nextActive;
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Interrupted interrupted) {
                    finalSnapshot = finishSuspended(
                            runId, graph.graphId(), nextSuperstep, nodeId,
                            interrupted.interrupt(), currentState, nodeStates, compensationStack,
                            nodeResumeValues, null, nodeStateLock);
                    return;
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Cancelled cancelled) {
                    finalSnapshot = finishCancelledWithOptionalSaga(
                            runId, graph, nextSuperstep, activeNodes,
                            currentState, nodeStates, compensationStack, cancelled.reason(),
                            control, nodeStateLock);
                    return;
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Failed failed) {
                    finalSnapshot = finishFailedWithOptionalSaga(
                            runId, graph, nextSuperstep, nodeId, failed.errorMessage(),
                            currentState, nodeStates, compensationStack, control, nodeStateLock);
                    return;
                }
            }
        } catch (RuntimeException unexpected) {
            logger.e(TAG, "Unexpected workflow engine failure runId=" + runId, unexpected);
            finalSnapshot = finishFailedWithOptionalSaga(
                    runId, graph, currentSuperstep + 1, "ENGINE",
                    "Unexpected engine failure: " + unexpected.getMessage(),
                    currentState, nodeStates, compensationStack, control, nodeStateLock);
        } finally {
            control.detachLoopThread();
            Thread.interrupted();
            WorkflowStateSnapshot snapshotToPublish = finalSnapshot;
            if (snapshotToPublish == null) {
                WorkflowCheckpoint loaded = checkpointStore.loadLatest(runId);
                snapshotToPublish = loaded != null ? loaded.toSnapshot() : null;
            }
            if (snapshotToPublish != null) {
                if (snapshotToPublish.state().isTerminal()) {
                    activeRuns.remove(runId, control);
                    runLocks.remove(runId);
                }
                control.markQuiescent(snapshotToPublish);
            }
        }
    }

    @Nullable
    private WorkflowDefinition.ParallelForkSpec resolveActiveParallelFork(
            @NonNull WorkflowDefinition graph,
            @NonNull Set<String> activeNodes) {
        if (activeNodes.size() == 1) {
            String only = activeNodes.iterator().next();
            if (!graph.hasNode(only)) {
                return graph.parallelForkOf(only);
            }
        }
        return graph.findForkByBranches(activeNodes);
    }

    private sealed interface ParallelStepResult {
        record Completed(
                @NonNull Map<String, Object> nextState,
                @NonNull Set<String> succeededBranchIds) implements ParallelStepResult {
        }

        record Suspended(@NonNull WorkflowStateSnapshot snapshot) implements ParallelStepResult {
        }

        record Cancelled(@NonNull WorkflowStateSnapshot snapshot) implements ParallelStepResult {
        }

        record Failed(@NonNull WorkflowStateSnapshot snapshot) implements ParallelStepResult {
        }
    }

    @NonNull
    private ParallelStepResult executeParallelFork(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            @NonNull WorkflowDefinition.ParallelForkSpec fork,
            int superstep,
            @NonNull Map<String, Object> snapshotState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues,
            @Nullable WorkflowCheckpoint.ParallelForkCheckpoint resumeFork,
            @NonNull ActiveRunControl control,
            @NonNull Object nodeStateLock) {
        List<String> branches = fork.branchNodeIds();
        int total = branches.size();
        int targetSuccesses = switch (fork.joinPolicy()) {
            case WAIT_ALL -> total;
            case WAIT_ANY -> 1;
            case QUORUM -> fork.quorum();
        };

        Map<String, WorkflowNode.StatePatch> succeededPatches = new LinkedHashMap<>();
        Set<String> preCompletedBranches = new LinkedHashSet<>();
        List<String> branchesToRun;
        if (resumeFork != null) {
            for (Map.Entry<String, Map<String, Object>> entry : resumeFork.completedBranchPatches().entrySet()) {
                succeededPatches.put(entry.getKey(), WorkflowNode.StatePatch.of(entry.getValue()));
                preCompletedBranches.add(entry.getKey());
            }
            branchesToRun = new ArrayList<>();
            for (String branchId : resumeFork.pendingBranchIds()) {
                if (!succeededPatches.containsKey(branchId)) {
                    branchesToRun.add(branchId);
                }
            }
        } else {
            branchesToRun = new ArrayList<>(branches);
        }

        // 若恢复后已达成 Join 条件，直接按声明顺序归约完成
        if (succeededPatches.size() >= targetSuccesses) {
            return completeParallelFork(graph, branches, succeededPatches, preCompletedBranches, superstep,
                    snapshotState, nodeResumeValues, compensationStack, nodeStateLock);
        }

        BlockingQueue<RetryAndSagaController.NodeExecutionOutcome> completionQueue = new LinkedBlockingQueue<>();
        Map<String, Future<?>> branchFutures = new LinkedHashMap<>();

        for (String branchId : branchesToRun) {
            WorkflowDefinition.NodeSpec branchSpec = graph.requireNode(branchId);
            WorkflowNodeState prevState;
            synchronized (nodeStateLock) {
                prevState = nodeStates.getOrDefault(branchId, WorkflowNodeState.PENDING);
            }
            NodeResumeCursor branchCursor = new NodeResumeCursor(
                    nodeResumeValues.getOrDefault(branchId, Map.of()));
            WorkflowExecutionContext branchCtx = buildExecutionContext(
                    runId, graph.graphId(), branchId, superstep, snapshotState, control, branchCursor);

            Future<?> branchFuture = branchExecutor.submit(() -> {
                RetryAndSagaController.NodeExecutionOutcome outcome = retryAndSagaController.executeNode(
                        branchSpec,
                        branchCtx,
                        prevState,
                        control,
                        (id, prev, next, attempt, detail) -> {
                            synchronized (nodeStateLock) {
                                nodeStates.put(id, next);
                            }
                            emitEvent(new WorkflowRunEvent.NodeStateChanged(
                                    runId, graph.graphId(), superstep, id, prev, next,
                                    attempt, detail, clock.nowMs()));
                        });
                completionQueue.offer(outcome);
            });
            branchFutures.put(branchId, branchFuture);
            control.trackFuture(branchFuture);
        }

        int failedCount = 0;
        int remainingToAwait = branchesToRun.size();
        int awaited = 0;

        try {
            while (awaited < remainingToAwait) {
                if (control.isCancelled() || Thread.currentThread().isInterrupted()) {
                    cancelBranchFutures(branchFutures, control);
                    recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                    WorkflowStateSnapshot cancelled = finishCancelledWithOptionalSaga(
                            runId, graph, superstep, new LinkedHashSet<>(branches),
                            snapshotState, nodeStates, compensationStack, control.cancelReason(),
                            control, nodeStateLock);
                    return new ParallelStepResult.Cancelled(cancelled);
                }

                RetryAndSagaController.NodeExecutionOutcome outcome;
                try {
                    outcome = completionQueue.take();
                } catch (InterruptedException ex) {
                    cancelBranchFutures(branchFutures, control);
                    recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                    String reason = control.isCancelled() ? control.cancelReason() : "interrupted";
                    WorkflowStateSnapshot cancelled = finishCancelledWithOptionalSaga(
                            runId, graph, superstep, new LinkedHashSet<>(branches),
                            snapshotState, nodeStates, compensationStack, reason,
                            control, nodeStateLock);
                    return new ParallelStepResult.Cancelled(cancelled);
                }
                awaited++;

                if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Succeeded s) {
                    succeededPatches.put(s.nodeId(), s.patch());
                    nodeResumeValues.remove(s.nodeId());
                    if (succeededPatches.size() >= targetSuccesses) {
                        cancelRemainingBranches(branchFutures, succeededPatches.keySet(), nodeStates, nodeStateLock, control);
                        return completeParallelFork(graph, branches, succeededPatches, preCompletedBranches, superstep,
                                snapshotState, nodeResumeValues, compensationStack, nodeStateLock);
                    }
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Interrupted inter) {
                    // 先排空 completionQueue 中已经完成的同级分支结果，避免恢复后重复执行副作用
                    RetryAndSagaController.NodeExecutionOutcome drained;
                    while ((drained = completionQueue.poll()) != null) {
                        awaited++;
                        if (drained instanceof RetryAndSagaController.NodeExecutionOutcome.Succeeded drainedSuccess) {
                            succeededPatches.put(drainedSuccess.nodeId(), drainedSuccess.patch());
                            nodeResumeValues.remove(drainedSuccess.nodeId());
                        }
                    }
                    // 取消其余尚未完成的并发分支，但不覆写中断节点与已完成节点
                    for (Map.Entry<String, Future<?>> entry : branchFutures.entrySet()) {
                        if (!entry.getKey().equals(inter.nodeId()) && !succeededPatches.containsKey(entry.getKey())) {
                            entry.getValue().cancel(true);
                            control.untrackFuture(entry.getValue());
                        }
                    }
                    // 取消竞态窗口内刚刚投递完成的同级分支结果一并收口，防止遗漏补丁或补偿记录
                    while ((drained = completionQueue.poll()) != null) {
                        if (drained instanceof RetryAndSagaController.NodeExecutionOutcome.Succeeded drainedSuccess) {
                            succeededPatches.put(drainedSuccess.nodeId(), drainedSuccess.patch());
                            nodeResumeValues.remove(drainedSuccess.nodeId());
                        }
                    }
                    // 原子快照已完成分支补丁、已压栈补偿记录和待恢复分支列表（保留被中断节点及未完成分支）
                    Map<String, WorkflowNodeState> nodeStatesSnapshot;
                    Map<String, Map<String, Object>> completedPatchesSnapshot = new LinkedHashMap<>();
                    List<String> pendingBranchIds = new ArrayList<>();
                    synchronized (nodeStateLock) {
                        nodeStates.put(inter.nodeId(), WorkflowNodeState.INTERRUPTED);
                        nodeStatesSnapshot = new LinkedHashMap<>(nodeStates);
                        for (String branchId : branches) {
                            WorkflowNode.StatePatch patch = succeededPatches.get(branchId);
                            if (patch != null) {
                                completedPatchesSnapshot.put(branchId, patch.updates());
                            } else {
                                pendingBranchIds.add(branchId);
                            }
                        }
                    }
                    // 确保已完成分支的补偿记录压栈一次（避免恢复后重复压栈）
                    recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                    WorkflowCheckpoint.ParallelForkCheckpoint forkCheckpoint =
                            new WorkflowCheckpoint.ParallelForkCheckpoint(
                                    fork.forkId(), pendingBranchIds, completedPatchesSnapshot);
                    WorkflowStateSnapshot suspended = finishSuspended(
                            runId, graph.graphId(), superstep, inter.nodeId(),
                            inter.interrupt(), snapshotState, nodeStatesSnapshot, compensationStack,
                            nodeResumeValues, forkCheckpoint, nodeStateLock);
                    return new ParallelStepResult.Suspended(suspended);
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Cancelled c) {
                    if (control.isCancelled()) {
                        cancelBranchFutures(branchFutures, control);
                        recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                        WorkflowStateSnapshot cancelled = finishCancelledWithOptionalSaga(
                                runId, graph, superstep, new LinkedHashSet<>(branches),
                                snapshotState, nodeStates, compensationStack, c.reason(),
                                control, nodeStateLock);
                        return new ParallelStepResult.Cancelled(cancelled);
                    }
                    failedCount++;
                    if (total - failedCount < targetSuccesses) {
                        cancelBranchFutures(branchFutures, control);
                        recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                        WorkflowStateSnapshot failed = finishFailedWithOptionalSaga(
                                runId, graph, superstep, c.nodeId(),
                                "Parallel branch '" + c.nodeId() + "' cancelled",
                                snapshotState, nodeStates, compensationStack, control, nodeStateLock);
                        return new ParallelStepResult.Failed(failed);
                    }
                } else if (outcome instanceof RetryAndSagaController.NodeExecutionOutcome.Failed f) {
                    failedCount++;
                    if (total - failedCount < targetSuccesses) {
                        cancelBranchFutures(branchFutures, control);
                        recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
                        WorkflowStateSnapshot failed = finishFailedWithOptionalSaga(
                                runId, graph, superstep, f.nodeId(), f.errorMessage(),
                                snapshotState, nodeStates, compensationStack, control, nodeStateLock);
                        return new ParallelStepResult.Failed(failed);
                    }
                }
            }

            // 防御性兜底：若循环退出仍未满足目标
            recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
            WorkflowStateSnapshot failed = finishFailedWithOptionalSaga(
                    runId, graph, superstep, fork.forkId(),
                    "Parallel fork '" + fork.forkId() + "' failed to reach join policy " + fork.joinPolicy(),
                    snapshotState, nodeStates, compensationStack, control, nodeStateLock);
            return new ParallelStepResult.Failed(failed);
        } finally {
            for (Future<?> f : branchFutures.values()) {
                control.untrackFuture(f);
            }
        }
    }

    @NonNull
    private ParallelStepResult.Completed completeParallelFork(
            @NonNull WorkflowDefinition graph,
            @NonNull List<String> branches,
            @NonNull Map<String, WorkflowNode.StatePatch> succeededPatches,
            @NonNull Set<String> preCompletedBranches,
            int superstep,
            @NonNull Map<String, Object> snapshotState,
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Object nodeStateLock) {
        // 按声明顺序确定性归约状态补丁
        List<WorkflowNode.StatePatch> orderedPatches = new ArrayList<>();
        Set<String> succeededInOrder = new LinkedHashSet<>();
        for (String branchId : branches) {
            WorkflowNode.StatePatch patch = succeededPatches.get(branchId);
            if (patch != null) {
                orderedPatches.add(patch);
                succeededInOrder.add(branchId);
                nodeResumeValues.remove(branchId);
            }
        }
        recordPartialBranchCompensations(graph, branches, succeededPatches, preCompletedBranches, superstep, compensationStack, nodeStateLock);
        Map<String, Object> reduced = reducerEngine.applyPatches(snapshotState, orderedPatches, graph);
        return new ParallelStepResult.Completed(reduced, succeededInOrder);
    }

    private void recordPartialBranchCompensations(
            @NonNull WorkflowDefinition graph,
            @NonNull List<String> branches,
            @NonNull Map<String, WorkflowNode.StatePatch> succeededPatches,
            @NonNull Set<String> preCompletedBranches,
            int superstep,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Object nodeStateLock) {
        synchronized (nodeStateLock) {
            Set<String> alreadyRecorded = new LinkedHashSet<>(preCompletedBranches);
            for (CompensationRecord rec : compensationStack) {
                if (rec.superstep() == superstep) {
                    alreadyRecorded.add(rec.nodeId());
                }
            }
            for (String branchId : branches) {
                WorkflowNode.StatePatch patch = succeededPatches.get(branchId);
                if (patch != null && !alreadyRecorded.contains(branchId)) {
                    WorkflowDefinition.NodeSpec spec = graph.requireNode(branchId);
                    if (spec.compensationHandler() != null) {
                        compensationStack.add(new CompensationRecord(
                                branchId, superstep, patch.updates(), clock.nowMs()));
                        alreadyRecorded.add(branchId);
                    }
                }
            }
        }
    }

    private void cancelBranchFutures(
            @NonNull Map<String, Future<?>> branchFutures,
            @NonNull ActiveRunControl control) {
        for (Future<?> future : branchFutures.values()) {
            future.cancel(true);
            control.untrackFuture(future);
        }
    }

    private void cancelRemainingBranches(
            @NonNull Map<String, Future<?>> branchFutures,
            @NonNull Set<String> succeededBranches,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull Object nodeStateLock,
            @NonNull ActiveRunControl control) {
        for (Map.Entry<String, Future<?>> entry : branchFutures.entrySet()) {
            if (!succeededBranches.contains(entry.getKey())) {
                entry.getValue().cancel(true);
                control.untrackFuture(entry.getValue());
                synchronized (nodeStateLock) {
                    WorkflowNodeState st = nodeStates.get(entry.getKey());
                    if (st == null || !st.isTerminal()) {
                        nodeStates.put(entry.getKey(), WorkflowNodeState.CANCELLED);
                    }
                }
            }
        }
    }

    @NonNull
    private Set<String> resolveNextActiveNodes(
            @NonNull WorkflowDefinition graph,
            @NonNull String completedNodeId,
            @NonNull Map<String, Object> currentState) {
        // 1. 若该节点本身挂载了并行扇出，直接激活其全部分支
        WorkflowDefinition.ParallelForkSpec attachedFork = graph.parallelForkOf(completedNodeId);
        if (attachedFork != null) {
            return new LinkedHashSet<>(attachedFork.branchNodeIds());
        }

        // 2. 条件路由
        WorkflowDefinition.ConditionalEdge cond = graph.conditionalEdgeOf(completedNodeId);
        if (cond != null) {
            String target = cond.router().route(currentState);
            if (target == null || !cond.declaredTargets().contains(target)) {
                throw new IllegalStateException(
                        "Conditional router for node '" + completedNodeId + "' returned undeclared target: " + target
                                + " (declared=" + cond.declaredTargets() + ")");
            }
            if (WorkflowDefinition.END.equals(target)) {
                return Set.of();
            }
            Set<String> next = new LinkedHashSet<>();
            next.add(target);
            return next;
        }

        // 3. 普通直接边
        String directTarget = graph.directTargetOf(completedNodeId);
        if (directTarget != null) {
            if (WorkflowDefinition.END.equals(directTarget)) {
                return Set.of();
            }
            Set<String> next = new LinkedHashSet<>();
            next.add(directTarget);
            return next;
        }

        // 4. 若该节点是某个并行分支（如分支中触发 interrupt 后恢复完成），默认汇聚至其所属 join 节点
        for (WorkflowDefinition.ParallelForkSpec fork : graph.parallelForks().values()) {
            if (fork.branchNodeIds().contains(completedNodeId)) {
                Set<String> next = new LinkedHashSet<>();
                next.add(fork.joinNodeId());
                return next;
            }
        }

        return Set.of();
    }

    @NonNull
    private WorkflowStateSnapshot finishCompleted(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Object nodeStateLock) {
        long now = clock.nowMs();
        Map<String, WorkflowNodeState> nodeStatesCopy = snapshotNodeStates(nodeStates, nodeStateLock);
        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
        WorkflowCheckpoint cp = new WorkflowCheckpoint(
                runId, graphId, superstep, WorkflowRunState.COMPLETED,
                Set.of(), currentState, null, nodeStatesCopy, compCopy, null, now);
        checkpointStore.save(cp);
        emitEvent(new WorkflowRunEvent.RunFinished(
                runId, graphId, superstep, WorkflowRunState.COMPLETED, null, now));
        return cp.toSnapshot();
    }

    @NonNull
    private WorkflowStateSnapshot finishPaused(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull Set<String> activeNodes,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues,
            @Nullable WorkflowCheckpoint.ParallelForkCheckpoint parallelForkCheckpoint,
            @NonNull String reason,
            @NonNull Object nodeStateLock) {
        long now = clock.nowMs();
        Map<String, WorkflowNodeState> nodeStatesCopy = snapshotNodeStates(nodeStates, nodeStateLock);
        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
        WorkflowCheckpoint cp = new WorkflowCheckpoint(
                runId, graphId, superstep, WorkflowRunState.PAUSED,
                new LinkedHashSet<>(activeNodes), currentState, null,
                nodeStatesCopy, compCopy, reason, now,
                parallelForkCheckpoint, copyResumeValues(nodeResumeValues));
        checkpointStore.save(cp);
        return cp.toSnapshot();
    }

    @NonNull
    private WorkflowStateSnapshot finishSuspended(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull String interruptedNodeId,
            @NonNull WorkflowInterruptException interruptEx,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues,
            @Nullable WorkflowCheckpoint.ParallelForkCheckpoint parallelForkCheckpoint,
            @NonNull Object nodeStateLock) {
        long now = clock.nowMs();
        WorkflowInterrupt interrupt = interruptBridge.createInterrupt(
                interruptedNodeId, interruptEx.prompt(), interruptEx.inputSchemaJson(), now);
        Map<String, WorkflowNodeState> nodeStatesCopy;
        synchronized (nodeStateLock) {
            nodeStates.put(interruptedNodeId, WorkflowNodeState.INTERRUPTED);
            nodeStatesCopy = new LinkedHashMap<>(nodeStates);
        }
        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);

        Set<String> active = new LinkedHashSet<>();
        if (parallelForkCheckpoint != null) {
            active.addAll(parallelForkCheckpoint.pendingBranchIds());
        } else {
            active.add(interruptedNodeId);
        }

        WorkflowCheckpoint cp = new WorkflowCheckpoint(
                runId, graphId, superstep, WorkflowRunState.SUSPENDED_FOR_INPUT,
                active, currentState, interrupt, nodeStatesCopy, compCopy, null, now,
                parallelForkCheckpoint, copyResumeValues(nodeResumeValues));
        checkpointStore.save(cp);
        interruptBridge.publishApproval(runId, graphId, superstep, interrupt);
        emitEvent(new WorkflowRunEvent.RunSuspended(runId, graphId, superstep, interrupt, now));
        return cp.toSnapshot();
    }

    @NonNull
    private WorkflowStateSnapshot finishCancelledWithOptionalSaga(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            int superstep,
            @NonNull Set<String> activeNodes,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull String reason,
            @NonNull ActiveRunControl control,
            @NonNull Object nodeStateLock) {
        long now = clock.nowMs();
        Map<String, WorkflowNodeState> nodeStatesCopy;
        synchronized (nodeStateLock) {
            for (String id : activeNodes) {
                WorkflowNodeState st = nodeStates.get(id);
                if (st == null || !st.isTerminal()) {
                    nodeStates.put(id, WorkflowNodeState.CANCELLED);
                }
            }
            nodeStatesCopy = new LinkedHashMap<>(nodeStates);
        }
        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
        if (graph.sagaRollbackEnabled() && !compCopy.isEmpty()) {
            return executeCompensationWithSaga(
                    runId, graph, superstep, "CANCEL", reason,
                    currentState, nodeStatesCopy, compCopy, control);
        }
        WorkflowCheckpoint cp = new WorkflowCheckpoint(
                runId, graph.graphId(), superstep, WorkflowRunState.CANCELLED,
                Set.of(), currentState, null, nodeStatesCopy, compCopy, reason, now);
        checkpointStore.save(cp);
        emitEvent(new WorkflowRunEvent.RunFinished(
                runId, graph.graphId(), superstep, WorkflowRunState.CANCELLED, reason, now));
        return cp.toSnapshot();
    }

    @NonNull
    private WorkflowStateSnapshot finishFailedWithOptionalSaga(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            int superstep,
            @NonNull String failedNodeId,
            @NonNull String errorMessage,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull ActiveRunControl control,
            @NonNull Object nodeStateLock) {
        Map<String, WorkflowNodeState> nodeStatesCopy = snapshotNodeStates(nodeStates, nodeStateLock);
        List<CompensationRecord> compCopy = snapshotCompStack(compensationStack, nodeStateLock);
        if (graph.sagaRollbackEnabled() && !compCopy.isEmpty()) {
            return executeCompensationWithSaga(
                    runId, graph, superstep, failedNodeId, errorMessage,
                    currentState, nodeStatesCopy, compCopy, control);
        }

        long now = clock.nowMs();
        WorkflowCheckpoint failedCp = new WorkflowCheckpoint(
                runId, graph.graphId(), superstep, WorkflowRunState.FAILED,
                Set.of(), currentState, null, nodeStatesCopy, compCopy, errorMessage, now);
        checkpointStore.save(failedCp);
        emitEvent(new WorkflowRunEvent.RunFinished(
                runId, graph.graphId(), superstep, WorkflowRunState.FAILED, errorMessage, now));
        return failedCp.toSnapshot();
    }

    @NonNull
    private WorkflowStateSnapshot executeCompensationWithSaga(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            int superstep,
            @NonNull String triggerNodeId,
            @NonNull String triggerReason,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStatesCopy,
            @NonNull List<CompensationRecord> compStackCopy,
            @NonNull ActiveRunControl control) {
        long now = clock.nowMs();
        WorkflowCheckpoint compensatingCp = new WorkflowCheckpoint(
                runId, graph.graphId(), superstep, WorkflowRunState.COMPENSATING,
                Set.of(), currentState, null, nodeStatesCopy, compStackCopy, triggerReason, now);
        checkpointStore.save(compensatingCp);
        return completeSagaCompensation(
                runId, graph, superstep, triggerNodeId, triggerReason,
                currentState, nodeStatesCopy, compStackCopy, now, control);
    }

    @NonNull
    private WorkflowStateSnapshot completeSagaCompensation(
            @NonNull String runId,
            @NonNull WorkflowDefinition graph,
            int superstep,
            @NonNull String triggerNodeId,
            @NonNull String triggerReason,
            @NonNull Map<String, Object> currentState,
            @NonNull Map<String, WorkflowNodeState> nodeStatesCopy,
            @NonNull List<CompensationRecord> compStackCopy,
            long triggerTimestampMs,
            @NonNull ActiveRunControl control) {
        List<String> reverseOrder = new ArrayList<>(compStackCopy.size());
        for (int i = compStackCopy.size() - 1; i >= 0; i--) {
            reverseOrder.add(compStackCopy.get(i).nodeId());
        }

        emitEvent(new WorkflowRunEvent.CompensationTriggered(
                runId, graph.graphId(), superstep, triggerNodeId, reverseOrder, triggerReason, triggerTimestampMs));

        int finalStep = superstep + 1;
        // 补偿阶段属于不可被取消中断的终态回滚：解绑 loopThread 并清除上游取消残留的中断标记
        control.detachLoopThread();
        Thread.interrupted();
        RetryAndSagaController.SagaRollbackResult rollbackResult =
                retryAndSagaController.executeCompensationStack(
                        graph,
                        compStackCopy,
                        compNodeId -> buildExecutionContext(
                                runId, graph.graphId(), compNodeId, finalStep, currentState, control, null));

        long endNow = clock.nowMs();
        WorkflowRunState finalState = rollbackResult.allSucceeded()
                ? WorkflowRunState.COMPENSATED
                : WorkflowRunState.COMPENSATION_FAILED;
        List<CompensationRecord> remainingStack = rollbackResult.allSucceeded()
                ? List.of()
                : rollbackResult.remainingStackInExecutionOrder();
        String finalError = rollbackResult.allSucceeded()
                ? triggerReason
                : rollbackResult.failureMessage();
        WorkflowCheckpoint finalCp = new WorkflowCheckpoint(
                runId, graph.graphId(), finalStep, finalState,
                Set.of(), currentState, null, nodeStatesCopy, remainingStack, finalError, endNow);
        checkpointStore.save(finalCp);
        emitEvent(new WorkflowRunEvent.RunFinished(
                runId, graph.graphId(), finalStep, finalState, finalError, endNow));
        return finalCp.toSnapshot();
    }

    @NonNull
    private WorkflowExecutionContext buildExecutionContext(
            @NonNull String runId,
            @NonNull String graphId,
            @NonNull String nodeId,
            int superstep,
            @NonNull Map<String, Object> immutableState,
            @NonNull ActiveRunControl control,
            @Nullable NodeResumeCursor resumeCursor) {
        return new WorkflowExecutionContext() {
            @NonNull
            @Override
            public String runId() {
                return runId;
            }

            @NonNull
            @Override
            public String graphId() {
                return graphId;
            }

            @NonNull
            @Override
            public String nodeId() {
                return nodeId;
            }

            @Override
            public int superstep() {
                return superstep;
            }

            @NonNull
            @Override
            public Map<String, Object> state() {
                return immutableState;
            }

            @Override
            public boolean isCancelled() {
                return control.isCancelled() || Thread.currentThread().isInterrupted();
            }

            @Override
            public long nowMs() {
                return clock.nowMs();
            }

            @NonNull
            @Override
            public MemoryApi memory() {
                return memoryApi;
            }

            @NonNull
            @Override
            public ModelInvocationResult invokeModel(@NonNull ModelInvocationRequest request) {
                InvocationMeta meta = new InvocationMeta(
                        runId, graphId, nodeId, superstep, this::isCancelled);
                return modelInvoker.invoke(meta, Objects.requireNonNull(request, "request"));
            }

            @NonNull
            @Override
            public ToolOutcome invokeTool(@NonNull String toolName, @NonNull String argumentsJson) {
                InvocationMeta meta = new InvocationMeta(
                        runId, graphId, nodeId, superstep, this::isCancelled);
                return toolInvoker.invoke(
                        meta,
                        Objects.requireNonNull(toolName, "toolName"),
                        Objects.requireNonNull(argumentsJson, "argumentsJson"));
            }

            @NonNull
            @Override
            public SubAgentInvocationResult invokeSubAgent(@NonNull SubAgentInvocationRequest request) {
                InvocationMeta meta = new InvocationMeta(
                        runId, graphId, nodeId, superstep, this::isCancelled);
                return subAgentInvoker.invoke(meta, Objects.requireNonNull(request, "request"));
            }

            @Nullable
            @Override
            @SuppressWarnings("unchecked")
            public <T> T interrupt(@NonNull String prompt, @Nullable String inputSchemaJson) {
                Objects.requireNonNull(prompt, "prompt");
                if (resumeCursor != null) {
                    int idx = resumeCursor.nextCallIndex();
                    if (resumeCursor.hasValue(idx)) {
                        return (T) resumeCursor.valueAt(idx);
                    }
                }
                throw new WorkflowInterruptException(prompt, inputSchemaJson);
            }

            @Override
            public void logInfo(@NonNull String message) {
                logger.i(TAG, "[wf:" + runId + ":" + nodeId + "@" + superstep + "] " + message);
            }
        };
    }

    private void emitEvent(@NonNull WorkflowRunEvent event) {
        for (EventSubscriptionEntry entry : eventListeners) {
            if (entry.runIdFilter() == null || entry.runIdFilter().equals(event.runId())) {
                try {
                    entry.listener().accept(event);
                } catch (RuntimeException ex) {
                    logger.e(TAG, "Workflow event listener failed for runId=" + event.runId(), ex);
                }
            }
        }
        if (eventBus != null) {
            try {
                eventBus.publish(new EventEnvelope<>(
                        "evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                        event.runId(),
                        WORKFLOW_TOPIC,
                        event.runId(),
                        event.graphId(),
                        event.timestampMs(),
                        event));
            } catch (RuntimeException ex) {
                logger.e(TAG, "Failed to publish workflow event to AgentEventBus", ex);
            }
        }
    }

    @NonNull
    private WorkflowDefinition requireGraph(@NonNull String graphId) {
        WorkflowDefinition graph = graphs.get(Objects.requireNonNull(graphId, "graphId"));
        if (graph == null) {
            throw new IllegalArgumentException("Workflow graph not registered: " + graphId);
        }
        return graph;
    }

    @NonNull
    private static String createRunId() {
        return "wfr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @NonNull
    private static ExecutorService newBoundedPool(
            @NonNull String namePrefix,
            int maxThreads,
            @NonNull AgentFaultPort faultPort) {
        int capped = Math.max(2, maxThreads);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                capped,
                capped,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                daemonFactory(namePrefix, faultPort)) {
            @Override
            protected void afterExecute(Runnable r, Throwable t) {
                super.afterExecute(r, t);
                Throwable effective = t;
                if (effective == null && r instanceof Future<?> future && future.isDone()) {
                    try {
                        future.get();
                    } catch (CancellationException ignored) {
                        return;
                    } catch (ExecutionException ex) {
                        effective = ex.getCause() != null ? ex.getCause() : ex;
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (effective != null) {
                    faultPort.report(
                            AgentFaultPort.Severity.ERROR,
                            AgentFaultPort.Domain.WORKFLOW,
                            "WORKFLOW_TASK_UNCAUGHT",
                            namePrefix,
                            effective.getClass().getSimpleName() + ": " + effective.getMessage(),
                            false,
                            null,
                            null,
                            effective);
                }
            }
        };
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    @NonNull
    private static ThreadFactory daemonFactory(@NonNull String prefix, @NonNull AgentFaultPort faultPort) {
        AtomicInteger seq = new AtomicInteger(1);
        return runnable -> {
            Thread t = new Thread(runnable, prefix + seq.getAndIncrement());
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((thread, ex) -> {
                if (ex != null) {
                    faultPort.report(
                            AgentFaultPort.Severity.ERROR,
                            AgentFaultPort.Domain.WORKFLOW,
                            "WORKFLOW_WORKER_UNCAUGHT",
                            thread.getName() != null ? thread.getName() : prefix,
                            ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                            false,
                            null,
                            null,
                            ex);
                }
            });
            return t;
        };
    }

    private record EventSubscriptionEntry(
            @Nullable String runIdFilter,
            @NonNull Consumer<WorkflowRunEvent> listener) {
    }

    @NonNull
    private static Map<String, WorkflowNodeState> snapshotNodeStates(
            @NonNull Map<String, WorkflowNodeState> nodeStates,
            @NonNull Object nodeStateLock) {
        synchronized (nodeStateLock) {
            return new LinkedHashMap<>(nodeStates);
        }
    }

    @NonNull
    private static List<CompensationRecord> snapshotCompStack(
            @NonNull List<CompensationRecord> compensationStack,
            @NonNull Object nodeStateLock) {
        synchronized (nodeStateLock) {
            return new ArrayList<>(compensationStack);
        }
    }

    @NonNull
    private static Map<String, Map<Integer, Object>> copyResumeValues(
            @NonNull Map<String, Map<Integer, Object>> source) {
        Map<String, Map<Integer, Object>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Integer, Object>> entry : source.entrySet()) {
            copy.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }
        return copy;
    }

    /** 节点级有序多中断游标：每次 interrupt() 按调用序号匹配已恢复值，避免多中断死循环。 */
    private static final class NodeResumeCursor {
        private final Map<Integer, Object> resumeValues;
        private final AtomicInteger callCursor = new AtomicInteger(0);

        NodeResumeCursor(@NonNull Map<Integer, Object> resumeValues) {
            this.resumeValues = new LinkedHashMap<>(resumeValues);
        }

        int nextCallIndex() {
            return callCursor.getAndIncrement();
        }

        boolean hasValue(int index) {
            return resumeValues.containsKey(index);
        }

        @Nullable
        Object valueAt(int index) {
            return resumeValues.get(index);
        }
    }

    private static final class ActiveRunControl implements RetryAndSagaController.RunCancellationView {

        private final Object monitor = new Object();
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile String cancelReason = "";
        private final AtomicBoolean pauseRequested = new AtomicBoolean(false);
        private volatile String pauseReason = "";
        private volatile CountDownLatch cancelLatch = new CountDownLatch(1);
        private final Set<Future<?>> inFlightFutures = Collections.newSetFromMap(new ConcurrentHashMap<>());
        private final AtomicReference<Thread> loopThread = new AtomicReference<>();
        private boolean quiescent = false;
        @Nullable
        private WorkflowStateSnapshot latestQuiescentSnapshot;

        void attachLoopThread(@NonNull Thread thread) {
            synchronized (monitor) {
                this.loopThread.set(thread);
                if (cancelled.get()) {
                    thread.interrupt();
                }
            }
        }

        void detachLoopThread() {
            synchronized (monitor) {
                this.loopThread.set(null);
            }
        }

        void prepareForResume() {
            synchronized (monitor) {
                this.cancelled.set(false);
                this.cancelReason = "";
                this.pauseRequested.set(false);
                this.pauseReason = "";
                this.cancelLatch = new CountDownLatch(1);
                this.quiescent = false;
                this.latestQuiescentSnapshot = null;
            }
        }

        void requestPause(@NonNull String reason) {
            this.pauseReason = reason;
            this.pauseRequested.set(true);
        }

        boolean isPauseRequested() {
            return pauseRequested.get();
        }

        @NonNull
        String pauseReason() {
            return pauseReason;
        }

        void requestCancel(@NonNull String reason) {
            this.cancelReason = reason;
            this.cancelled.set(true);
            this.cancelLatch.countDown();
            for (Future<?> f : inFlightFutures) {
                f.cancel(true);
            }
            synchronized (monitor) {
                Thread running = this.loopThread.get();
                if (running != null) {
                    running.interrupt();
                }
            }
        }

        void markQuiescent(@NonNull WorkflowStateSnapshot snapshot) {
            synchronized (monitor) {
                this.latestQuiescentSnapshot = snapshot;
                this.quiescent = true;
                monitor.notifyAll();
            }
        }

        boolean isQuiescent() {
            synchronized (monitor) {
                return quiescent;
            }
        }

        @Nullable
        WorkflowStateSnapshot awaitQuiescent(long timeoutMs) throws InterruptedException {
            long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
            synchronized (monitor) {
                while (!quiescent) {
                    long remainingNs = deadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) {
                        return null;
                    }
                    long waitMs = remainingNs / 1_000_000L;
                    int waitNanos = (int) (remainingNs % 1_000_000L);
                    monitor.wait(waitMs, waitNanos);
                }
                return latestQuiescentSnapshot;
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
        }

        @NonNull
        @Override
        public String cancelReason() {
            return cancelReason;
        }

        @Override
        public void trackFuture(@NonNull Future<?> future) {
            inFlightFutures.add(future);
            if (cancelled.get()) {
                future.cancel(true);
            }
        }

        @Override
        public void untrackFuture(@NonNull Future<?> future) {
            inFlightFutures.remove(future);
        }

        @Override
        public boolean awaitCancel(long waitMs) throws InterruptedException {
            if (cancelled.get()) {
                return true;
            }
            return cancelLatch.await(waitMs, TimeUnit.MILLISECONDS);
        }
    }

    private static final class NoOpMemoryApi implements MemoryApi {
        static final NoOpMemoryApi INSTANCE = new NoOpMemoryApi();

        @NonNull
        @Override
        public MemoryBackendMode mode() {
            return MemoryBackendMode.DOCUMENT_VAULT;
        }

        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public void setEnabled(boolean enabled) {
        }

        @NonNull
        @Override
        public List<MemoryHit> search(@NonNull MemoryQuery query) {
            return List.of();
        }

        @Override
        public void compact() {
        }

        @NonNull
        @Override
        public String exportMarkdownReport() {
            return "";
        }
    }

    public static final class Builder {
        @Nullable
        private DurableWorkflowCheckpointStore checkpointStore;
        @Nullable
        private AgentClock clock;
        @Nullable
        private AgentLogger logger;
        @Nullable
        private AgentEventBus eventBus;
        @Nullable
        private AgentFaultPort faultPort;
        @Nullable
        private WorkflowPort.ApprovalPublisher approvalPublisher;
        @Nullable
        private MemoryApi memoryApi;
        @Nullable
        private WorkflowExecutionContext.ModelInvoker modelInvoker;
        @Nullable
        private WorkflowExecutionContext.ToolInvoker toolInvoker;
        @Nullable
        private WorkflowExecutionContext.SubAgentInvoker subAgentInvoker;
        @Nullable
        private ExecutorService workflowExecutor;
        @Nullable
        private ExecutorService branchExecutor;
        @Nullable
        private ExecutorService nodeWorkerExecutor;
        private long compensationTimeoutMs = RetryAndSagaController.DEFAULT_COMPENSATION_TIMEOUT_MS;

        @NonNull
        public Builder checkpointStore(@NonNull DurableWorkflowCheckpointStore checkpointStore) {
            this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
            return this;
        }

        @NonNull
        public Builder clock(@NonNull AgentClock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        @NonNull
        public Builder logger(@NonNull AgentLogger logger) {
            this.logger = Objects.requireNonNull(logger, "logger");
            return this;
        }

        @NonNull
        public Builder eventBus(@Nullable AgentEventBus eventBus) {
            this.eventBus = eventBus;
            return this;
        }

        @NonNull
        public Builder faultPort(@Nullable AgentFaultPort faultPort) {
            this.faultPort = faultPort;
            return this;
        }

        @NonNull
        public Builder approvalPublisher(@Nullable WorkflowPort.ApprovalPublisher approvalPublisher) {
            this.approvalPublisher = approvalPublisher;
            return this;
        }

        @NonNull
        public Builder memoryApi(@Nullable MemoryApi memoryApi) {
            this.memoryApi = memoryApi;
            return this;
        }

        @NonNull
        public Builder modelInvoker(@Nullable WorkflowExecutionContext.ModelInvoker modelInvoker) {
            this.modelInvoker = modelInvoker;
            return this;
        }

        @NonNull
        public Builder toolInvoker(@Nullable WorkflowExecutionContext.ToolInvoker toolInvoker) {
            this.toolInvoker = toolInvoker;
            return this;
        }

        @NonNull
        public Builder subAgentInvoker(@Nullable WorkflowExecutionContext.SubAgentInvoker subAgentInvoker) {
            this.subAgentInvoker = subAgentInvoker;
            return this;
        }

        @NonNull
        public Builder executors(
                @NonNull ExecutorService workflowExecutor,
                @NonNull ExecutorService branchExecutor,
                @NonNull ExecutorService nodeWorkerExecutor) {
            this.workflowExecutor = Objects.requireNonNull(workflowExecutor, "workflowExecutor");
            this.branchExecutor = Objects.requireNonNull(branchExecutor, "branchExecutor");
            this.nodeWorkerExecutor = Objects.requireNonNull(nodeWorkerExecutor, "nodeWorkerExecutor");
            return this;
        }

        @NonNull
        public Builder compensationTimeoutMs(long compensationTimeoutMs) {
            this.compensationTimeoutMs = Math.max(100L, compensationTimeoutMs);
            return this;
        }

        @NonNull
        public SuperstepWorkflowEngine build() {
            return new SuperstepWorkflowEngine(this);
        }
    }
}
