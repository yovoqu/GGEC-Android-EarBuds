package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 严格因果保序的读写屏障批次调度器：
 * <p>
 * 给定一批调用 {@code [readA, readB, writeC, readD, writeE]}，按以下规则切分为因果屏障段：
 * <ol>
 *   <li>连续的只读调用 {@code [readA, readB]} 归入同一个并行段，在并发上限（{@code maxParallelReads}）约束下真并发执行；</li>
 *   <li>每个非只读（写/变更/未知）调用独占一个串行屏障段 {@code [writeC]}，必须等待前序段全部完成后方可执行；</li>
 *   <li>后续 {@code [readD]} 严格等待 {@code writeC} 完成后方可启动，绝不允许越过写屏障抢跑；</li>
 *   <li>若任一段中出现 HITL 挂起审批，则等待当前段已派发调用收敛后立即挂起批次，绝不启动后续段。</li>
 * </ol>
 */
public final class ToolBatchScheduler {

    public static final int DEFAULT_MAX_PARALLEL_READS = 4;

    /** 带原始序号的批次调用项（用于最终严格按请求原序回填输出）。 */
    public record IndexedCall(int index, @NonNull ToolCallRequest request) {
        public IndexedCall {
            Objects.requireNonNull(request, "request");
        }
    }

    /** 因果屏障分段。 */
    public record BarrierSegment(boolean parallelReadGroup, @NonNull List<IndexedCall> calls) {
        public BarrierSegment {
            calls = List.copyOf(Objects.requireNonNull(calls, "calls"));
        }
    }

    /** 单步调用结果：完成或因 HITL 挂起。 */
    public sealed interface StepResult {
        record Done(@NonNull ToolCallOutput output) implements StepResult {
            public Done {
                Objects.requireNonNull(output, "output");
            }
        }

        record Suspended(@NonNull PendingApproval ticket) implements StepResult {
            public Suspended {
                Objects.requireNonNull(ticket, "ticket");
            }
        }
    }

    @FunctionalInterface
    public interface SingleCallInvoker {
        void invoke(@NonNull ToolCallRequest request, @NonNull Consumer<StepResult> callback);
    }

    private final Executor workerExecutor;
    private final int maxParallelReads;

    public ToolBatchScheduler(@NonNull Executor workerExecutor) {
        this(workerExecutor, DEFAULT_MAX_PARALLEL_READS);
    }

    public ToolBatchScheduler(@NonNull Executor workerExecutor, int maxParallelReads) {
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
        this.maxParallelReads = Math.max(1, maxParallelReads);
    }

