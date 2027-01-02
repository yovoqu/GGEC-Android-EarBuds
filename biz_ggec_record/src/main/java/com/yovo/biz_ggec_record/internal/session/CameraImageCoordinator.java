package com.yovo.biz_ggec_record.internal.session;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.internal.media.PendantMediaRecorder;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 锁保护的摄像头按需采集等待队列与自治短开 AV 状态机：
 * <ul>
 *   <li>合并并发重叠的 {@code acquireCameraImage} 请求，不覆写 {@code transientPhotoAvActive}、不误杀首个调用方；</li>
 *   <li>通过单调递增的 {@code jpegFrameSeq} 与 {@code minFrameSeq} 防止 {@code FRESH_CAPTURE} 被队列中旧帧误满足；</li>
 *   <li>通过单调时钟 {@code elapsedRealtime} 校验活跃流缓存帧新鲜度；</li>
 *   <li>原子化处理自治短开 AV 向宿主持续流（{@code startAppAiStream}）的所有权交接及停流超时竞态。</li>
 * </ul>
 */
public final class CameraImageCoordinator {

    /** Handler 定时误差容忍窗口，避免到期触发时早于目标 deadline 数毫秒而漏判。 */
    private static final long TIMEOUT_SLACK_MS = 25L;

    public record PendingCameraRequest(
            @NonNull YoRecordClient.CameraImageCallback callback,
            long minFrameSeq,
            long armedElapsedMs,
            long timeoutMs) {

        public long deadlineElapsedMs() {
            return armedElapsedMs + timeoutMs;
        }
    }

    public record ArmResult(
            boolean startTransientAv,
            boolean cancelStopTimeout,
            long nextTimeoutDelayMs) {
    }

    public record FrameArrivalResult(
            long frameSeq,
            boolean suppressStreamTap,
            @NonNull List<YoRecordClient.CameraImageCallback> delivered,
            boolean stopTransientAv,
            long nextTimeoutDelayMs) {
    }

    public record FailureResult(
            @NonNull List<YoRecordClient.CameraImageCallback> failed,
            boolean stopTransientAv,
            long nextTimeoutDelayMs) {
    }

    public record HostHandoffResult(
            boolean handedOffFromTransient,
            boolean cancelStopTimeout) {
    }

    private final LongSupplier elapsedClock;
    private final Object photoLock = new Object();
    private final List<PendingCameraRequest> pendingCameraWaiters = new ArrayList<>();
    private final AtomicLong jpegFrameSeq = new AtomicLong(0L);
    private volatile boolean transientPhotoAvActive;
    private volatile boolean transientPhotoStopping;

    public CameraImageCoordinator() {
        this(SystemClock::elapsedRealtime);
    }

    public CameraImageCoordinator(@NonNull LongSupplier elapsedClock) {
        this.elapsedClock = Objects.requireNonNull(elapsedClock, "elapsedClock");
    }

    public long nowElapsedMs() {
        return elapsedClock.getAsLong();
    }

    /**
     * 使用注入的单调时钟校验活跃 AV 流缓存帧是否满足 {@code PREFER_RECENT} 新鲜度约束。
     */
    public boolean isFreshCacheHit(
            boolean avActive,
            @Nullable PendantMediaRecorder.LatestJpegFrame cached,
            long boundedMaxAgeMs) {
        return isFreshCacheHit(avActive, cached, elapsedClock.getAsLong(), boundedMaxAgeMs);
    }

    public long computeFrameAgeMs(@NonNull PendantMediaRecorder.LatestJpegFrame cached) {
        return computeFrameAgeMs(cached, elapsedClock.getAsLong());
    }

    /**
     * 校验活跃 AV 流缓存帧是否满足 {@code PREFER_RECENT} 单调时钟新鲜度约束。
     */
    public static boolean isFreshCacheHit(
            boolean avActive,
            @Nullable PendantMediaRecorder.LatestJpegFrame cached,
            long nowElapsedMs,
            long boundedMaxAgeMs) {
        if (!avActive || cached == null || !cached.crcOk() || cached.jpegBytes().length == 0) {
            return false;
        }
        long receivedElapsedMs = cached.receivedElapsedMs();
        if (receivedElapsedMs <= 0L) {
            return false;
        }
        long ageMs = computeFrameAgeMs(cached, nowElapsedMs);
        return ageMs <= boundedMaxAgeMs;
    }

    public static long computeFrameAgeMs(
            @NonNull PendantMediaRecorder.LatestJpegFrame cached,
            long nowElapsedMs) {
        return Math.max(0L, nowElapsedMs - cached.receivedElapsedMs());
    }

