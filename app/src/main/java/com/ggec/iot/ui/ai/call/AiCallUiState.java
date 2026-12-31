package com.ggec.iot.ui.ai.call;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentActiveToolView;
import com.ggec.iot.domain.ai.agent.AgentActivityStage;
import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;
import com.ggec.iot.ui.ai.common.AiMessages;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 通话页的完整界面状态：一帧渲染所需的全部数据（阶段、按钮、交流模式、双向音频路由、视觉流、电平、字幕）。
 */
public record AiCallUiState(
        @NonNull Phase phase,
        @StringRes int title,
        @Nullable @StringRes Integer reason,
        @NonNull Action action,
        boolean interruptible,
        boolean micMuted,
        boolean visualStreamActive,
        boolean cloudConnected,
        boolean explicitTurnActive,
        @NonNull AiAudioRouteSnapshot audioRoute,
        int durationSeconds,
        boolean captionsVisible,
        @NonNull VoiceTurnPolicy turnPolicy,
        float meter,
        @NonNull List<AiSubtitleItem> subtitleItems,
        boolean privateStreamCapable,
        @NonNull AiAudioInputSource inputSource,
        @NonNull AiVoiceModel activeVoiceModel,
        @NonNull Set<AiVoiceModel> configuredVoiceModels,
        @NonNull AiProcessDisplayMode processDisplayMode) {

    public AiCallUiState(
            @NonNull Phase phase,
            @StringRes int title,
            @Nullable @StringRes Integer reason,
            @NonNull Action action,
            boolean interruptible,
            boolean micMuted,
            boolean visualStreamActive,
            boolean cloudConnected,
            boolean explicitTurnActive,
            @NonNull AiAudioRouteSnapshot audioRoute,
            int durationSeconds,
            boolean captionsVisible,
            @NonNull VoiceTurnPolicy turnPolicy,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource,
            @NonNull AiVoiceModel activeVoiceModel,
            @NonNull Set<AiVoiceModel> configuredVoiceModels) {
        this(phase, title, reason, action, interruptible, micMuted, visualStreamActive,
                cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible,
                turnPolicy, meter, subtitleItems, privateStreamCapable, inputSource,
                activeVoiceModel, configuredVoiceModels, AiProcessDisplayMode.defaultMode());
    }

    public AiCallUiState(
            @NonNull Phase phase,
            @StringRes int title,
            @Nullable @StringRes Integer reason,
            @NonNull Action action,
            boolean interruptible,
            boolean micMuted,
            boolean visualStreamActive,
            @NonNull AiAudioRouteSnapshot audioRoute,
            int durationSeconds,
            boolean captionsVisible,
            @NonNull VoiceTurnPolicy turnPolicy,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource,
            @NonNull AiVoiceModel activeVoiceModel,
            @NonNull Set<AiVoiceModel> configuredVoiceModels) {
        this(phase, title, reason, action, interruptible, micMuted, visualStreamActive,
                phase == Phase.CONNECTED_READY || phase == Phase.SILENT_LISTENING || phase == Phase.LISTENING
                        || phase == Phase.THINKING || phase == Phase.SPEAKING || phase == Phase.MUTED,
                false, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter, subtitleItems,
                privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels);
    }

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
            @NonNull VoiceTurnPolicy turnPolicy,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource) {
        this(phase, title, reason, action, interruptible, micMuted, false, audioRoute,
                durationSeconds, captionsVisible, turnPolicy, meter, subtitleItems,
                privateStreamCapable, inputSource, AiVoiceModel.defaultModel(), Set.of());
    }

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
            @NonNull VoiceTurnPolicy turnPolicy,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems) {
        this(phase, title, reason, action, interruptible, micMuted, false, audioRoute,
                durationSeconds, captionsVisible, turnPolicy, meter, subtitleItems,
                false, micMuted ? AiAudioInputSource.MUTED : AiAudioInputSource.PHONE_MIC,
                AiVoiceModel.defaultModel(), Set.of());
    }

    public AiCallUiState {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(audioRoute, "audioRoute");
        Objects.requireNonNull(turnPolicy, "turnPolicy");
        subtitleItems = List.copyOf(subtitleItems);
        inputSource = Objects.requireNonNull(inputSource, "inputSource");
        activeVoiceModel = Objects.requireNonNull(activeVoiceModel, "activeVoiceModel");
        configuredVoiceModels = Set.copyOf(Objects.requireNonNull(configuredVoiceModels, "configuredVoiceModels"));
        processDisplayMode = processDisplayMode != null ? processDisplayMode : AiProcessDisplayMode.defaultMode();
    }

    public enum Phase {
        /** 未接通 / 空态（无云端流）。 */
        IDLE,
        /** 端侧离线低功耗待命唤醒态（无云端流）。 */
        STANDBY,
        /** 端侧/语义唤醒确认中。 */
        WAKING,
        /** 正在建立云端 AI 通道。 */
        CONNECTING,
        /** 云端 AI 已接通热备待命（如触摸触发已接通，等待按住或物理 VAD 发送即时消息）。 */
        CONNECTED_READY,
        /** 弱网挂起 / 正在重连。 */
        RECONNECTING,
        /** 主动陪伴静默聆听（结合 visualStreamActive 投影为视觉感知中）。 */
        SILENT_LISTENING,
        /** 正在聆听（实时对话、UI 按住即时消息、物理 VAD 即时消息统一归口）。 */
        LISTENING,
        /** 正在思考 / 工具调用。 */
        THINKING,
        /** 正在语音播报。 */
        SPEAKING,
        /** 麦克风已静音。 */
        MUTED,
        /** 陪伴会话已暂停（零音视频发送/零打扰，保留上下文与续传句柄）。 */
        PAUSED,
        /** 通话正常结束（挂断或单轮结束）：呈现静谧休眠态，绝不弹错误卡片或红球。 */
        ENDED,
        /** 通话发生真实错误（鉴权/网络/模型不可用）：展示恢复面板。 */
        ERROR,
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
        return idle(VoiceTurnPolicy.defaultMode());
    }

    @NonNull
    public static AiCallUiState idle(@NonNull VoiceTurnPolicy turnPolicy) {
        return new AiCallUiState(
                Phase.IDLE,
                R.string.ai_call_phase_idle,
                null,
                Action.NONE,
                false,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(turnPolicy, "turnPolicy"),
                0f,
                List.of(),
                false,
                AiAudioInputSource.PHONE_MIC,
                AiVoiceModel.defaultModel(),
                Set.of()
        );
    }

    @NonNull
    public static AiCallUiState connecting() {
        return connecting(VoiceTurnPolicy.defaultMode());
    }

    @NonNull
    public static AiCallUiState connecting(@NonNull VoiceTurnPolicy turnPolicy) {
        return new AiCallUiState(
                Phase.CONNECTING,
                R.string.ai_call_phase_connecting,
                null,
                Action.NONE,
                false,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(turnPolicy, "turnPolicy"),
                0f,
                List.of(),
                false,
                AiAudioInputSource.PHONE_MIC,
                AiVoiceModel.defaultModel(),
                Set.of()
        );
    }

    @NonNull
    public static AiCallUiState permissionDenied() {
        return permissionDenied(VoiceTurnPolicy.defaultMode());
    }

    @NonNull
    public static AiCallUiState permissionDenied(@NonNull VoiceTurnPolicy turnPolicy) {
        return new AiCallUiState(
                Phase.PERMISSION_DENIED,
                R.string.ai_call_no_permission,
                null,
                Action.NONE,
                false,
                false,
                false,
                AiAudioRouteSnapshot.speaker(),
                0,
                true,
                Objects.requireNonNull(turnPolicy, "turnPolicy"),
                0f,
                List.of(),
                false,
                AiAudioInputSource.PHONE_MIC,
                AiVoiceModel.defaultModel(),
                Set.of()
        );
    }

    @NonNull
    public static AiCallUiState fromRealtime(
            @NonNull AgentRealtimeView realtime,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource) {
        return fromRealtime(
                realtime,
                audioRoute,
                privateStreamCapable,
                inputSource,
                0,
                true,
                0f,
                List.of(),
                realtime.activeVoiceModel() != null ? realtime.activeVoiceModel() : AiVoiceModel.defaultModel(),
                Set.of());
    }

    /** 单次构造完整帧状态，消除每帧多次 {@code with*} 链式记录分配与集合拷贝。 */
    @NonNull
    public static AiCallUiState fromRealtime(
            @NonNull AgentRealtimeView realtime,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource,
            int durationSeconds,
            boolean captionsVisible,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems,
            @NonNull AiVoiceModel activeVoiceModel,
            @NonNull Set<AiVoiceModel> configuredVoiceModels) {
        return fromRealtime(
                realtime, audioRoute, privateStreamCapable, inputSource, durationSeconds,
                captionsVisible, meter, subtitleItems, activeVoiceModel, configuredVoiceModels,
                AiProcessDisplayMode.defaultMode());
    }

    @NonNull
    public static AiCallUiState fromRealtime(
            @NonNull AgentRealtimeView realtime,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean privateStreamCapable,
            @NonNull AiAudioInputSource inputSource,
            int durationSeconds,
            boolean captionsVisible,
            float meter,
            @NonNull List<AiSubtitleItem> subtitleItems,
            @NonNull AiVoiceModel activeVoiceModel,
            @NonNull Set<AiVoiceModel> configuredVoiceModels,
            @NonNull AiProcessDisplayMode processDisplayMode) {
        Objects.requireNonNull(realtime, "realtime");
        AgentUiActivity act = realtime.activity();
        boolean failed = act == AgentUiActivity.ERROR;
        AiFailureKind kind = realtime.errorKind();
        boolean interruptible = act == AgentUiActivity.SPEAKING || act == AgentUiActivity.THINKING;
        AiAudioInputSource effectiveInput = realtime.muted() ? AiAudioInputSource.MUTED : inputSource;
        float clampedMeter = Math.max(0f, Math.min(1f, meter));
        return new AiCallUiState(
                phase(act, realtime.running(), realtime.muted(), realtime.paused()),
                title(act, realtime.running(), realtime.muted(), realtime.paused(),
                        realtime.visualStreamActive(), realtime.activityView()),
                failed && kind != null ? AiMessages.failure(kind) : null,
                failed && kind != null
                        ? (kind.retryable() ? Action.RETRY : Action.SETTINGS)
                        : Action.NONE,
                interruptible,
                realtime.muted(),
                realtime.visualStreamActive(),
                realtime.cloudConnected(),
                realtime.explicitTurnActive(),
                audioRoute,
                durationSeconds,
                captionsVisible,
                realtime.turnPolicy(),
                clampedMeter,
                subtitleItems,
                privateStreamCapable,
                effectiveInput,
                activeVoiceModel,
                configuredVoiceModels,
                processDisplayMode
        );
    }

    public boolean live() {
        return switch (phase) {
            case WAKING, CONNECTING, CONNECTED_READY, RECONNECTING, SILENT_LISTENING, LISTENING, THINKING, SPEAKING, MUTED, PAUSED -> true;
            case IDLE, STANDBY, ENDED, ERROR, PERMISSION_DENIED -> false;
        };
    }

    public boolean ended() {
        return switch (phase) {
            case ENDED, ERROR -> true;
            case IDLE, STANDBY, WAKING, CONNECTING, CONNECTED_READY, RECONNECTING, SILENT_LISTENING, LISTENING, THINKING, SPEAKING, MUTED, PAUSED, PERMISSION_DENIED -> false;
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
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    /** 正常结束通话：进入静谧 ENDED 态，清除错误原因与恢复动作，保留时长与历史字幕供用户回看。 */
    @NonNull
    public AiCallUiState withNormalEnded(@NonNull AiAudioRouteSnapshot latestRoute) {
        return new AiCallUiState(Phase.ENDED, R.string.ai_call_phase_ended, null, Action.NONE,
                false, micMuted, false, false, false, Objects.requireNonNull(latestRoute, "latestRoute"),
                durationSeconds, captionsVisible, turnPolicy, 0f, subtitleItems,
                privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withAudioRoute(@NonNull AiAudioRouteSnapshot value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, Objects.requireNonNull(value, "audioRoute"),
                durationSeconds, captionsVisible, turnPolicy, meter, subtitleItems,
                privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withDurationSeconds(int value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, value, captionsVisible, turnPolicy, meter, subtitleItems,
                privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withCaptionsVisible(boolean value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, value, turnPolicy, meter, subtitleItems,
                privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withMicMuted(boolean value) {
        AiAudioInputSource nextInput = value
                ? AiAudioInputSource.MUTED
                : (inputSource == AiAudioInputSource.MUTED
                        ? (privateStreamCapable ? AiAudioInputSource.BLUETOOTH_DEVICE : AiAudioInputSource.PHONE_MIC)
                        : inputSource);
        return new AiCallUiState(phase, title, reason, action, interruptible, value,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, privateStreamCapable, nextInput, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withInputSource(@NonNull AiAudioInputSource nextSource) {
        Objects.requireNonNull(nextSource, "nextSource");
        boolean muted = nextSource == AiAudioInputSource.MUTED;
        return new AiCallUiState(phase, title, reason, action, interruptible, muted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, muted ? 0f : meter,
                subtitleItems, privateStreamCapable, nextSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withPrivateStreamCapable(boolean capable) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, capable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withTurnPolicy(@NonNull VoiceTurnPolicy value) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, value, meter,
                subtitleItems, privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withMeter(float value) {
        float clamped = Math.max(0f, Math.min(1f, value));
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, clamped,
                subtitleItems, privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withSubtitleItems(@NonNull List<AiSubtitleItem> items) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                List.copyOf(items), privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withActiveVoiceModel(@NonNull AiVoiceModel model) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, privateStreamCapable, inputSource, Objects.requireNonNull(model, "model"),
                configuredVoiceModels, processDisplayMode);
    }

    @NonNull
    public AiCallUiState withConfiguredVoiceModels(@NonNull Set<AiVoiceModel> configured) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, privateStreamCapable, inputSource, activeVoiceModel, Set.copyOf(configured),
                processDisplayMode);
    }

    @NonNull
    public AiCallUiState withProcessDisplayMode(@NonNull AiProcessDisplayMode mode) {
        return new AiCallUiState(phase, title, reason, action, interruptible, micMuted,
                visualStreamActive, cloudConnected, explicitTurnActive, audioRoute, durationSeconds, captionsVisible, turnPolicy, meter,
                subtitleItems, privateStreamCapable, inputSource, activeVoiceModel, configuredVoiceModels,
                Objects.requireNonNull(mode, "mode"));
    }

    /**
     * 严格统一优先级（与 {@code BotPresentationMapper} / {@code OrbUiMapper} 完全一致）：
     * {@code ERROR > CONNECTING/RECONNECTING > PAUSED > SPEAKING > THINKING > LISTENING > MUTED > OBSERVING}。
     */
    @NonNull
    private static Phase phase(@NonNull AgentUiActivity act, boolean running, boolean muted, boolean paused) {
        if (act == AgentUiActivity.ERROR) {
            return Phase.ERROR;
        }
        if (act == AgentUiActivity.CONNECTING) {
            return Phase.CONNECTING;
        }
        if (act == AgentUiActivity.SUSPENDED) {
            return Phase.RECONNECTING;
        }
        if (paused || act == AgentUiActivity.PAUSED) {
            return Phase.PAUSED;
        }
        if (act == AgentUiActivity.SPEAKING) {
            return Phase.SPEAKING;
        }
        if (act == AgentUiActivity.THINKING) {
            return Phase.THINKING;
        }
        if (act == AgentUiActivity.LISTENING) {
            return Phase.LISTENING;
        }
        if (act == AgentUiActivity.MUTED || (muted && running)) {
            return Phase.MUTED;
        }
        return switch (act) {
            case IDLE -> running ? Phase.CONNECTING : Phase.ENDED;
            case STANDBY -> Phase.STANDBY;
            case WAKING -> Phase.WAKING;
            case CONNECTED_READY -> running ? Phase.CONNECTED_READY : Phase.ENDED;
            case SILENT_LISTENING -> Phase.SILENT_LISTENING;
            case ENDED -> Phase.ENDED;
            default -> Phase.ENDED;
        };
    }

    @StringRes
    private static int title(
            @NonNull AgentUiActivity act,
            boolean running,
            boolean muted,
            boolean paused,
            boolean visualStreamActive,
            @NonNull AgentActivityView activityView) {
        if (act == AgentUiActivity.ERROR) {
            return R.string.ai_call_phase_failed;
        }
        if (act == AgentUiActivity.CONNECTING) {
            return R.string.ai_call_phase_connecting;
        }
        if (act == AgentUiActivity.SUSPENDED) {
            return R.string.ai_call_phase_reconnecting;
        }
        if (paused || act == AgentUiActivity.PAUSED) {
            return R.string.ai_call_phase_paused;
        }
        if (act == AgentUiActivity.SPEAKING) {
            return R.string.ai_call_phase_speaking;
        }
        if (act == AgentUiActivity.THINKING) {
            return titleResForActivity(activityView);
        }
        if (act == AgentUiActivity.LISTENING) {
            return activityView.mediaUploading()
                    ? R.string.ai_call_phase_uploading_media
                    : R.string.ai_call_phase_listening;
        }
        if (act == AgentUiActivity.MUTED || (muted && running)) {
            return R.string.ai_call_phase_muted;
        }
        return switch (act) {
            case IDLE -> running ? R.string.ai_call_phase_connecting : R.string.ai_call_phase_ended;
            case STANDBY -> R.string.ai_call_phase_standby;
            case WAKING -> R.string.ai_call_phase_waking;
            case CONNECTED_READY -> running ? R.string.ai_call_phase_connected_ready : R.string.ai_call_phase_ended;
            case SILENT_LISTENING -> activityView.stage() == AgentActivityStage.ARBITRATING
                    ? R.string.ai_call_phase_arbitrating
                    : (visualStreamActive
                            ? R.string.ai_call_phase_visual_observing
                            : R.string.ai_call_phase_silent_listening);
            case ENDED -> R.string.ai_call_phase_ended;
            default -> R.string.ai_call_phase_ended;
        };
    }

    /**
     * 严格基于强类型 {@link AgentActivityStage} 与 {@link AgentActiveToolView#category()} 映射阶段文案，
     * 彻底消除对工具名做字符串子串猜测；供通话页与全局悬浮球共享同一真源。
     */
    @StringRes
    public static int titleResForActivity(@NonNull AgentActivityView activityView) {
        if (activityView.pendingApproval() != null
                || activityView.stage() == AgentActivityStage.AWAITING_APPROVAL) {
            return R.string.ai_call_phase_awaiting_approval;
        }
        AgentActiveToolView tool = activityView.primaryTool();
        if (tool != null || activityView.stage() == AgentActivityStage.EXECUTING_TOOL) {
            if (tool == null) {
                return R.string.ai_call_phase_tool_running;
            }
            if (tool.awaitingApproval()) {
                return R.string.ai_call_phase_awaiting_approval;
            }
            return switch (tool.category()) {
                case MEDIA_PERCEPTION -> R.string.ai_call_phase_tool_photo;
                case ENDPOINT_TELEMETRY -> R.string.ai_call_phase_tool_device_read;
                case ENDPOINT_CONTROL -> R.string.ai_call_phase_tool_device_write;
                case COGNITION_MEMORY -> R.string.ai_call_phase_tool_memory;
                case PERSONAL_DATA -> R.string.ai_call_phase_tool_personal;
                case AGENT_ORCHESTRATION -> R.string.ai_call_phase_tool_reasoner;
                case EXTERNAL_SERVICE -> R.string.ai_call_phase_tool_running;
            };
        }
        return switch (activityView.stage()) {
            case UPLOADING_MEDIA -> R.string.ai_call_phase_uploading_media;
            case TRANSCRIBING -> R.string.ai_call_phase_transcribing;
            case ARBITRATING -> R.string.ai_call_phase_arbitrating;
            case PREPARING_CONTEXT -> R.string.ai_call_phase_preparing_context;
            case REASONING_DEEP -> R.string.ai_call_phase_tool_reasoner;
            case READING_RESOURCE -> R.string.ai_call_phase_reading_resource;
            case DELEGATING -> R.string.ai_call_phase_delegating;
            case HANDING_OFF -> R.string.ai_call_phase_handing_off;
            case AWAITING_APPROVAL -> R.string.ai_call_phase_awaiting_approval;
            case EXECUTING_TOOL -> R.string.ai_call_phase_tool_running;
            default -> R.string.ai_call_phase_thinking;
        };
    }
}
