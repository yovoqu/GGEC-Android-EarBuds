package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AudioOutputSink;

import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 实时语音播报排空控制器：
 * <ul>
 *   <li>持续对话：在 {@code response.done} 后持续等待 {@link AudioOutputSink#isPlaying()} 为 false 才退出 SPEAKING，确保气泡跟随语音流播放完毕；</li>
 *   <li>短时单轮会话：播报队列完全排空后自动关闭 + 20s 兜底回收。</li>
 * </ul>
 */
final class RealtimeDrainController {

    private static final long DRAIN_POLL_INTERVAL_MS = 180L;
    private static final long DRAIN_FALLBACK_TIMEOUT_MS = 20_000L;
    private static final int MAX_PLAYBACK_POLLS = 140;

    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;

    private boolean awaitingDrainClose;
    private boolean sawResponseSinceDrainArmed;
    private boolean fallbackSuspended;
    private long fallbackGeneration;
    private long fallbackTimeoutMs = DRAIN_FALLBACK_TIMEOUT_MS;
    private int playbackPollGeneration;
    @Nullable
    private Supplier<Boolean> pendingFallbackIsCurrentGen;
    @Nullable
    private Runnable pendingFallbackOnClose;
    @Nullable
    private ScheduledFuture<?> fallbackTimeoutTask;
    @Nullable
    private ScheduledFuture<?> playbackPollTask;

    RealtimeDrainController(
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.actorExecutor = actorExecutor;
        this.timerExecutor = timerExecutor;
    }

    /** 仅限包内单测注入短兜底超时窗口以做确定性验证。 */
    void setFallbackTimeoutMsForTest(long timeoutMs) {
        this.fallbackTimeoutMs = Math.max(20L, timeoutMs);
    }

    boolean isAwaitingDrainClose() {
        return awaitingDrainClose;
    }

    boolean isFallbackSuspended() {
        return fallbackSuspended;
    }

    void arm(long generation, @NonNull Supplier<Boolean> isCurrentGen, @NonNull Runnable onClose) {
        awaitingDrainClose = true;
        sawResponseSinceDrainArmed = false;
        fallbackSuspended = false;
        pendingFallbackIsCurrentGen = isCurrentGen;
        pendingFallbackOnClose = onClose;
        scheduleFallbackTimer();
    }

    /** 工具或客户端委派执行期间挂起兜底回收定时器，防止长工具/审批期间提前关闭单轮会话。 */
    void suspendFallback() {
        fallbackSuspended = true;
        cancelFallbackTimeout();
    }

    /** 工具与客户端委派全部收敛后恢复兜底回收定时器（使用全新单调代数防旧定时器误杀）。 */
    void resumeFallback() {
        if (!fallbackSuspended) {
            return;
        }
        fallbackSuspended = false;
        if (awaitingDrainClose && pendingFallbackIsCurrentGen != null && pendingFallbackOnClose != null) {
            scheduleFallbackTimer();
        }
    }

    private void scheduleFallbackTimer() {
        cancelFallbackTimeout();
        final long fbGen = ++fallbackGeneration;
        final Supplier<Boolean> isCurrentGen = pendingFallbackIsCurrentGen;
        final Runnable onClose = pendingFallbackOnClose;
        if (isCurrentGen == null || onClose == null) {
            return;
        }
        fallbackTimeoutTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (fbGen == fallbackGeneration
                    && !fallbackSuspended
                    && isCurrentGen.get()
                    && awaitingDrainClose) {
                onClose.run();
            }
        }), fallbackTimeoutMs, TimeUnit.MILLISECONDS);
    }

    void onResponseStarted() {
        cancelPlaybackPoll();
        if (awaitingDrainClose) {
            sawResponseSinceDrainArmed = true;
        }
    }

    /** 工具批次完成后即将触发续播 Response #2 时复位响应观测标记，防止 Response #1 结束误关单轮会话。 */
    void resetResponseSeenForFollowup() {
        if (awaitingDrainClose) {
            sawResponseSinceDrainArmed = false;
        }
    }

    boolean shouldScheduleDrainOnResponseDone() {
        return awaitingDrainClose && sawResponseSinceDrainArmed;
    }

    void pollUntilDrained(
            @NonNull Supplier<Boolean> isCurrentGen,
            @NonNull Supplier<AudioOutputSink> sinkSupplier,
            @NonNull Runnable onDrained) {
        cancelPlaybackPoll();
        final int pollGen = ++playbackPollGeneration;
        schedulePlaybackPoll(pollGen, 0, isCurrentGen, sinkSupplier, onDrained);
    }

    void pollPlaybackFinished(
            @NonNull Supplier<Boolean> isCurrentGen,
            @NonNull Supplier<AudioOutputSink> sinkSupplier,
            @NonNull Runnable onPlaybackFinished) {
        cancelPlaybackPoll();
        final int pollGen = ++playbackPollGeneration;
        schedulePlaybackPoll(pollGen, 0, isCurrentGen, sinkSupplier, onPlaybackFinished);
    }

    private void schedulePlaybackPoll(
            int pollGen,
            int attempt,
            @NonNull Supplier<Boolean> isCurrentGen,
            @NonNull Supplier<AudioOutputSink> sinkSupplier,
            @NonNull Runnable onDone) {
        playbackPollTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (pollGen != playbackPollGeneration || !isCurrentGen.get()) {
                return;
            }
            AudioOutputSink sink = sinkSupplier.get();
            if (sink != null && sink.isPlaying() && attempt < MAX_PLAYBACK_POLLS) {
                schedulePlaybackPoll(pollGen, attempt + 1, isCurrentGen, sinkSupplier, onDone);
                return;
            }
            playbackPollTask = null;
            onDone.run();
        }), DRAIN_POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    void cancelPlaybackPoll() {
        playbackPollGeneration++;
        if (playbackPollTask != null) {
            playbackPollTask.cancel(false);
            playbackPollTask = null;
        }
    }

    void reset() {
        awaitingDrainClose = false;
        sawResponseSinceDrainArmed = false;
        fallbackSuspended = false;
        pendingFallbackIsCurrentGen = null;
        pendingFallbackOnClose = null;
        cancelPlaybackPoll();
        cancelFallbackTimeout();
    }

    private void cancelFallbackTimeout() {
        fallbackGeneration++;
        if (fallbackTimeoutTask != null) {
            fallbackTimeoutTask.cancel(false);
            fallbackTimeoutTask = null;
        }
    }
}