    public long currentJpegFrameSeq() {
        return jpegFrameSeq.get();
    }

    public boolean isTransientPhotoAvActive() {
        return transientPhotoAvActive;
    }

    public boolean isTransientPhotoStopping() {
        return transientPhotoStopping;
    }

    public boolean isTransientSuppressingStream() {
        return transientPhotoAvActive || transientPhotoStopping;
    }

    public int pendingWaiterCount() {
        synchronized (photoLock) {
            return pendingCameraWaiters.size();
        }
    }

    /**
     * 注册摄像头等待请求；若已有采集在进行（热等待或自治短开 AV），直接合并进等待队列，
     * 绝不覆写 {@code transientPhotoAvActive}，也不失败已有调用方。
     */
    @NonNull
    public ArmResult armWaiter(
            @NonNull YoRecordClient.CameraImageCallback callback,
            boolean freshCapture,
            boolean requestTransientAv,
            long latestAssembledSeq,
            long timeoutMs) {
        return armWaiter(
                callback,
                freshCapture,
                requestTransientAv,
                latestAssembledSeq,
                elapsedClock.getAsLong(),
                timeoutMs);
    }

    @NonNull
    public ArmResult armWaiter(
            @NonNull YoRecordClient.CameraImageCallback callback,
            boolean freshCapture,
            boolean requestTransientAv,
            long latestAssembledSeq,
            long nowElapsedMs,
            long timeoutMs) {
        Objects.requireNonNull(callback, "callback");
        long safeTimeoutMs = Math.max(0L, timeoutMs);
        synchronized (photoLock) {
            long minFrameSeq = freshCapture
                    ? Math.max(jpegFrameSeq.get(), latestAssembledSeq)
                    : jpegFrameSeq.get();
            boolean startTransient = false;
            boolean cancelStopTimeout = false;
            if (requestTransientAv && !transientPhotoAvActive) {
                startTransient = true;
                transientPhotoAvActive = true;
                if (transientPhotoStopping) {
                    transientPhotoStopping = false;
                    cancelStopTimeout = true;
                }
            }
            pendingCameraWaiters.add(new PendingCameraRequest(
                    callback, minFrameSeq, nowElapsedMs, safeTimeoutMs));
            long nextDelay = computeNextTimeoutDelayLocked(nowElapsedMs);
            return new ArmResult(startTransient, cancelStopTimeout, nextDelay);
        }
    }

    /**
     * 收到一帧有效 JPEG 时推进单调帧序号并原子结算全部满足 {@code seq > minFrameSeq} 的等待者。
     */
    @NonNull
    public FrameArrivalResult onValidJpegArrived(
            long incomingAssembledSeq,
            boolean hostStreamActive) {
        return onValidJpegArrived(incomingAssembledSeq, hostStreamActive, elapsedClock.getAsLong());
    }

    @NonNull
    public FrameArrivalResult onValidJpegArrived(
            long incomingAssembledSeq,
            boolean hostStreamActive,
            long nowElapsedMs) {
        long seq = jpegFrameSeq.accumulateAndGet(
                incomingAssembledSeq,
                (current, incoming) -> Math.max(current + 1L, incoming));
        synchronized (photoLock) {
            boolean suppressTap = transientPhotoAvActive || transientPhotoStopping;
            List<YoRecordClient.CameraImageCallback> delivered = List.of();
            if (!pendingCameraWaiters.isEmpty()) {
                List<YoRecordClient.CameraImageCallback> matched = null;
                Iterator<PendingCameraRequest> it = pendingCameraWaiters.iterator();
                while (it.hasNext()) {
                    PendingCameraRequest req = it.next();
                    if (seq > req.minFrameSeq()) {
                        if (matched == null) {
                            matched = new ArrayList<>();
                        }
                        matched.add(req.callback());
                        it.remove();
                    }
                }
                if (matched != null) {
                    delivered = matched;
                }
            }
            boolean stopTransient = false;
            if (transientPhotoAvActive && pendingCameraWaiters.isEmpty()) {
                transientPhotoAvActive = false;
                stopTransient = !hostStreamActive;
                if (stopTransient) {
                    transientPhotoStopping = true;
                }
            }
            long nextDelay = computeNextTimeoutDelayLocked(nowElapsedMs);
            return new FrameArrivalResult(seq, suppressTap, delivered, stopTransient, nextDelay);
        }
    }

    /**
     * 使用注入的单调时钟结算全部已超时的等待者；未超时的合并等待者继续等待后续帧。
     */
    @NonNull
    public FailureResult expireTimedOut(boolean hostStreamActive) {
        return expireTimedOut(elapsedClock.getAsLong(), hostStreamActive);
    }

