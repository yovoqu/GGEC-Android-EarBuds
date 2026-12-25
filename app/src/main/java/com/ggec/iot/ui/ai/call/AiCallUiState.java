package com.ggec.iot.ui.ai.call;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;
import com.ggec.iot.ui.ai.common.AiMessages;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 通话页的完整界面状态：一帧渲染所需的全部数据（阶段、按钮、双工、双向音频路由、电平、字幕）。
 */
public record AiCallUiState(
        @NonNull Phase phase,
        @StringRes int title,
        @Nullable @StringRes Integer reason,
        @NonNull Action action,
        boolean interruptible,
        boolean micMuted,
        @NonNull AiAudioRouteSnapshot audioRoute,
        int durationSeconds,
        boolean captionsVisible,
        @NonNull VoiceDuplex duplex,
        float meter,
        @NonNull List<AiSubtitleItem> subtitleItems,
        boolean privateStreamCapable,
        @NonNull AiAudioInputSource inputSource) {

    public AiCallUiState(
            @NonNull Phase phase,
            @StringRes int title,
            @Nullable @StringRes Integer reason,
            @NonNull Action action,
            boolean interruptible,
            boolean micMuted,
            @NonNull AiAudioRouteSnapshot audioRoute,
            int durationSeconds,
            boolean captionsVisible,
            @NonNull VoiceDuplex duplex,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems) {
        this(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, captionsVisible, duplex, meter, subtitleItems,
                false, micMuted ? AiAudioInputSource.MUTED : AiAudioInputSource.PHONE_MIC);
    }

    public AiCallUiState {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(audioRoute, "audioRoute");
        Objects.requireNonNull(duplex, "duplex");
        subtitleItems = List.copyOf(subtitleItems);
        inputSource = Objects.requireNonNull(inputSource, "inputSource");
    }

    public enum Phase {
        IDLE,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        OFFLINE,
        /** 麦克风权限被拒：会话从未建立，界面按不可用阶段渲染。 */
        PERMISSION_DENIED
    }

    public enum Action {
        NONE,
        SETTINGS,
        RETRY
    }

    @NonNull
    public static AiCallUiState idle() {
        return idle(VoiceDuplex.defaultMode());
    }

    @NonNull
    public static AiCallUiState idle(@NonNull VoiceDuplex duplex) {
        return new AiCallUiState(
                Phase.IDLE,
                R.string.ai_call_phase_idle,
                null,
                Action.NONE,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(duplex, "duplex"),
                0f,
                List.of()
        );
    }

    @NonNull
    public static AiCallUiState connecting() {
        return connecting(VoiceDuplex.defaultMode());
    }

    @NonNull
    public static AiCallUiState connecting(@NonNull VoiceDuplex duplex) {
        return new AiCallUiState(
                Phase.CONNECTING,
                R.string.ai_call_phase_connecting,
                null,
                Action.NONE,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(duplex, "duplex"),
                0f,
                List.of()
        );
    }

    @NonNull
    public static AiCallUiState permissionDenied() {
        return permissionDenied(VoiceDuplex.defaultMode());
    }

    @NonNull
    public static AiCallUiState permissionDenied(@NonNull VoiceDuplex duplex) {
        return new AiCallUiState(
                Phase.PERMISSION_DENIED,
                R.string.ai_call_no_permission,
                null,
                Action.NONE,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(duplex, "duplex"),
                0f,
                List.of()
        );
    }

    @NonNull
    public static AiCallUiState fromRealtime(
            @NonNull AgentRealtimeView realtime,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource) {
        Objects.requireNonNull(realtime, "realtime");
        AgentUiActivity act = realtime.activity();
        boolean failed = act == AgentUiActivity.ERROR;
        AiFailureKind kind = realtime.errorKind();
        boolean interruptible = act == AgentUiActivity.SPEAKING || act == AgentUiActivity.THINKING;
        AiAudioInputSource effectiveInput = realtime.muted() ? AiAudioInputSource.MUTED : inputSource;
        return new AiCallUiState(
                phase(act, realtime.running()),
                title(act, realtime.running()),
                failed && kind != null ? AiMessages.failure(kind) : null,
                failed && kind != null
                        ? (kind.retryable() ? Action.RETRY : Action.SETTINGS)
                        : Action.NONE,
                interruptible,
                realtime.muted(),
                audioRoute,
                0,
                true,
                realtime.duplex(),
                0f,
                List.of(),
                privateStreamCapable,
                effectiveInput
        );
    }

    public boolean live() {
        return switch (phase) {
            case CONNECTING, LISTENING, THINKING, SPEAKING -> true;
            case IDLE, OFFLINE, PERMISSION_DENIED -> false;
        };
    }

    public boolean ended() {
        return switch (phase) {
            case OFFLINE -> true;
            case IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, PERMISSION_DENIED -> false;
        };
    }

    @NonNull
    public AiAudioRoute route() {
        return audioRoute.route();
    }

    public boolean bluetoothAvailable() {
        return audioRoute.bluetoothAvailable();
    }

    @Nullable
    public String bluetoothDeviceName() {
        return audioRoute.bluetoothDeviceName();
    }

    @NonNull
    public String formattedDuration() {
        int m = durationSeconds / 60;
        int s = durationSeconds % 60;
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    @NonNull
    public AiCallUiState withPhase(@NonNull Phase nextPhase, @StringRes int nextTitle) {
        return new AiCallUiState(nextPhase, nextTitle, reason, action, interruptible, micMuted,
                audioRoute, durationSeconds, captionsVisible, duplex, meter, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withAudioRoute(@NonNull AiAudioRouteSnapshot value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                Objects.requireNonNull(value, "audioRoute"),
                durationSeconds, captionsVisible, duplex, meter, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withDurationSeconds(int value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                value, captionsVisible, duplex, meter, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withCaptionsVisible(boolean value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, value, duplex, meter, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withMicMuted(boolean value) {
        AiAudioInputSource nextInput = value
                ? AiAudioInputSource.MUTED
                : (inputSource == AiAudioInputSource.MUTED
                        ? (privateStreamCapable ? AiAudioInputSource.BLUETOOTH_DEVICE : AiAudioInputSource.PHONE_MIC)
                        : inputSource);
        return new AiCallUiState(phase, title, reason, action, interruptible, value, audioRoute,
                durationSeconds, captionsVisible, duplex, meter, subtitleItems,
                privateStreamCapable, nextInput);
    }

    @NonNull
    public AiCallUiState withInputSource(@NonNull AiAudioInputSource nextSource) {
        Objects.requireNonNull(nextSource, "nextSource");
        boolean muted = nextSource == AiAudioInputSource.MUTED;
        return new AiCallUiState(phase, title, reason, action, interruptible, muted, audioRoute,
                durationSeconds, captionsVisible, duplex, muted ? 0f : meter, subtitleItems,
                privateStreamCapable, nextSource);
    }

    @NonNull
    public AiCallUiState withPrivateStreamCapable(boolean capable) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, captionsVisible, duplex, meter, subtitleItems,
                capable, inputSource);
    }

    @NonNull
    public AiCallUiState withDuplex(@NonNull VoiceDuplex value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, captionsVisible, value, meter, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withMeter(float value) {
        float clamped = Math.max(0f, Math.min(1f, value));
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, captionsVisible, duplex, clamped, subtitleItems,
                privateStreamCapable, inputSource);
    }

    @NonNull
    public AiCallUiState withSubtitleItems(@NonNull List<AiSubtitleItem> items) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted, audioRoute,
                durationSeconds, captionsVisible, duplex, meter, List.copyOf(items),
                privateStreamCapable, inputSource);
    }

    @NonNull
    private static Phase phase(@NonNull AgentUiActivity act, boolean running) {
        return switch (act) {
            case IDLE -> running ? Phase.CONNECTING : Phase.OFFLINE;
            case CONNECTING, SUSPENDED -> Phase.CONNECTING;
            case OBSERVING, LISTENING, MUTED -> Phase.LISTENING;
            case THINKING -> Phase.THINKING;
            case SPEAKING -> Phase.SPEAKING;
            case ERROR -> Phase.OFFLINE;
        };
    }

    @StringRes
    private static int title(@NonNull AgentUiActivity act, boolean running) {
        return switch (act) {
            case IDLE -> running ? R.string.ai_call_phase_connecting : R.string.ai_call_phase_ended;
            case CONNECTING, SUSPENDED -> R.string.ai_call_phase_connecting;
            case OBSERVING, LISTENING -> R.string.ai_call_phase_listening;
            case MUTED -> R.string.ai_orb_state_muted;
            case THINKING -> R.string.ai_call_phase_thinking;
            case SPEAKING -> R.string.ai_call_phase_speaking;
            case ERROR -> R.string.ai_call_phase_failed;
        };
    }
}
