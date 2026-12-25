package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiConversationSummary;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageFailure;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiUsage;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.CloudStreamState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.wakeup.WakeupState;

import java.util.ArrayList;
import java.util.List;

/** 包私有纯类型翻译器（:biz_agent model <-> :app domain/ai/agent）。 */
final class AgentValueMapper {

    private AgentValueMapper() {
    }

    @NonNull
    static AgentRealtimeSnapshot mapRealtimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        AgentRealtimeView realtime = raw.activeRealtimeSession() != null
                ? mapRealtime(raw.activeRealtimeSession()) : null;
        return new AgentRealtimeSnapshot(
                raw.globalEnabled(),
                raw.networkAvailable(),
                mapWakeupActivity(raw.wakeupState()),
                realtime,
                raw.revision());
    }

    @NonNull
    static AgentTextChatSnapshot mapTextChatSnapshot(
            @NonNull AgentRuntimeSnapshot raw,
            @NonNull AiSettings settings,
            int historyRevision) {
        AgentTextView text = mapText(raw.activeTextSession(), raw.sessionHistory(), settings, historyRevision);
        List<AiConversationSummary> history = new ArrayList<>(raw.sessionHistory().size());
        for (AgentSessionSummary s : raw.sessionHistory()) {
            history.add(new AiConversationSummary(
                    s.sessionId(),
                    s.title() == null ? "" : s.title(),
                    s.updatedAtMs(),
                    s.messageCount(),
                    s.preview() == null ? "" : s.preview()));
        }
        return new AgentTextChatSnapshot(text, history, raw.revision());
    }

    @NonNull
    static AgentRealtimeView mapRealtime(@NonNull AgentSessionSnapshot s) {
        List<AgentTurnView> turns = new ArrayList<>(s.messages().size() + 2);
        for (AgentMessage m : s.messages()) {
            if (m.role() != AgentMessage.Role.USER && m.role() != AgentMessage.Role.ASSISTANT) {
                continue;
            }
            byte[] img = null;
            String mime = null;
            for (ContentPart p : m.parts()) {
                if (p instanceof ContentPart.Image i) {
                    img = i.data();
                    mime = i.mimeType();
                    break;
                }
            }
            String text = m.plainText().trim();
            if (text.isEmpty() && img == null) {
                continue;
            }
            turns.add(new AgentTurnView(
                    m.id(), m.role() == AgentMessage.Role.USER, text, true, img, mime));
        }
        if (s.liveUserText() != null && !s.liveUserText().isBlank()) {
            String trimmedUser = s.liveUserText().trim();
            if (!matchesLastTurnOfRole(turns, true, trimmedUser)) {
                turns.add(new AgentTurnView(
                        "live_user", true, trimmedUser, false, null, null));
            }
        }
        if (s.liveAssistantText() != null && !s.liveAssistantText().isBlank()) {
            String trimmedAssistant = s.liveAssistantText().trim();
            if (!matchesLastTurnOfRole(turns, false, trimmedAssistant)) {
                turns.add(new AgentTurnView(
                        "live_assistant", false, s.liveAssistantText(), false, null, null));
            }
        }
        AiVoiceModel activeVoiceModel = s.activeModelRef() != null
                ? AppModelPoolAdapter.voicePresetFromProviderId(s.activeModelRef().providerId())
                : null;
        AgentRealtimeMode mode = mapMode(s.mode());
        boolean ambientCompanion = mode == AgentRealtimeMode.AMBIENT_COMPANION;
        boolean cloudConnected = s.cloudStreamState() == CloudStreamState.CONNECTED;
        return new AgentRealtimeView(
                s.sessionId(),
                s.activeAgentId(),
                mode,
                mapActivity(s.activity()),
                s.isRunning(),
                cloudConnected,
                s.activeModelLabel(),
                activeVoiceModel,
                s.duplex() == AgentDuplex.HALF_DUPLEX ? VoiceDuplex.HALF_DUPLEX : VoiceDuplex.FULL_DUPLEX,
                s.muted(),
                s.visualStreamActive(),
                s.explicitTurnActive(),
                ambientCompanion,
                s.inputAudioLevel(),
                s.liveUserText(),
                s.liveAssistantText(),
                turns,
                s.error() != null ? mapFailureKind(s.error().kind()) : null,
                s.error() != null ? s.error().detail() : null,
                s.startedAtMs());
    }

    @NonNull
    static AgentTextView mapText(
            @Nullable AgentSessionSnapshot raw,
            @NonNull List<AgentSessionSummary> history,
            @NonNull AiSettings settings,
            int historyRevision) {
        AiActiveModel activeModel = settings.textModel().orElse(null);
        AgentTextView.Readiness readiness;
        if (!settings.hasConfiguredPlatform()) {
            readiness = AgentTextView.Readiness.NO_PLATFORM;
        } else if (activeModel == null) {
            readiness = AgentTextView.Readiness.NO_MODEL;
        } else {
            readiness = AgentTextView.Readiness.READY;
        }
        if (raw == null) {
            return new AgentTextView(
                    true, AiConversation.empty("", 0L), activeModel, readiness,
                    false, false, settings.voiceReady(), settings.preferences(), historyRevision);
        }
        List<AiMessage> messages = new ArrayList<>(raw.messages().size());
        for (AgentMessage m : raw.messages()) {
            if (m.role() != AgentMessage.Role.USER && m.role() != AgentMessage.Role.ASSISTANT) {
                continue;
            }
            AiRole role = m.role() == AgentMessage.Role.USER ? AiRole.USER : AiRole.ASSISTANT;
            String text = m.plainText();
            String reasoning = m.reasoningText();
            AiMessageStatus status = switch (m.status()) {
                case PENDING, STREAMING -> AiMessageStatus.STREAMING;
                case STOPPED, INTERRUPTED -> AiMessageStatus.STOPPED;
                case FAILED -> AiMessageStatus.ERROR;
                case COMPLETE -> AiMessageStatus.COMPLETE;
            };
            AiFinishReason finish = mapFinishReason(m.finishReason());
            AiMessageFailure failure = m.error() != null
                    ? new AiMessageFailure(mapFailureKind(m.error().kind())) : null;
            AiUsage usage = m.usage().isEmpty()
                    ? null
                    : new AiUsage(m.usage().inputTokens(), m.usage().outputTokens(), m.usage().totalTokens(), null, null, null);
            long elapsed = Math.max(0L, m.updatedAtMs() - m.createdAtMs());
            messages.add(new AiMessage(
                    m.id(),
                    role,
                    text,
                    reasoning.isEmpty() ? null : reasoning,
                    status,
                    failure,
                    finish,
                    m.modelLabel(),
                    m.createdAtMs(),
                    elapsed,
                    usage));
        }
        String title = "";
        for (AgentSessionSummary summary : history) {
            if (raw.sessionId().equals(summary.sessionId()) && summary.title() != null) {
                title = summary.title();
                break;
            }
        }
        AiConversation conv = new AiConversation(
                raw.sessionId(),
                title,
                raw.startedAtMs(),
                raw.updatedAtMs(),
                messages);
        boolean generating = raw.activity() == AgentActivityState.THINKING
                || raw.messages().stream().anyMatch(m -> m.status() == AgentMessage.Status.STREAMING);
        return new AgentTextView(
                true, conv, activeModel, readiness, generating, false,
                settings.voiceReady(), settings.preferences(), historyRevision);
    }

    @NonNull
    static AgentModelOption mapModelOption(@NonNull ModelCandidate candidate) {
        String providerId = candidate.descriptor().ref().providerId();
        var preset = AppModelPoolAdapter.voicePresetFromProviderId(providerId);
        String exposedProviderId = preset != null ? preset.id() : providerId;
        return new AgentModelOption(
                exposedProviderId,
                candidate.descriptor().ref().modelId(),
                candidate.descriptor().displayName(),
                candidate.descriptor().subtitle(),
                candidate.descriptor().configured(),
                candidate.activeForAgent(),
                candidate.descriptor().supports(ModelCapability.VISION_IMAGE),
                candidate.descriptor().supports(ModelCapability.TOOL_CALLING));
    }

    @NonNull
    static AgentDuplex toSdkDuplex(@NonNull VoiceDuplex duplex) {
        return duplex == VoiceDuplex.HALF_DUPLEX ? AgentDuplex.HALF_DUPLEX : AgentDuplex.FULL_DUPLEX;
    }

    @NonNull
    static AgentUiActivity mapActivity(@NonNull AgentActivityState state) {
        return switch (state) {
            case IDLE -> AgentUiActivity.IDLE;
            case STANDBY -> AgentUiActivity.STANDBY;
            case WAKING -> AgentUiActivity.WAKING;
            case CONNECTING -> AgentUiActivity.CONNECTING;
            case CONNECTED_READY -> AgentUiActivity.CONNECTED_READY;
            case SILENT_LISTENING -> AgentUiActivity.SILENT_LISTENING;
            case LISTENING -> AgentUiActivity.LISTENING;
            case THINKING -> AgentUiActivity.THINKING;
            case SPEAKING -> AgentUiActivity.SPEAKING;
            case MUTED -> AgentUiActivity.MUTED;
            case SUSPENDED -> AgentUiActivity.SUSPENDED;
            case ENDED -> AgentUiActivity.ENDED;
            case ERROR -> AgentUiActivity.ERROR;
        };
    }

    @NonNull
    private static AgentRealtimeMode mapMode(@NonNull RealtimeSessionMode mode) {
        return switch (mode) {
            case INTERACTIVE_CALL -> AgentRealtimeMode.INTERACTIVE_CALL;
            case SINGLE_TURN_QA -> AgentRealtimeMode.SINGLE_TURN_QA;
            case AMBIENT_COMPANION -> AgentRealtimeMode.AMBIENT_COMPANION;
        };
    }

    @NonNull
    private static AgentUiActivity mapWakeupActivity(@NonNull WakeupState state) {
        return switch (state) {
            case DORMANT -> AgentUiActivity.IDLE;
            case ARMED_STANDBY -> AgentUiActivity.STANDBY;
            case VERIFYING_WAKEUP -> AgentUiActivity.WAKING;
            case OBSERVING -> AgentUiActivity.SILENT_LISTENING;
            case ACTIVE_DIALOG -> AgentUiActivity.LISTENING;
        };
    }

    private static boolean matchesLastTurnOfRole(
            @NonNull List<AgentTurnView> turns,
            boolean userRole,
            @NonNull String trimmedCandidate) {
        for (int i = turns.size() - 1; i >= 0; i--) {
            AgentTurnView t = turns.get(i);
            if (t.user() == userRole) {
                return t.text().trim().equals(trimmedCandidate);
            }
        }
        return false;
    }

    @NonNull
    static AiFailureKind mapFailureKind(@NonNull AgentError.Kind kind) {
        return switch (kind) {
            case NETWORK_OFFLINE, TRANSPORT_DROPPED -> AiFailureKind.NETWORK;
            case RATE_LIMITED -> AiFailureKind.RATE_LIMITED;
            case UPSTREAM_UNAVAILABLE -> AiFailureKind.SERVER;
            case AUTH_INVALID -> AiFailureKind.AUTHENTICATION;
            case MODEL_NOT_CONFIGURED -> AiFailureKind.VOICE_NOT_CONFIGURED;
            case MODEL_INCOMPATIBLE -> AiFailureKind.UNSUPPORTED_CAPABILITY;
            case STORAGE_CORRUPT -> AiFailureKind.STORAGE;
            case AUDIO_FOCUS_LOST, TURN_REJECTED, TOOL_FAILED, TOOL_TIMEOUT, GUARDRAIL_BLOCKED, INTERNAL ->
                    AiFailureKind.UNKNOWN;
        };
    }

    @NonNull
    private static AiFinishReason mapFinishReason(@Nullable AgentMessage.FinishReason reason) {
        if (reason == null) {
            return AiFinishReason.STOP;
        }
        return switch (reason) {
            case STOP -> AiFinishReason.STOP;
            case LENGTH -> AiFinishReason.LENGTH;
            case CONTENT_FILTER -> AiFinishReason.FILTERED;
            case TOOL_CALLS, CANCELLED, UNKNOWN -> AiFinishReason.OTHER;
        };
    }
}
