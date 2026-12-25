package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.CheckpointStore;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.WorkflowGraph;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * LangGraph 风格确定性状态图执行器：
 * 每执行完一个节点自动落盘 Checkpoint，完整支持 {@link #launch} 与 {@link #resume} 断点续跑。
 */
public final class WorkflowRunner {

    private static final String TAG = "WorkflowRunner";
    private static final int MAX_STEPS = 32;

    private final CheckpointStore checkpointStore;
    private final MemoryService memoryService;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor ioExecutor;

    public WorkflowRunner(
            @NonNull CheckpointStore checkpointStore,
            @NonNull MemoryService memoryService,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor ioExecutor) {
        this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
    }

    @NonNull
    public String launch(@NonNull AgentPlugin plugin, @NonNull Map<String, Object> inputs) {
        WorkflowGraph graph = requireGraph(plugin);
        String runId = "wf_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String traceId = tracer.newTraceId();
        String agentId = plugin.spec().descriptor().id();
        ioExecutor.execute(() -> executeGraph(
                runId, traceId, agentId, graph, graph.startNodeId(), new LinkedHashMap<>(inputs)));
        return runId;
    }

    /**
     * 从持久化 Checkpoint 断点恢复被 {@link WorkflowGraph.StepResult.AwaitApproval} 挂起的工作流。
     */
    public void resume(
            @NonNull String runId,
            @NonNull AgentPlugin plugin,
            @NonNull Map<String, Object> approvalDelta) {
        WorkflowGraph graph = requireGraph(plugin);
        ioExecutor.execute(() -> {
            CheckpointStore.Checkpoint cp = checkpointStore.load(runId);
            if (cp == null) {
                logger.w(TAG, "Cannot resume workflow: checkpoint not found runId=" + runId);
                return;
            }
            Map<String, Object> restored = new LinkedHashMap<>(cp.stateJsonValues());
            restored.putAll(approvalDelta);
            String traceId = tracer.newTraceId();
            logger.i(TAG, "Resuming workflow runId=" + runId + " from node=" + cp.nextNodeId());
            executeGraph(runId, traceId, cp.agentId(), graph, cp.nextNodeId(), restored);
        });
    }

    @NonNull
    private static WorkflowGraph requireGraph(@NonNull AgentPlugin plugin) {
        WorkflowGraph graph = plugin.workflowGraph();
        if (graph == null) {
            throw new IllegalArgumentException(
                    "Agent does not provide WorkflowGraph: " + plugin.spec().descriptor().id());
        }
        return graph;
    }

    private void executeGraph(
            @NonNull String runId,
            @NonNull String traceId,
            @NonNull String agentId,
            @NonNull WorkflowGraph graph,
            @NonNull String startNodeId,
            @NonNull Map<String, Object> state) {
        AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "gen_ai.workflow.run",
                Map.of("agent.id", agentId, "run.id", runId));
        WorkflowGraph.WorkflowContext ctx = buildContext(runId, traceId);

        String currentNodeId = startNodeId;
        for (int step = 0; step < MAX_STEPS; step++) {
            WorkflowGraph.Node node = graph.findNode(currentNodeId);
            WorkflowGraph.StepResult result;
            try {
                result = node.execute(Map.copyOf(state), ctx);
            } catch (RuntimeException ex) {
                logger.e(TAG, "Workflow node crashed runId=" + runId + " node=" + currentNodeId, ex);
                span.endError("NODE_EXCEPTION");
                return;
            }
            if (result instanceof WorkflowGraph.StepResult.Next next) {
                state.putAll(next.stateDelta());
                checkpointStore.save(new CheckpointStore.Checkpoint(
                        runId, agentId, next.nextNodeId(), stringifyState(state), clock.nowMs()));
                currentNodeId = next.nextNodeId();
            } else if (result instanceof WorkflowGraph.StepResult.AwaitApproval approval) {
                state.putAll(approval.stateDelta());
                checkpointStore.save(new CheckpointStore.Checkpoint(
                        runId, agentId, approval.resumeNodeId(), stringifyState(state), clock.nowMs()));
                logger.i(TAG, "Workflow paused for approval runId=" + runId + " summary=" + approval.approvalSummary());
                span.endOk();
                return;
            } else if (result instanceof WorkflowGraph.StepResult.Complete) {
                checkpointStore.delete(runId);
                span.endOk();
                return;
            } else if (result instanceof WorkflowGraph.StepResult.Fail fail) {
                logger.w(TAG, "Workflow failed runId=" + runId + " reason=" + fail.reason());
                span.endError(fail.reason());
                return;
            }
        }
        logger.w(TAG, "Workflow exceeded max steps runId=" + runId);
        span.endError("MAX_STEPS_EXCEEDED");
    }

    private WorkflowGraph.WorkflowContext buildContext(@NonNull String runId, @NonNull String traceId) {
        MemoryApi memoryView = new MemoryApi() {
            @NonNull
            @Override
            public MemoryBackendMode mode() {
                return memoryService.mode();
            }

            @Override
            public boolean isEnabled() {
                return memoryService.isEnabled();
            }

            @Override
            public void setEnabled(boolean enabled) {
                memoryService.setEnabled(enabled);
            }

            @NonNull
            @Override
            public List<MemoryHit> search(@NonNull MemoryQuery query) {
                return memoryService.retrieve(query);
            }

            @Override
            public void compact() {
                memoryService.compact();
            }

            @NonNull
            @Override
            public String exportMarkdownReport() {
                return memoryService.exportMarkdownReport();
            }
        };
        return new WorkflowGraph.WorkflowContext() {
            @NonNull
            @Override
            public String runId() {
                return runId;
            }

            @NonNull
            @Override
            public String traceId() {
                return traceId;
            }

            @Override
            public long nowMs() {
                return clock.nowMs();
            }

            @NonNull
            @Override
            public MemoryApi memory() {
                return memoryView;
            }

            @NonNull
            @Override
            public List<MemoryEpisode> recentEpisodes(int limit) {
                return memoryService.recentEpisodes(limit);
            }

            @Override
            public void upsertMemoryFact(@NonNull MemoryFact fact) {
                memoryService.upsertFact(fact);
            }

            @Override
            public void logInfo(@NonNull String message) {
                logger.i(TAG, "[wf:" + runId + "] " + message);
            }
        };
    }

    private static Map<String, String> stringifyState(Map<String, Object> state) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : state.entrySet()) {
            if (e.getValue() != null) {
                out.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        return out;
    }
}