    /**
     * 结算全部已超时的等待者；未超时的合并等待者继续等待后续帧。
     */
    @NonNull
    public FailureResult expireTimedOut(long nowElapsedMs, boolean hostStreamActive) {
        synchronized (photoLock) {
            if (pendingCameraWaiters.isEmpty()) {
                return new FailureResult(List.of(), false, -1L);
            }
            List<YoRecordClient.CameraImageCallback> expired = new ArrayList<>();
            Iterator<PendingCameraRequest> it = pendingCameraWaiters.iterator();
            while (it.hasNext()) {
                PendingCameraRequest req = it.next();
                boolean reachedDeadline = (nowElapsedMs - req.armedElapsedMs())
                        >= Math.max(0L, req.timeoutMs() - TIMEOUT_SLACK_MS);
                if (reachedDeadline) {
                    expired.add(req.callback());
                    it.remove();
                }
            }
            boolean stopTransient = false;
            if (transientPhotoAvActive && pendingCameraWaiters.isEmpty()) {
                transientPhotoAvActive = false;
                stopTransient = !hostStreamActive;
                if (stopTransient) {
                    transientPhotoStopping = true;
                }
            }
            long nextDelay = computeNextTimeoutDelayLocked(nowElapsedMs);
            return new FailureResult(expired, stopTransient, nextDelay);
        }
    }

    /**
     * 立即失败所有等待者（如合盖、断连、设备拒启 AV）。
     */
    @NonNull
    public FailureResult failAll(boolean stopTransientIfActive, boolean hostStreamActive) {
        synchronized (photoLock) {
            List<YoRecordClient.CameraImageCallback> failed = pendingCameraWaiters.isEmpty()
                    ? List.of()
                    : new ArrayList<>(pendingCameraWaiters.size());
            if (!pendingCameraWaiters.isEmpty()) {
                for (PendingCameraRequest req : pendingCameraWaiters) {
                    failed.add(req.callback());
                }
                pendingCameraWaiters.clear();
            }
            boolean stopTransient = stopTransientIfActive && transientPhotoAvActive && !hostStreamActive;
            transientPhotoAvActive = false;
            if (stopTransient) {
                transientPhotoStopping = true;
            }
            return new FailureResult(failed, stopTransient, -1L);
        }
    }

    /**
     * 进入自治短开 AV 收尾阶段前二次校验：若已有宿主会话接管或新拍照启动，直接放弃停流。
     */
    public boolean beginTransientStopIfStillIdle(boolean hostStreamActive) {
        synchronized (photoLock) {
            if (hostStreamActive || transientPhotoAvActive || !pendingCameraWaiters.isEmpty()) {
                return false;
            }
            transientPhotoStopping = true;
            return true;
        }
    }

    public boolean clearTransientPhotoStopping() {
        synchronized (photoLock) {
            if (!transientPhotoStopping) {
                return false;
            }
            transientPhotoStopping = false;
            return true;
        }
    }

    /**
     * 自治停流超时回调校验：若期间已有新拍照启动或仍有活跃等待者，立即放弃超时清理。
     */
    public boolean consumeTransientStopTimeout() {
        synchronized (photoLock) {
            if (!transientPhotoStopping || transientPhotoAvActive || !pendingCameraWaiters.isEmpty()) {
                return false;
            }
            transientPhotoStopping = false;
            return true;
        }
    }

    /**
     * 宿主主动拉起实时流（如 {@code startAppAiStream}）时原子接管正在进行的自治短开 AV 所有权，
     * 确保 {@code finishTransientPhotoAvCapture} 绝不误杀刚启动的语音/多模态会话。
     */
    @NonNull
    public HostHandoffResult handoffTransientToHostStream(@NonNull Runnable markHostRequested) {
        Objects.requireNonNull(markHostRequested, "markHostRequested");
        synchronized (photoLock) {
            boolean cancelStop = transientPhotoStopping;
            transientPhotoStopping = false;
            boolean handedOff = transientPhotoAvActive;
            if (handedOff) {
                transientPhotoAvActive = false;
                markHostRequested.run();
            }
            return new HostHandoffResult(handedOff, cancelStop);
        }
    }

    private long computeNextTimeoutDelayLocked(long nowElapsedMs) {
        if (pendingCameraWaiters.isEmpty()) {
            return -1L;
        }
        long earliestDeadline = Long.MAX_VALUE;
        for (PendingCameraRequest req : pendingCameraWaiters) {
            long deadline = req.deadlineElapsedMs();
            if (deadline < earliestDeadline) {
                earliestDeadline = deadline;
            }
        }
        return Math.max(0L, earliestDeadline - nowElapsedMs);
    }
}