    /**
     * 将调用序列切分为因果保序屏障段。
     */
    @NonNull
    public static List<BarrierSegment> partition(
            @NonNull List<ToolCallRequest> calls,
            @NonNull Predicate<ToolCallRequest> isReadOnly) {
        Objects.requireNonNull(calls, "calls");
        Objects.requireNonNull(isReadOnly, "isReadOnly");
        if (calls.isEmpty()) {
            return List.of();
        }
        List<BarrierSegment> segments = new ArrayList<>();
        List<IndexedCall> currentReadGroup = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            ToolCallRequest call = Objects.requireNonNull(calls.get(i), "call[" + i + "]");
            IndexedCall indexed = new IndexedCall(i, call);
            if (isReadOnly.test(call)) {
                currentReadGroup.add(indexed);
            } else {
                if (!currentReadGroup.isEmpty()) {
                    segments.add(new BarrierSegment(true, currentReadGroup));
                    currentReadGroup = new ArrayList<>();
                }
                segments.add(new BarrierSegment(false, List.of(indexed)));
            }
        }
        if (!currentReadGroup.isEmpty()) {
            segments.add(new BarrierSegment(true, currentReadGroup));
        }
        return List.copyOf(segments);
    }

    /**
     * 按因果屏障段执行工具批次，并在全部完成或命中 HITL 审批挂起时回调结果。
     */
    public void schedule(
            @NonNull List<ToolCallRequest> calls,
            @NonNull Predicate<ToolCallRequest> isReadOnly,
            @NonNull BooleanSupplier cancelled,
            @NonNull SingleCallInvoker invoker,
            @NonNull Function<ToolCallRequest, ToolCallOutput> cancelledFactory,
            @NonNull Consumer<ToolBatchDispatchResult> callback) {
        Objects.requireNonNull(calls, "calls");
        Objects.requireNonNull(isReadOnly, "isReadOnly");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(invoker, "invoker");
        Objects.requireNonNull(cancelledFactory, "cancelledFactory");
        Objects.requireNonNull(callback, "callback");

        if (calls.isEmpty()) {
            callback.accept(new ToolBatchDispatchResult.Completed(List.of()));
            return;
        }

        List<BarrierSegment> segments = partition(calls, isReadOnly);
        BatchRun run = new BatchRun(
                calls.size(),
                segments,
                cancelled,
                invoker,
                cancelledFactory,
                callback,
                workerExecutor,
                maxParallelReads);
        run.start();
    }

    private static final class BatchRun {
        private final ToolCallOutput[] outputs;
        private final PendingApproval[] suspendedTickets;
        private final List<BarrierSegment> segments;
        private final BooleanSupplier cancelled;
        private final SingleCallInvoker invoker;
        private final Function<ToolCallRequest, ToolCallOutput> cancelledFactory;
        private final Consumer<ToolBatchDispatchResult> callback;
        private final Executor workerExecutor;
        private final int maxParallelReads;

        private final Object pumpLock = new Object();
        private int nextSegmentIndex = 0;
        private boolean inFlightSegment = false;
        private boolean pumping = false;
        private boolean repumpRequested = false;
        private final AtomicBoolean finalized = new AtomicBoolean(false);

        BatchRun(
                int totalCalls,
                @NonNull List<BarrierSegment> segments,
                @NonNull BooleanSupplier cancelled,
                @NonNull SingleCallInvoker invoker,
                @NonNull Function<ToolCallRequest, ToolCallOutput> cancelledFactory,
                @NonNull Consumer<ToolBatchDispatchResult> callback,
                @NonNull Executor workerExecutor,
                int maxParallelReads) {
            this.outputs = new ToolCallOutput[totalCalls];
            this.suspendedTickets = new PendingApproval[totalCalls];
            this.segments = segments;
            this.cancelled = cancelled;
            this.invoker = invoker;
            this.cancelledFactory = cancelledFactory;
            this.callback = callback;
            this.workerExecutor = workerExecutor;
            this.maxParallelReads = maxParallelReads;
        }

        void start() {
            pump();
        }

        private void pump() {
            synchronized (pumpLock) {
                if (pumping) {
                    repumpRequested = true;
                    return;
                }
                pumping = true;
            }
            try {
                while (true) {
                    BarrierSegment toRun = null;
                    boolean shouldCancelFill = false;
                    int cancelFromIdx = 0;
                    boolean shouldComplete = false;
                    synchronized (pumpLock) {
                        repumpRequested = false;
                        if (finalized.get() || inFlightSegment) {
                            pumping = false;
                            return;
                        }
                        if (nextSegmentIndex >= segments.size()) {
                            shouldComplete = true;
                        } else if (cancelled.getAsBoolean()) {
                            shouldCancelFill = true;
                            cancelFromIdx = nextSegmentIndex;
                        } else {
                            toRun = segments.get(nextSegmentIndex);
                            inFlightSegment = true;
                        }
                    }
                    if (shouldComplete) {
                        completeBatch();
                        synchronized (pumpLock) {
                            pumping = false;
                        }
                        return;
                    }
                    if (shouldCancelFill) {
                        fillRemainingCancelled(cancelFromIdx);
                        completeBatch();
                        synchronized (pumpLock) {
                            pumping = false;
                        }
                        return;
                    }
                    runSegment(toRun, () -> {
                        synchronized (pumpLock) {
                            inFlightSegment = false;
                            nextSegmentIndex++;
                        }
                        pump();
                    });
                    synchronized (pumpLock) {
                        if (!repumpRequested && inFlightSegment) {
                            pumping = false;
                            return;
                        }
                    }
                }
            } catch (RuntimeException ex) {
                synchronized (pumpLock) {
                    pumping = false;
                }
                throw ex;
            }
        }

        private void runSegment(@NonNull BarrierSegment segment, @NonNull Runnable onSegmentDone) {
            List<IndexedCall> calls = segment.calls();
            if (!segment.parallelReadGroup() || calls.size() == 1) {
                IndexedCall ic = calls.get(0);
                if (cancelled.getAsBoolean()) {
                    outputs[ic.index()] = cancelledFactory.apply(ic.request());
                    onSegmentDone.run();
                    return;
                }
                AtomicBoolean settled = new AtomicBoolean(false);
                try {
                    invoker.invoke(ic.request(), stepResult -> {
                        if (!settled.compareAndSet(false, true)) {
                            return;
                        }
                        if (stepResult instanceof StepResult.Done done) {
                            outputs[ic.index()] = done.output();
                            onSegmentDone.run();
                        } else if (stepResult instanceof StepResult.Suspended suspended) {
                            suspendedTickets[ic.index()] = suspended.ticket();
                            suspendBatch();
                        }
                    });
                } catch (RuntimeException ex) {
                    if (settled.compareAndSet(false, true)) {
                        outputs[ic.index()] = cancelledFactory.apply(ic.request());
                        onSegmentDone.run();
                    }
                }
                return;
            }

            // 连续只读并行段：非阻塞有界并发门控，零线程阻塞、杜绝线程池饥饿死锁
            AtomicInteger remaining = new AtomicInteger(calls.size());
            AtomicBoolean anySuspended = new AtomicBoolean(false);
            NonBlockingConcurrencyGate gate = new NonBlockingConcurrencyGate(workerExecutor, maxParallelReads);

            for (IndexedCall ic : calls) {
                gate.submit(releasePermit -> {
                    AtomicBoolean settled = new AtomicBoolean(false);
                    Runnable finishOne = () -> {
                        releasePermit.run();
                        if (remaining.decrementAndGet() == 0) {
                            if (anySuspended.get()) {
                                suspendBatch();
                            } else {
                                onSegmentDone.run();
                            }
                        }
                    };
                    if (cancelled.getAsBoolean()) {
                        if (settled.compareAndSet(false, true)) {
                            outputs[ic.index()] = cancelledFactory.apply(ic.request());
                            finishOne.run();
                        }
                        return;
                    }
                    try {
                        invoker.invoke(ic.request(), stepResult -> {
                            if (!settled.compareAndSet(false, true)) {
                                return;
                            }
                            if (stepResult instanceof StepResult.Done done) {
                                outputs[ic.index()] = done.output();
                            } else if (stepResult instanceof StepResult.Suspended suspended) {
                                suspendedTickets[ic.index()] = suspended.ticket();
                                anySuspended.set(true);
                            }
                            finishOne.run();
                        });
                    } catch (RuntimeException ex) {
                        if (settled.compareAndSet(false, true)) {
                            outputs[ic.index()] = cancelledFactory.apply(ic.request());
                            finishOne.run();
                        }
                    }
                });
            }
        }

        private void fillRemainingCancelled(int fromSegmentIndex) {
            for (int s = fromSegmentIndex; s < segments.size(); s++) {
                for (IndexedCall ic : segments.get(s).calls()) {
                    if (outputs[ic.index()] == null) {
                        outputs[ic.index()] = cancelledFactory.apply(ic.request());
                    }
                }
            }
        }

        private void completeBatch() {
            if (!finalized.compareAndSet(false, true)) {
                return;
            }
            List<ToolCallOutput> ordered = new ArrayList<>(outputs.length);
            for (ToolCallOutput out : outputs) {
                if (out != null) {
                    ordered.add(out);
                }
            }
            callback.accept(new ToolBatchDispatchResult.Completed(ordered));
        }

        private void suspendBatch() {
            if (!finalized.compareAndSet(false, true)) {
                return;
            }
            List<PendingApproval> tickets = new ArrayList<>();
            for (PendingApproval ticket : suspendedTickets) {
                if (ticket != null) {
                    tickets.add(ticket);
                }
            }
            List<ToolCallOutput> alreadyDone = new ArrayList<>();
            for (ToolCallOutput out : outputs) {
                if (out != null) {
                    alreadyDone.add(out);
                }
            }
            List<ToolCallRequest> remainingCalls = new ArrayList<>();
            for (BarrierSegment segment : segments) {
                for (IndexedCall ic : segment.calls()) {
                    if (outputs[ic.index()] == null && suspendedTickets[ic.index()] == null) {
                        remainingCalls.add(ic.request());
                    }
                }
            }
            callback.accept(new ToolBatchDispatchResult.SuspendedForApproval(
                    tickets, alreadyDone, remainingCalls));
        }
    }

    /**
     * 非阻塞有界并发控制器：通过回调释放许可，绝不阻塞工作线程。
     */
    private static final class NonBlockingConcurrencyGate {
        private final Executor executor;
        private final int maxConcurrency;
        private final Deque<Consumer<Runnable>> queue = new ArrayDeque<>();
        private int inFlight;

        NonBlockingConcurrencyGate(@NonNull Executor executor, int maxConcurrency) {
            this.executor = executor;
            this.maxConcurrency = Math.max(1, maxConcurrency);
        }

        void submit(@NonNull Consumer<Runnable> task) {
            boolean dispatchNow = false;
            synchronized (this) {
                if (inFlight < maxConcurrency) {
                    inFlight++;
                    dispatchNow = true;
                } else {
                    queue.addLast(task);
                }
            }
            if (dispatchNow) {
                dispatch(task);
            }
        }

        private void dispatch(@NonNull Consumer<Runnable> task) {
            AtomicBoolean released = new AtomicBoolean(false);
            Runnable release = () -> {
                if (!released.compareAndSet(false, true)) {
                    return;
                }
                Consumer<Runnable> next = null;
                synchronized (NonBlockingConcurrencyGate.this) {
                    if (!queue.isEmpty()) {
                        next = queue.removeFirst();
                    } else {
                        inFlight = Math.max(0, inFlight - 1);
                    }
                }
                if (next != null) {
                    dispatch(next);
                }
            };
            executor.execute(() -> {
                try {
                    task.accept(release);
                } catch (RuntimeException ex) {
                    release.run();
                }
            });
        }
    }
}
