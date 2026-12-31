package com.yovo.lib_device_skill;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 统一设备技能执行守卫：
 * <ul>
 *   <li>通过共享守护 {@link ScheduledExecutorService}（或调用方传入的调度器）提供统一超时兜底，
 *       避免每次调用创建线程；</li>
 *   <li>启用 {@code removeOnCancelPolicy}，操作正常完成后立即释放已取消的定时任务引用；</li>
 *   <li>通过 {@link AtomicBoolean} 单次门闩确保下游回调严格最多触发一次，且始终在 {@code timeoutMs} 内收敛。</li>
 * </ul>
 */
public final class DeviceSkillExecutionGuard {

    public static final long DEFAULT_TIMEOUT_MS = 10_000L;
    public static final String ERROR_TIMEOUT = "TIMEOUT";
    public static final String ERROR_EXECUTION = "EXECUTION_ERROR";
    public static final String ERROR_EMPTY_RESULT = "EMPTY_RESULT";

    private static final DeviceSkillExecutionGuard SHARED =
            new DeviceSkillExecutionGuard(createSharedScheduler());

    private final ScheduledExecutorService scheduler;

    public DeviceSkillExecutionGuard(ScheduledExecutorService scheduler) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /** 返回共享守护调度器实例。 */
    public static DeviceSkillExecutionGuard shared() {
        return SHARED;
    }

    /** 使用共享守护调度器执行带超时与单次回调保障的操作。 */
    public static void execute(
            String operationName,
            long timeoutMs,
            Consumer<DeviceSkillResult> callback,
            Consumer<Consumer<DeviceSkillResult>> body) {
        SHARED.run(operationName, timeoutMs, callback, body);
    }

    /** 从操作清单中查找指定操作声明的超时预算，未命中时回落至 {@code fallbackMs}。 */
    public static long resolveTimeoutMs(
            List<DeviceSkillOperation> operations,
            String operationName,
            long fallbackMs) {
        long normalizedFallback = fallbackMs > 0L ? fallbackMs : DEFAULT_TIMEOUT_MS;
        if (operations == null || operationName == null) {
            return normalizedFallback;
        }
        for (DeviceSkillOperation op : operations) {
            if (op.name().equals(operationName)) {
                return op.timeoutMs() > 0L ? op.timeoutMs() : normalizedFallback;
            }
        }
        return normalizedFallback;
    }

    /** 执行设备技能操作，保证 {@code callback} 最多调用一次且在超时预算内完成或返回 {@value #ERROR_TIMEOUT}。 */
    public void run(
            String operationName,
            long timeoutMs,
            Consumer<DeviceSkillResult> callback,
            Consumer<Consumer<DeviceSkillResult>> body) {
        Objects.requireNonNull(callback, "callback");
        Objects.requireNonNull(body, "body");
        String resolvedOp = (operationName == null || operationName.isBlank()) ? "unknown" : operationName;
        long effectiveTimeoutMs = timeoutMs > 0L ? timeoutMs : DEFAULT_TIMEOUT_MS;

        AtomicBoolean completed = new AtomicBoolean(false);
        AtomicReference<ScheduledFuture<?>> futureRef = new AtomicReference<>();

        Consumer<DeviceSkillResult> once = result -> {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            ScheduledFuture<?> future = futureRef.getAndSet(null);
            if (future != null) {
                future.cancel(false);
            }
            DeviceSkillResult normalized = result != null
                    ? result
                    : DeviceSkillResult.error(DeviceSkillError.internal(
                            ERROR_EMPTY_RESULT, "Device skill returned null result."));
            callback.accept(normalized);
        };

        ScheduledFuture<?> scheduled = scheduler.schedule(
                () -> once.accept(DeviceSkillResult.error(DeviceSkillError.transientError(
                        ERROR_TIMEOUT,
                        false,
                        "Operation '" + resolvedOp + "' timed out after " + effectiveTimeoutMs + " ms.",
                        "Inform the user that the device operation timed out and ask them to check the device before trying again."))),
                effectiveTimeoutMs,
                TimeUnit.MILLISECONDS);
        futureRef.set(scheduled);

        try {
            body.accept(once);
        } catch (RuntimeException ex) {
            if (!completed.get()) {
                String message = ex.getMessage();
                once.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                        ERROR_EXECUTION,
                        (message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message)));
            } else {
                throw ex;
            }
        }
    }

    /** 复用当前守护调度器调度一次性延迟任务，避免各设备技能模块自建独立定时器线程。 */
    public ScheduledFuture<?> schedule(Runnable command, long delayMs) {
        Objects.requireNonNull(command, "command");
        return scheduler.schedule(command, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    private static ScheduledExecutorService createSharedScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "device-skill-timeout");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
