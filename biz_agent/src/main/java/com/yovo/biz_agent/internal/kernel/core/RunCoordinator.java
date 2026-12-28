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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 统一 Agent 任务协调器（实现 {@link RunApi}）：
 * <ul>
 *   <li>按 {@code sessionId} 维护串行 Actor 泳道队列（同会话严格 FIFO 串行，跨会话并发隔离执行）；</li>
 *   <li>维护活跃 {@link RunHandle} 注册表、最近完成历史有界缓存、事件多播广播与 HITL 审批路由；</li>
 *   <li>提供 {@link #shutdown(String)} 优雅关闭，原子级联取消全部在途与排队任务。</li>
 * </ul>
 */
public final class RunCoordinator implements RunApi {

    private static final String TAG = "RunCoordinator";
    private static final int MAX_RECENT_HANDLES = 256;

    private final ReasoningLoop reasoningLoop;
    private final ToolPort toolPort;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor workerExecutor;
    private final boolean ownsExecutor;

    private final Map<String, ManagedRun> activeRuns = new ConcurrentHashMap<>();
    private final Map<String, ManagedRun> recentRuns = new ConcurrentHashMap<>();
    private final Deque<String> recentRunOrder = new ArrayDeque<>();
    private final Map<String, SessionLane> sessionLanes = new ConcurrentHashMap<>();
    private final Map<String, CancellationScope> activeSessionScopes = new ConcurrentHashMap<>();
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
        Objects.requireNonNull(request, "request");
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "");
        ManagedRun managed = new ManagedRun(
                runId,
                request,
                CancellationScope.root("run:" + runId),
                new ReasoningLoop.ApprovalBridge(toolPort),
                clock,
                this::broadcastGlobalEvent);

        if (shuttingDown.get()) {
            managed.completeQueuedCancellation("RunCoordinator is shutting down");
            recordRecent(managed);
            return managed;
        }

        activeRuns.put(runId, managed);
        recordRecent(managed);

        enqueueOnSessionLane(request.sessionId(), () -> executeManagedRun(managed));
        return managed;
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
        ManagedRun managed = activeRuns.get(runId);
        if (managed == null) {
            return false;
        }
        return managed.approvalBridge.resolve(resolution);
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
            return;
        }
        activeSessionScopes.put(sessionId, managed.scope);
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
                    });
            managed.complete(result);
        } catch (RuntimeException ex) {
            logger.e(TAG, "Unhandled exception in ReasoningLoop for run=" + managed.runId(), ex);
            AgentError err = AgentError.of(
                    AgentError.Kind.INTERNAL,
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            managed.failUnexpected(err);
        } finally {
            activeSessionScopes.remove(sessionId, managed.scope);
            activeRuns.remove(managed.runId());
            managed.scope.close();
        }
    }

    private void enqueueOnSessionLane(@NonNull String sessionId, @NonNull Runnable task) {
        while (true) {
            SessionLane lane = sessionLanes.computeIfAbsent(sessionId, k -> new SessionLane());
            boolean shouldSchedule;
            synchronized (lane) {
                if (lane.retired) {
                    continue;
                }
                lane.queue.addLast(task);
                if (!lane.running) {
                    lane.running = true;
                    shouldSchedule = true;
                } else {
                    shouldSchedule = false;
                }
            }
            if (shouldSchedule) {
                scheduleLaneDrain(sessionId, lane);
            }
            return;
        }
    }

    private void scheduleLaneDrain(@NonNull String sessionId, @NonNull SessionLane lane) {
        workerExecutor.execute(() -> {
            while (true) {
                Runnable next;
                synchronized (lane) {
                    next = lane.queue.pollFirst();
                    if (next == null) {
                        lane.running = false;
                        lane.retired = true;
                        // 无待执行任务时原子退休并移除空泳道，防止内存泄漏且杜绝并发竞态
                        sessionLanes.remove(sessionId, lane);
                        return;
                    }
                }
                try {
                    next.run();
                } catch (RuntimeException ex) {
                    logger.e(TAG, "Session lane task threw unexpected exception: session=" + sessionId, ex);
                }
            }
        });
    }

    private void recordRecent(@NonNull ManagedRun run) {
        recentRuns.put(run.runId(), run);
        synchronized (recentRunOrder) {
            recentRunOrder.addLast(run.runId());
            while (recentRunOrder.size() > MAX_RECENT_HANDLES) {
                String evicted = recentRunOrder.pollFirst();
                if (evicted != null && !activeRuns.containsKey(evicted)) {
                    recentRuns.remove(evicted);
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

    private static final class SessionLane {
        final Deque<Runnable> queue = new ArrayDeque<>();
        boolean running;
        boolean retired;
    }

    private final class ManagedRun implements RunHandle {
        private final String runId;
        private final RunRequest request;
        private final CancellationScope scope;
        private final ReasoningLoop.ApprovalBridge approvalBridge;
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
            scope.cancel(normalized);
            if (cancelledWhileQueued) {
                emitQueuedCancellation(normalized);
            }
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
