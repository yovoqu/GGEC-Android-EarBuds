package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.RunApi;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallOutput;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 统一 Agent 任务协调器（实现 {@link RunApi} 与 {@link SubAgentRunner.ApprovalBridgeRegistrar}）：
 * <ul>
 *   <li>委托 {@link SessionLaneQueue} 实现按 {@code sessionId} 单写者串行及 {@code INTERRUPT / STEER / FOLLOWUP} 策略；</li>
 *   <li>维护活跃 {@link RunHandle} 注册表、仅淘汰终态任务的最近历史有界缓存与事件多播广播；</li>
 *   <li>统一全局 {@link ReasoningLoop.ApprovalBridge} 查找表（涵盖主 Run 与子 Sub-Agent Run），
 *       并接入 {@link ToolPort.TicketResolutionListener} 确保超时/撤销票据立即唤醒等待协程而不悬空；</li>
 *   <li>提供 {@link #shutdown(String)} 优雅关闭，原子级联取消全部在途与排队任务。</li>
 * </ul>
 */
public final class RunCoordinator implements RunApi, SubAgentRunner.ApprovalBridgeRegistrar {

    private static final String TAG = "RunCoordinator";
    private static final int MAX_RECENT_HANDLES = 256;
    private static final int MAX_UNCLAIMED_TICKETS = 64;

    private final ReasoningLoop reasoningLoop;
    private final ToolPort toolPort;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor workerExecutor;
    private final boolean ownsExecutor;
    private final SessionLaneQueue laneQueue;

    private final Map<String, ManagedRun> activeRuns = new ConcurrentHashMap<>();
    private final Map<String, ManagedRun> recentRuns = new ConcurrentHashMap<>();
    private final Deque<String> recentRunOrder = new ArrayDeque<>();
    private final Map<String, ReasoningLoop.ApprovalBridge> approvalBridges = new ConcurrentHashMap<>();
    private final Map<String, ToolCallOutput> unclaimedTicketOutputs = new ConcurrentHashMap<>();
    private final Deque<String> unclaimedTicketOrder = new ArrayDeque<>();
    private final Map<String, CancellationScope> activeSessionScopes = new ConcurrentHashMap<>();
    private final Map<String, ManagedRun> activeSessionRuns = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<RunEvent>> globalListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public RunCoordinator(
            @NonNull ReasoningLoop reasoningLoop,
            @NonNull ToolPort toolPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(reasoningLoop, toolPort, clock, logger, createDefaultWorkerPool(), true);
    }

    public RunCoordinator(
            @NonNull ReasoningLoop reasoningLoop,
            @NonNull ToolPort toolPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor workerExecutor) {
        this(reasoningLoop, toolPort, clock, logger, workerExecutor, false);
    }

    private RunCoordinator(
            @NonNull ReasoningLoop reasoningLoop,
            @NonNull ToolPort toolPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor workerExecutor,
            boolean ownsExecutor) {
        this.reasoningLoop = Objects.requireNonNull(reasoningLoop, "reasoningLoop");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
        this.ownsExecutor = ownsExecutor;
        this.laneQueue = new SessionLaneQueue(workerExecutor, logger);
        this.toolPort.setTicketResolutionListener(this::onTicketTerminated);
        if (reasoningLoop.subAgentPort() instanceof SubAgentRunner subAgentRunner) {
            subAgentRunner.setApprovalBridgeRegistrar(this);
        }
    }

    @Override
    public void register(@NonNull String childRunId, @NonNull ReasoningLoop.ApprovalBridge bridge) {
        Objects.requireNonNull(childRunId, "childRunId");
        Objects.requireNonNull(bridge, "bridge");
        bridge.setPreResolvedLookup(this::consumeUnclaimedTicketOutput);
        approvalBridges.put(childRunId, bridge);
    }

    @Override
    public void unregister(@NonNull String childRunId) {
        approvalBridges.remove(Objects.requireNonNull(childRunId, "childRunId"));
    }

    private void onTicketTerminated(
            @NonNull PendingApproval approval,
            @NonNull ApprovalResolution resolution,
            @NonNull ToolCallOutput output) {
        String runId = approval.runId();
        if (runId != null) {
            ReasoningLoop.ApprovalBridge direct = approvalBridges.get(runId);
            if (direct != null) {
                if (direct.wasAlreadyResolved(approval.approvalId())) {
                    return;
                }
                if (direct.completeTicket(approval.approvalId(), output)) {
                    return;
                }
            }
        }
        for (ReasoningLoop.ApprovalBridge bridge : approvalBridges.values()) {
            if (bridge.wasAlreadyResolved(approval.approvalId())) {
                return;
            }
            if (bridge.completeTicket(approval.approvalId(), output)) {
                return;
            }
        }
        recordUnclaimedTicketOutput(approval.approvalId(), output);
    }

    private void recordUnclaimedTicketOutput(@NonNull String approvalId, @NonNull ToolCallOutput output) {
        unclaimedTicketOutputs.put(approvalId, output);
        synchronized (unclaimedTicketOrder) {
            unclaimedTicketOrder.addLast(approvalId);
            while (unclaimedTicketOrder.size() > MAX_UNCLAIMED_TICKETS) {
                String oldest = unclaimedTicketOrder.pollFirst();
                if (oldest != null) {
                    unclaimedTicketOutputs.remove(oldest);
                }
            }
        }
    }

    @Nullable
    private ToolCallOutput consumeUnclaimedTicketOutput(@NonNull String approvalId) {
        ToolCallOutput removed = unclaimedTicketOutputs.remove(approvalId);
        if (removed != null) {
            synchronized (unclaimedTicketOrder) {
                unclaimedTicketOrder.remove(approvalId);
            }
        }
        return removed;
    }

    /** 跨主 Run 与子 Sub-Agent Run 路由 HITL 审批裁决。 */
    public boolean resolveApprovalAny(@NonNull ApprovalResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        for (ReasoningLoop.ApprovalBridge bridge : approvalBridges.values()) {
            if (bridge.ownsTicket(resolution.ticketId()) && bridge.resolve(resolution)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    public AgentSubscription subscribeAll(@NonNull Consumer<RunEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        globalListeners.addIfAbsent(listener);
        return () -> globalListeners.remove(listener);
    }

    /** 获取某会话当前正在运行的顶层 {@link CancellationScope}（供 Agent-as-Tool 绑定父取消树）。 */
    @Nullable
    public CancellationScope activeScopeForSession(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        return activeSessionScopes.get(sessionId);
    }

    @NonNull
    @Override
    public RunHandle submitRun(@NonNull RunRequest request) {
        return submitRun(request, SessionLaneQueue.LanePolicy.FOLLOWUP);
    }

    /** 按显式泳道策略（{@code INTERRUPT / STEER / FOLLOWUP}）提交任务。 */
    @NonNull
    public RunHandle submitRun(
            @NonNull RunRequest request,
            @NonNull SessionLaneQueue.LanePolicy policy) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(policy, "policy");
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "");
        ReasoningLoop.ApprovalBridge bridge = new ReasoningLoop.ApprovalBridge(toolPort);
        bridge.setPreResolvedLookup(this::consumeUnclaimedTicketOutput);
        ManagedRun managed = new ManagedRun(
                runId,
                request,
                CancellationScope.root("run:" + runId),
                bridge,
                clock,
                this::broadcastGlobalEvent);

        if (shuttingDown.get()) {
            managed.completeQueuedCancellation("RunCoordinator is shutting down");
            recordTerminalRecent(managed);
            return managed;
        }

        activeRuns.put(runId, managed);
        approvalBridges.put(runId, bridge);

        SessionLaneQueue.LaneTask task = new SessionLaneQueue.LaneTask() {
            @Override
            public void run() {
                executeManagedRun(managed);
            }

            @Override
            public void cancel(@NonNull String reason) {
                managed.cancel(reason);
            }

            @Override
            public boolean steer(@NonNull String steeringInstruction) {
                return managed.steer(steeringInstruction);
            }
        };
        String steeringInstruction = policy == SessionLaneQueue.LanePolicy.STEER
                ? request.userMessage().plainText()
                : null;
        boolean enqueued = laneQueue.enqueue(request.sessionId(), policy, task, steeringInstruction);
        if (!enqueued) {
            activeRuns.remove(runId);
            approvalBridges.remove(runId);
            managed.scope.close();
            ManagedRun active = activeSessionRuns.get(request.sessionId());
            if (active != null) {
                return active;
            }
            managed.completeSteeredAbsorbed();
            return managed;
        }
        return managed;
    }

    /** 向指定会话当前活跃的 Run 投递纠偏指令。 */
    public boolean steerSession(@NonNull String sessionId, @NonNull String instruction) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(instruction, "instruction");
        if (instruction.isBlank()) {
            return false;
        }
        return laneQueue.steerActive(sessionId, instruction.trim());
    }

    /** 取消指定会话下的全部在途与排队任务。 */
    public int cancelSession(@NonNull String sessionId, @Nullable String reason) {
        String normalized = (reason == null || reason.isBlank()) ? "Cancelled by caller" : reason;
        return laneQueue.cancelSession(sessionId, normalized);
    }

    public int activeLaneCount() {
        return laneQueue.activeLaneCount();
    }

    @Nullable
    @Override
    public RunHandle getRunHandle(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        ManagedRun active = activeRuns.get(runId);
        return active != null ? active : recentRuns.get(runId);
    }

    @Override
    public boolean cancelRun(@NonNull String runId, @Nullable String reason) {
        Objects.requireNonNull(runId, "runId");
        ManagedRun managed = activeRuns.get(runId);
        if (managed == null) {
            return false;
        }
        managed.cancel(reason);
        return true;
    }

    @Override
    public boolean pauseRun(@NonNull String runId, @Nullable String reason) {
        Objects.requireNonNull(runId, "runId");
        ManagedRun managed = activeRuns.get(runId);
        return managed != null && managed.pause(reason);
    }

    @Override
    public boolean resumeRun(@NonNull String runId, @Nullable String resumeNote) {
        Objects.requireNonNull(runId, "runId");
        ManagedRun managed = activeRuns.get(runId);
        return managed != null && managed.resume(resumeNote);
    }

    @Override
    public boolean steerRun(@NonNull String runId, @NonNull String instruction) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(instruction, "instruction");
        ManagedRun managed = activeRuns.get(runId);
        return managed != null && managed.steer(instruction);
    }

    @NonNull
    @Override
    public List<RunHandle> listActiveRuns() {
        List<RunHandle> result = new ArrayList<>();
        for (ManagedRun run : activeRuns.values()) {
            if (!run.state().isTerminal()) {
                result.add(run);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public boolean resolveApproval(@NonNull String runId, @NonNull ApprovalResolution resolution) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(resolution, "resolution");
        ReasoningLoop.ApprovalBridge bridge = approvalBridges.get(runId);
        if (bridge == null) {
            return false;
        }
        return bridge.resolve(resolution);
    }

    /** 优雅关闭：拒绝新提交，原子级联取消全部活跃与排队任务，并在自持线程池时关闭线程池。 */
    public void shutdown(@Nullable String reason) {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        String effectiveReason = (reason == null || reason.isBlank()) ? "Coordinator shutdown" : reason;
        for (ManagedRun run : activeRuns.values()) {
            run.cancel(effectiveReason);
        }
        if (ownsExecutor && workerExecutor instanceof ExecutorService es) {
            es.shutdown();
        }
    }

    private void executeManagedRun(@NonNull ManagedRun managed) {
        String sessionId = managed.sessionId();
        if (!managed.markStarted()) {
            // 排队期间已被取消，直接退出释放泳道
            activeRuns.remove(managed.runId());
            approvalBridges.remove(managed.runId());
            recordTerminalRecent(managed);
            return;
        }
        activeSessionScopes.put(sessionId, managed.scope);
        activeSessionRuns.put(sessionId, managed);
        try {
            RunResult result = reasoningLoop.execute(
                    managed.runId(),
                    managed.request,
                    managed.scope,
                    managed.approvalBridge,
                    new ReasoningLoop.RunSink() {
                        @Override
                        public void onStateChanged(
                                @NonNull AgentRunState previous,
                                @NonNull AgentRunState current,
                                @Nullable String reason) {
                            managed.setState(current);
                        }

                        @Override
                        public void onEvent(@NonNull RunEvent event) {
                            managed.dispatchEvent(event);
                        }
                    },
                    managed.pauseGate,
                    managed.pendingSteering,
                    0);
            managed.complete(result);
        } catch (RuntimeException ex) {
            logger.e(TAG, "Unhandled exception in ReasoningLoop for run=" + managed.runId(), ex);
            AgentError err = AgentError.of(
                    AgentError.Kind.INTERNAL,
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            managed.failUnexpected(err);
        } finally {
            activeSessionRuns.remove(sessionId, managed);
            activeSessionScopes.remove(sessionId, managed.scope);
            activeRuns.remove(managed.runId());
            approvalBridges.remove(managed.runId());
            recordTerminalRecent(managed);
            managed.scope.close();
        }
    }

    /** 仅将已进入终态的任务写入有界历史缓存并淘汰最旧终态任务，绝不丢失活跃任务。 */
    private void recordTerminalRecent(@NonNull ManagedRun run) {
        if (!run.state().isTerminal()) {
            return;
        }
        recentRuns.put(run.runId(), run);
        synchronized (recentRunOrder) {
            recentRunOrder.addLast(run.runId());
            while (recentRunOrder.size() > MAX_RECENT_HANDLES) {
                String oldest = recentRunOrder.pollFirst();
                if (oldest != null) {
                    recentRuns.remove(oldest);
                }
            }
        }
    }

    private void broadcastGlobalEvent(@NonNull RunEvent event) {
        for (Consumer<RunEvent> listener : globalListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ex) {
                logger.w(TAG, "Global RunEvent listener failed: " + ex.getMessage());
            }
        }
    }

    @NonNull
    private static ExecutorService createDefaultWorkerPool() {
        AtomicInteger seq = new AtomicInteger(1);
        return Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "yoagent-run-lane-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private final class ManagedRun implements RunHandle {
        private final String runId;
        private final RunRequest request;
        private final CancellationScope scope;
        private final ReasoningLoop.ApprovalBridge approvalBridge;
        private final PauseGate pauseGate = new PauseGate();
        private final Queue<String> pendingSteering = new ConcurrentLinkedQueue<>();
        private final AgentClock clock;
        private final Consumer<RunEvent> globalSink;
        private final CompletableFuture<RunResult> completion = new CompletableFuture<>();
        private final CopyOnWriteArrayList<Consumer<RunEvent>> listeners = new CopyOnWriteArrayList<>();
        private final Object lifecycleLock = new Object();

        private volatile AgentRunState state = AgentRunState.QUEUED;
        private boolean started;

        ManagedRun(
                @NonNull String runId,
                @NonNull RunRequest request,
                @NonNull CancellationScope scope,
                @NonNull ReasoningLoop.ApprovalBridge approvalBridge,
                @NonNull AgentClock clock,
                @NonNull Consumer<RunEvent> globalSink) {
            this.runId = runId;
            this.request = request;
            this.scope = scope;
            this.approvalBridge = approvalBridge;
            this.clock = clock;
            this.globalSink = globalSink;
        }

        @NonNull
        @Override
        public String runId() {
            return runId;
        }

        @NonNull
        @Override
        public String sessionId() {
            return request.sessionId();
        }

        @NonNull
        @Override
        public AgentRunState state() {
            return state;
        }

        @NonNull
        @Override
        public AgentSubscription subscribe(@NonNull Consumer<RunEvent> listener) {
            Objects.requireNonNull(listener, "listener");
            listeners.addIfAbsent(listener);
            return () -> listeners.remove(listener);
        }

        @Override
        public void cancel(@Nullable String reason) {
            String normalized = (reason == null || reason.isBlank()) ? "Cancelled by caller" : reason;
            boolean cancelledWhileQueued = false;
            synchronized (lifecycleLock) {
                if (state.isTerminal()) {
                    return;
                }
                if (!started && state == AgentRunState.QUEUED) {
                    state = AgentRunState.CANCELLED;
                    cancelledWhileQueued = true;
                }
            }
            pauseGate.cancel();
            scope.cancel(normalized);
            if (cancelledWhileQueued) {
                emitQueuedCancellation(normalized);
            }
        }

        @Override
        public boolean pause(@Nullable String reason) {
            synchronized (lifecycleLock) {
                if (state.isTerminal()) {
                    return false;
                }
            }
            return pauseGate.requestPause(reason);
        }

        @Override
        public boolean resume(@Nullable String resumeNote) {
            synchronized (lifecycleLock) {
                if (state.isTerminal()) {
                    return false;
                }
            }
            return pauseGate.resume(resumeNote);
        }

        @Override
        public boolean steer(@NonNull String instruction) {
            Objects.requireNonNull(instruction, "instruction");
            if (instruction.isBlank()) {
                return false;
            }
            synchronized (lifecycleLock) {
                if (state.isTerminal()) {
                    return false;
                }
            }
            pendingSteering.offer(instruction.trim());
            return true;
        }

        void completeSteeredAbsorbed() {
            synchronized (lifecycleLock) {
                state = AgentRunState.COMPLETED;
            }
            completion.complete(new RunResult(
                    runId,
                    request.sessionId(),
                    request.agentId(),
                    AgentRunState.COMPLETED,
                    null,
                    AgentUsage.EMPTY,
                    0,
                    0,
                    0,
                    null,
                    0L));
        }

        @NonNull
        @Override
        public CompletableFuture<RunResult> awaitCompletion() {
            return completion;
        }

        boolean markStarted() {
            synchronized (lifecycleLock) {
                if (state.isTerminal() || scope.isCancelled()) {
                    if (!state.isTerminal()) {
                        state = AgentRunState.CANCELLED;
                        emitQueuedCancellation(scope.cancellationReason());
                    }
                    return false;
                }
                started = true;
                return true;
            }
        }

        void setState(@NonNull AgentRunState next) {
            synchronized (lifecycleLock) {
                if (!state.isTerminal()) {
                    state = next;
                }
            }
        }

        void complete(@NonNull RunResult result) {
            synchronized (lifecycleLock) {
                state = result.finalState();
            }
            completion.complete(result);
        }

        void completeQueuedCancellation(@NonNull String reason) {
            synchronized (lifecycleLock) {
                state = AgentRunState.CANCELLED;
            }
            scope.cancel(reason);
            emitQueuedCancellation(reason);
        }

        void failUnexpected(@NonNull AgentError error) {
            AgentRunState prev;
            synchronized (lifecycleLock) {
                if (state.isTerminal()) {
                    return;
                }
                prev = state;
                state = AgentRunState.FAILED;
            }
            long now = clock.nowMs();
            dispatchEvent(new RunEvent.StateChanged(
                    runId, request.sessionId(), prev, AgentRunState.FAILED, error.detail(), now));
            RunResult result = new RunResult(
                    runId,
                    request.sessionId(),
                    request.agentId(),
                    AgentRunState.FAILED,
                    null,
                    AgentUsage.EMPTY,
                    0,
                    0,
                    0,
                    error,
                    0L);
            dispatchEvent(new RunEvent.RunCompleted(runId, request.sessionId(), result, now));
            completion.complete(result);
        }

        private void emitQueuedCancellation(@Nullable String reason) {
            long now = clock.nowMs();
            dispatchEvent(new RunEvent.StateChanged(
                    runId, request.sessionId(), AgentRunState.QUEUED, AgentRunState.CANCELLED, reason, now));
            RunResult result = new RunResult(
                    runId,
                    request.sessionId(),
                    request.agentId(),
                    AgentRunState.CANCELLED,
                    null,
                    AgentUsage.EMPTY,
                    0,
                    0,
                    0,
                    null,
                    0L);
            dispatchEvent(new RunEvent.RunCompleted(runId, request.sessionId(), result, now));
            activeRuns.remove(runId);
            completion.complete(result);
        }

        void dispatchEvent(@NonNull RunEvent event) {
            for (Consumer<RunEvent> listener : listeners) {
                try {
                    listener.accept(event);
                } catch (RuntimeException ex) {
                    logger.w(TAG, "RunHandle listener failed for run=" + runId + ": " + ex.getMessage());
                }
            }
            globalSink.accept(event);
        }
    }
}
