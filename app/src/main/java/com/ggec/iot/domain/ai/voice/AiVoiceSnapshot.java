package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;

import java.util.List;
import java.util.Objects;

/**
 * 通话领域状态不可变快照 (AiVoiceSnapshot)。
 *
 * <p>严格遵循高内聚低耦合与单向数据流设计：
 * <ul>
 *   <li>{@link #state()}：AI 对话阶段（连接/聆听/思考/说话/失败/结束）；</li>
 *   <li>{@link #turns()}：多轮结构化对话记录，统一数据源；</li>
 *   <li>{@link #inputLevel()}：实时输入电平（0..1）；</li>
 *   <li>{@link #failure()}：异常失败原因；</li>
 *   <li>{@link #duplex()}：当前生效的双工模式；</li>
 *   <li>{@link #micMuted()}：本地上行静音开关状态（独立控制，不影响 AI 交流）；</li>
 *   <li>{@link #audioRoute()}：当前通信路由与蓝牙通话耳机可用性快照。</li>
 * </ul>
 * </p>
 */
public record AiVoiceSnapshot(
        @NonNull State state,
        @NonNull List<Turn> turns,
        float inputLevel,
        @Nullable AiFailure failure,
        @NonNull VoiceDuplex duplex,
        boolean micMuted,
        @NonNull AiAudioRouteSnapshot audioRoute,
        boolean interruptible,
        boolean privateStreamCapable,
        @NonNull AiAudioInputSource inputSource) {

    public AiVoiceSnapshot(
            @NonNull State state,
            @NonNull List<Turn> turns,
            float inputLevel,
            @Nullable AiFailure failure,
            @NonNull VoiceDuplex duplex,
            boolean micMuted) {
        this(state, turns, inputLevel, failure, duplex, micMuted, AiAudioRouteSnapshot.speaker());
    }

    public AiVoiceSnapshot(
            @NonNull State state,
            @NonNull List<Turn> turns,
            float inputLevel,
            @Nullable AiFailure failure,
            @NonNull VoiceDuplex duplex,
            boolean micMuted,
            @NonNull AiAudioRouteSnapshot audioRoute) {
        this(state, turns, inputLevel, failure, duplex, micMuted, audioRoute,
                state == State.THINKING || state == State.SPEAKING,
                false,
                micMuted ? AiAudioInputSource.MUTED : AiAudioInputSource.PHONE_MIC);
    }

    public AiVoiceSnapshot(
            @NonNull State state,
            @NonNull List<Turn> turns,
            float inputLevel,
            @Nullable AiFailure failure,
            @NonNull VoiceDuplex duplex,
            boolean micMuted,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean interruptible) {
        this(state, turns, inputLevel, failure, duplex, micMuted, audioRoute, interruptible,
                false,
                micMuted ? AiAudioInputSource.MUTED : AiAudioInputSource.PHONE_MIC);
    }

    public AiVoiceSnapshot(
            @NonNull State state,
            @NonNull List<Turn> turns,
            float inputLevel,
            @Nullable AiFailure failure,
            @NonNull VoiceDuplex duplex,
            boolean micMuted,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean interruptible,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource) {
        this.state = Objects.requireNonNull(state, "state");
        this.turns = List.copyOf(turns);
        this.inputLevel = Math.max(0f, Math.min(1f, inputLevel));
        this.failure = failure;
        this.duplex = Objects.requireNonNull(duplex, "duplex");
        this.micMuted = micMuted;
        this.audioRoute = Objects.requireNonNull(audioRoute, "audioRoute");
        this.interruptible = interruptible;
        this.privateStreamCapable = privateStreamCapable;
        this.inputSource = Objects.requireNonNull(inputSource, "inputSource");
    }

    @NonNull
    public static AiVoiceSnapshot idle() {
        return new AiVoiceSnapshot(State.IDLE, List.of(), 0f, null,
                VoiceDuplex.defaultMode(), false, AiAudioRouteSnapshot.speaker(), false,
                false, AiAudioInputSource.PHONE_MIC);
    }

    /** AI 通话核心阶段枚举。 */
    public enum State {
        IDLE,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        FAILED,
        ENDED
    }

    /**
     * 单次回合发言领域实体（支持纯文本、纯图片或图文混合）。
     *
     * @param finalTranscript 识别/生成结果是否已定稿；false 表示流式逐字推进中
     */
    public record Turn(@NonNull String id, boolean user, @NonNull String text,
                       boolean finalTranscript, long atMillis,
                       @Nullable byte[] imageBytes, @Nullable String imageMimeType) {
        public Turn(@NonNull String id, boolean user, @NonNull String text,
                    boolean finalTranscript, long atMillis) {
            this(id, user, text, finalTranscript, atMillis, null, null);
        }

        public Turn {
            Objects.requireNonNull(id, "id");
            text = text == null ? "" : text;
            imageBytes = imageBytes != null && imageBytes.length > 0 ? imageBytes.clone() : null;
        }

        public boolean hasImage() {
            return imageBytes != null && imageBytes.length > 0;
        }
    }
}
