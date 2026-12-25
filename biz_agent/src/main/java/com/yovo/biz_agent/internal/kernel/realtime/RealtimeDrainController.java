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
    private int playbackPollGeneration;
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

    boolean isAwaitingDrainClose() {
        return awaitingDrainClose;
    }

    void arm(long generation, @NonNull Supplier<Boolean> isCurrentGen, @NonNull Runnable onClose) {
        awaitingDrainClose = true;
        sawResponseSinceDrainArmed = false;
        cancelFallbackTimeout();
        fallbackTimeoutTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (isCurrentGen.get() && awaitingDrainClose) {
                onClose.run();
            }
        }), DRAIN_FALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    void onResponseStarted() {
        cancelPlaybackPoll();
        if (awaitingDrainClose) {
            sawResponseSinceDrainArmed = true;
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
        cancelPlaybackPoll();
        cancelFallbackTimeout();
    }

    private void cancelFallbackTimeout() {
        if (fallbackTimeoutTask != null) {
            fallbackTimeoutTask.cancel(false);
            fallbackTimeoutTask = null;
        }
    }
}
