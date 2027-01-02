package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import java.util.Objects;

/**
 * 底部紧凑悬浮控制舱的纯数据投影模型（零 Android View 依赖，可完整 JVM 单测）。
 *
 * <p>将 {@link AiCallUiState} 统一映射为 5 个高频单手拇指热区槽位：
 * 输入源/静音、音频输出路由、实时字幕开关、对话轮次策略（实时打断/一问一答）、主呼叫/挂断操作键。</p>
 */
public record AiCallDockState(
        @NonNull SlotSpec mic,
        @NonNull SlotSpec output,
        @NonNull SlotSpec captions,
        @NonNull SlotSpec turnPolicy,
        @NonNull PrimaryActionSpec primaryAction) {

    public enum Tone {
        /** 常规低噪玻璃态 */
        NEUTRAL,
        /** 语义激活态（品牌蓝光感强调） */
        ACTIVE,
        /** 静音/受限警示态（琥珀暖黄提示） */
        WARNING
    }

    public record SlotSpec(
            @DrawableRes int iconRes,
            @NonNull Tone tone,
            @StringRes int contentDescRes,
            @StringRes int contentDescArgRes) {

        public SlotSpec {
            Objects.requireNonNull(tone, "tone");
        }

        @NonNull
        public static SlotSpec of(@DrawableRes int iconRes,
                                  @NonNull Tone tone,
                                  @StringRes int contentDescRes) {
            return new SlotSpec(iconRes, tone, contentDescRes, 0);
        }
    }

    public record PrimaryActionSpec(
            boolean live,
            @DrawableRes int iconRes,
            @StringRes int contentDescRes) {
    }

    public AiCallDockState {
        Objects.requireNonNull(mic, "mic");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(captions, "captions");
        Objects.requireNonNull(turnPolicy, "turnPolicy");
        Objects.requireNonNull(primaryAction, "primaryAction");
    }

    @NonNull
    public static AiCallDockState from(@NonNull AiCallUiState state) {
        Objects.requireNonNull(state, "state");
        AiAudioInputSource effectiveInput = state.micMuted()
                ? AiAudioInputSource.MUTED
                : state.inputSource();
        return new AiCallDockState(
                mapMic(effectiveInput),
                mapOutput(state.route()),
                mapCaptions(state.captionsVisible()),
                mapTurnPolicy(state.turnPolicy()),
                mapPrimaryAction(state.live()));
    }

    @NonNull
    private static SlotSpec mapMic(@NonNull AiAudioInputSource source) {
        return switch (source) {
            case MUTED -> SlotSpec.of(
                    R.drawable.ic_ai_call_mic_off,
                    Tone.WARNING,
                    R.string.ai_call_unmute);
            case BLUETOOTH_DEVICE -> SlotSpec.of(
                    R.drawable.ic_ai_call_bluetooth,
                    Tone.ACTIVE,
                    R.string.ai_call_input_bluetooth);
            case PHONE_MIC -> SlotSpec.of(
                    R.drawable.ic_ai_call_mic,
                    Tone.NEUTRAL,
                    R.string.ai_call_input_phone_mic);
        };
    }

    @NonNull
    private static SlotSpec mapOutput(@NonNull AiAudioRoute route) {
        return switch (route) {
            case MUTED -> SlotSpec.of(
                    R.drawable.ic_ai_call_speaker_off,
                    Tone.WARNING,
                    R.string.ai_call_output_muted_label);
            case BLUETOOTH -> SlotSpec.of(
                    R.drawable.ic_ai_call_bluetooth,
                    Tone.ACTIVE,
                    R.string.ai_call_output_bluetooth);
            case SPEAKER -> SlotSpec.of(
                    R.drawable.ic_ai_call_speaker,
                    Tone.ACTIVE,
                    R.string.ai_call_speaker_label);
            case EARPIECE -> SlotSpec.of(
                    R.drawable.ic_ai_call_earpiece,
                    Tone.NEUTRAL,
                    R.string.ai_call_earpiece_label);
        };
    }

    @NonNull
    private static SlotSpec mapCaptions(boolean visible) {
        return visible
                ? SlotSpec.of(R.drawable.ic_ai_call_subtitles, Tone.ACTIVE, R.string.ai_call_subtitles_on)
                : SlotSpec.of(R.drawable.ic_ai_call_subtitles, Tone.NEUTRAL, R.string.ai_call_subtitles_off);
    }

    @NonNull
    private static SlotSpec mapTurnPolicy(@NonNull VoiceTurnPolicy policy) {
        return policy == VoiceTurnPolicy.BARGE_IN
                ? new SlotSpec(
                        R.drawable.ic_ai_call_barge_in,
                        Tone.ACTIVE,
                        R.string.ai_call_turn_policy_toggle_desc,
                        R.string.ai_call_turn_barge_in)
                : new SlotSpec(
                        R.drawable.ic_ai_call_turn_by_turn,
                        Tone.NEUTRAL,
                        R.string.ai_call_turn_policy_toggle_desc,
                        R.string.ai_call_turn_by_turn);
    }

    @NonNull
    private static PrimaryActionSpec mapPrimaryAction(boolean live) {
        return live
                ? new PrimaryActionSpec(true, R.drawable.ic_ai_call_hangup, R.string.ai_call_hang_up)
                : new PrimaryActionSpec(false, R.drawable.ic_ai_call_start, R.string.ai_call_start);
    }
}
