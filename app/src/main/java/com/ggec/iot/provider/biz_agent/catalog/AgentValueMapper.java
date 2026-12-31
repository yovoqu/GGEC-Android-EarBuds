package com.ggec.iot.provider.biz_agent.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentActiveToolView;
import com.ggec.iot.domain.ai.agent.AgentActivityStage;
import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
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
import com.ggec.iot.provider.biz_agent.BotPresentationMapper;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯无状态值对象翻译器（{@code :biz_agent} 内核事实 -&gt; {@code :app} 领域视图）。
 * <ul>
 *   <li>严禁向 UI 透传原始英文异常 {@code error().detail()}，仅暴露结构化 {@link AiFailureKind}；</li>
 *   <li>完整映射 {@link AgentError.Kind} 全枚举至语义匹配的 {@link AiFailureKind}；</li>
 *   <li>文本对话支持 {@code TOOL} 角色与多模态图片附件投影。</li>
 * </ul>
 */
public final class AgentValueMapper {

    private AgentValueMapper() {
    }

    @NonNull
    public static AgentRealtimeSnapshot mapRealtimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        AgentRealtimeView realtime = raw.activeRealtimeSession() != null
                ? mapRealtime(raw.activeRealtimeSession()) : null;
        return new AgentRealtimeSnapshot(
                raw.globalEnabled(),
                raw.networkAvailable(),
                BotPresentationMapper.projectStandbyActivity(raw.wakeupStandbyStatus()),
                realtime,
                mapDualBrain(raw.workingBelief()),
                raw.revision());
    }

    @NonNull
    public static AgentTextChatSnapshot mapTextChatSnapshot(
            @NonNull AgentRuntimeSnapshot raw,
            @NonNull AiSettings settings,
            int historyRevision) {
        AgentTextView text = mapText(
                raw.activeTextSession(), raw.sessionHistory(), raw.workingBelief(), settings, historyRevision);
        List<AiConversationSummary> history = new ArrayList<>(raw.sessionHistory().size());
        for (AgentSessionSummary s : raw.sessionHistory()) {
            history.add(new AiConversationSummary(
                    s.sessionId(),
                    s.title() == null ? "" : s.title(),
                    s.updatedAtMs(),
                    s.messageCount(),
                    s.preview() == null ? "" : s.preview()));
        }
        return new AgentTextChatSnapshot(
                text,
                history,
                mapPendingApprovals(raw.pendingApprovals()),
                raw.revision());
    }

    @NonNull
    public static List<AgentPendingApproval> mapPendingApprovals(@NonNull List<PendingApproval> rawList) {
        if (rawList.isEmpty()) {
            return List.of();
        }
        List<AgentPendingApproval> out = new ArrayList<>(rawList.size());
        for (PendingApproval p : rawList) {
            out.add(mapPendingApproval(p));
        }
        return List.copyOf(out);
    }

    @NonNull
    public static AgentPendingApproval mapPendingApproval(@NonNull PendingApproval p) {
        return new AgentPendingApproval(
                p.approvalId(),
                p.runId(),
                p.sessionId(),
                p.agentId(),
                p.callId(),
                p.toolName(),
                p.argumentsJson(),
                p.riskTier().name(),
                p.createdAtMs());
    }

    @NonNull
    public static AgentDualBrainView mapDualBrain(@Nullable WorkingBeliefSnapshot belief) {
        if (belief == null || belief.isEmpty()) {
            return AgentDualBrainView.EMPTY;
        }
        List<AgentDualBrainView.TaskItem> tasks = new ArrayList<>(belief.runningTasks().size());
        for (WorkingBeliefSnapshot.ActiveTaskBrief t : belief.runningTasks()) {
            tasks.add(new AgentDualBrainView.TaskItem(
                    t.taskId(),
                    t.goal(),
                    mapSlowBrainPhase(t.status()),
                    t.activeToolName(),
                    t.progressSummary(),
                    t.stepCount(),
                    t.updatedAtMs()));
        }
        List<AgentDualBrainView.InsightItem> insights = new ArrayList<>(belief.pendingInsights().size());
        for (WorkingBeliefSnapshot.InsightItem item : belief.pendingInsights()) {
            insights.add(new AgentDualBrainView.InsightItem(
                    item.insightId(),
                    item.source(),
                    item.summary(),
                    item.urgency(),
                    item.createdAtMs()));
        }
        return new AgentDualBrainView(tasks, insights);
    }

    @NonNull
    public static AgentActivityView mapActivity(
            @Nullable SessionActivitySnapshot raw,
            @Nullable PendingApproval pendingApproval) {
        if (raw == null && pendingApproval == null) {
            return AgentActivityView.IDLE;
        }
        AgentPendingApproval mappedApproval = pendingApproval != null ? mapPendingApproval(pendingApproval) : null;
        if (raw == null) {
            return new AgentActivityView(
                    AgentActivityStage.AWAITING_APPROVAL, List.of(), false, null, null, mappedApproval);
        }
        List<AgentActiveToolView> tools = new ArrayList<>(raw.activeTools().size());
        for (ActiveToolExecution t : raw.activeTools()) {
            tools.add(new AgentActiveToolView(
                    t.callId(),
                    t.toolName(),
                    mapToolCategory(t.category()),
                    t.readOnly(),
                    t.asyncBackground(),
                    t.state() == ToolInvocationState.AWAITING_HUMAN,
                    t.progressMessage(),
                    t.startedAtMs()));
        }
        return new AgentActivityView(
                mapActivityStage(raw.stage()),
                tools,
                raw.mediaTransfer().isActive(),
                raw.liveReasoningText(),
                raw.detail(),
                mappedApproval);
    }

    @NonNull
    public static AgentRealtimeView mapRealtime(@NonNull AgentSessionSnapshot s) {
        List<AgentTurnView> turns = new ArrayList<>(s.messages().size() + 2);
        for (AgentMessage m : s.messages()) {
            if (m.role() != AgentMessage.Role.USER
                    && m.role() != AgentMessage.Role.ASSISTANT
                    && m.role() != AgentMessage.Role.TOOL) {
                continue;
            }
            byte[] img = null;
            String mime = null;
            ContentPart.ToolTrace rawTrace = null;
            for (ContentPart p : m.parts()) {
                if (img == null && p instanceof ContentPart.Image i && i.data().length > 0) {
                    img = i.data();
                    mime = i.mimeType();
                } else if (rawTrace == null && p instanceof ContentPart.ToolTrace tt) {
                    rawTrace = tt;
                }
            }
            if (m.role() == AgentMessage.Role.TOOL) {
                AgentToolTraceView mappedTrace = rawTrace != null ? mapToolTrace(rawTrace) : null;
                AgentToolPresentation presentation = AgentToolPresentation.from(mappedTrace, img, mime);
                if (presentation == null) {
                    continue;
                }
                boolean finalized = !(presentation instanceof AgentToolPresentation.WorkflowStep step
                        && step.trace().isActive());
                turns.add(new AgentTurnView(
                        m.id(), AiRole.TOOL, false, "", finalized, img, mime, presentation));
                continue;
            }
            String text = m.plainText().trim();
            if (text.isEmpty() && img == null) {
                continue;
            }
            AiRole role = m.role() == AgentMessage.Role.USER ? AiRole.USER : AiRole.ASSISTANT;
            turns.add(new AgentTurnView(
                    m.id(), role, role == AiRole.USER, text, true, img, mime, null));
        }
        if (s.liveUserText() != null && !s.liveUserText().isBlank()) {
            String trimmedUser = s.liveUserText().trim();
            if (!matchesLastTurnOfRole(turns, AiRole.USER, trimmedUser)) {
                turns.add(new AgentTurnView(
                        "live_user", AiRole.USER, true, trimmedUser, false, null, null, null));
            }
        }
        if (s.liveAssistantText() != null && !s.liveAssistantText().isBlank()) {
            String trimmedAssistant = s.liveAssistantText().trim();
            if (!matchesLastTurnOfRole(turns, AiRole.ASSISTANT, trimmedAssistant)) {
                turns.add(new AgentTurnView(
                        "live_assistant", AiRole.ASSISTANT, false, s.liveAssistantText(), false, null, null, null));
            }
        }
        AiVoiceModel activeVoiceModel = s.activeModelRef() != null
                ? AppModelPoolAdapter.voicePresetFromProviderId(s.activeModelRef().providerId())
                : null;
        AgentRealtimeMode mode = mapMode(s.mode());
        boolean ambientCompanion = mode == AgentRealtimeMode.AMBIENT_COMPANION;
        AgentActivityView activityView = mapActivity(s.activity(), s.pendingApproval());
        // 绝不透传原始英文 error().detail() 给界面，文案统一由 UI 层依据结构化 errorKind 本地化渲染。
        return new AgentRealtimeView(
                s.sessionId(),
                s.activeAgentId(),
                mode,
                BotPresentationMapper.projectUiActivity(s),
                BotPresentationMapper.projectBotVisualState(s),
                s.isRunning(),
                s.isConnected(),
                s.isPaused(),
                s.activeModelLabel(),
                activeVoiceModel,
                s.duplex() == AgentDuplex.HALF_DUPLEX ? VoiceDuplex.HALF_DUPLEX : VoiceDuplex.FULL_DUPLEX,
                s.muted(),
                s.hasActiveModality(MediaModality.IMAGE),
                s.isExplicitTurnActive(),
                ambientCompanion,
                s.inputAudioLevel(),
                s.liveUserText(),
                s.liveAssistantText(),
                turns,
                s.error() != null ? mapFailureKind(s.error().kind()) : null,
                null,
                s.startedAtMs(),
                s.activeToolName(),
                activityView,
                s.userSpeaking());
    }

    @NonNull
    public static AgentTextView mapText(
            @Nullable AgentSessionSnapshot raw,
            @NonNull List<AgentSessionSummary> history,
            @NonNull AiSettings settings,
            int historyRevision) {
        return mapText(raw, history, WorkingBeliefSnapshot.EMPTY, settings, historyRevision);
    }

    @NonNull
    public static AgentTextView mapText(
            @Nullable AgentSessionSnapshot raw,
            @NonNull List<AgentSessionSummary> history,
            @Nullable WorkingBeliefSnapshot belief,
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
        AgentDualBrainView dualBrain = mapDualBrain(belief);
        if (raw == null) {
            return new AgentTextView(
                    true, AiConversation.empty("", 0L), activeModel, readiness,
                    false, false, settings.voiceReady(), settings.preferences(), historyRevision,
                    AgentActivityView.IDLE, dualBrain);
        }
        List<AiMessage> messages = new ArrayList<>(raw.messages().size());
        for (AgentMessage m : raw.messages()) {
            AiRole role = switch (m.role()) {
                case USER -> AiRole.USER;
                case ASSISTANT -> AiRole.ASSISTANT;
                case TOOL -> AiRole.TOOL;
                case SYSTEM -> null;
            };
            if (role == null) {
                continue;
            }
            byte[] img = null;
            String mime = null;
            ContentPart.ToolTrace rawTrace = null;
            for (ContentPart part : m.parts()) {
                if (img == null && part instanceof ContentPart.Image image) {
                    img = image.data();
                    mime = image.mimeType();
                } else if (rawTrace == null && part instanceof ContentPart.ToolTrace tt) {
                    rawTrace = tt;
                }
            }
            AgentToolTraceView mappedTrace = rawTrace != null ? mapToolTrace(rawTrace) : null;
            AgentToolPresentation toolPresentation = role == AiRole.TOOL
                    ? AgentToolPresentation.from(mappedTrace, img, mime)
                    : null;
            if (role == AiRole.TOOL && toolPresentation == null && m.plainText().isBlank()) {
                continue;
            }
            String text = m.plainText();
            if (role == AiRole.TOOL) {
                if (toolPresentation instanceof AgentToolPresentation.MediaCapture) {
                    text = "";
                } else if (text.isBlank()) {
                    if (toolPresentation instanceof AgentToolPresentation.WorkflowStep step) {
                        text = step.trace().payload().summary() != null ? step.trace().payload().summary() : "";
                    } else {
                        text = formatToolSummary(m.parts());
                    }
                }
            }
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
                    usage,
                    img,
                    mime,
                    toolPresentation));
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
        boolean generating = raw.turnState() == AgentTurnState.THINKING
                || raw.turnState() == AgentTurnState.SPEAKING
                || raw.messages().stream().anyMatch(m -> m.status() == AgentMessage.Status.STREAMING);
        AgentActivityView activityView = mapActivity(raw.activity(), raw.pendingApproval());
        return new AgentTextView(
                true, conv, activeModel, readiness, generating, false,
                settings.voiceReady(), settings.preferences(), historyRevision,
                activityView, dualBrain);
    }

    @NonNull
    private static AgentActivityStage mapActivityStage(@NonNull TurnActivityStage stage) {
        return switch (stage) {
            case IDLE -> AgentActivityStage.IDLE;
            case LISTENING -> AgentActivityStage.LISTENING;
            case UPLOADING_MEDIA -> AgentActivityStage.UPLOADING_MEDIA;
            case TRANSCRIBING -> AgentActivityStage.TRANSCRIBING;
            case ARBITRATING -> AgentActivityStage.ARBITRATING;
            case PREPARING_CONTEXT -> AgentActivityStage.PREPARING_CONTEXT;
            case THINKING_FAST -> AgentActivityStage.THINKING_FAST;
            case REASONING_DEEP -> AgentActivityStage.REASONING_DEEP;
            case EXECUTING_TOOL -> AgentActivityStage.EXECUTING_TOOL;
            case AWAITING_APPROVAL -> AgentActivityStage.AWAITING_APPROVAL;
            case READING_RESOURCE -> AgentActivityStage.READING_RESOURCE;
            case DELEGATING -> AgentActivityStage.DELEGATING;
            case HANDING_OFF -> AgentActivityStage.HANDING_OFF;
            case STREAMING_TEXT -> AgentActivityStage.STREAMING_TEXT;
            case SPEAKING -> AgentActivityStage.SPEAKING;
            case DRAINING_PLAYBACK -> AgentActivityStage.DRAINING_PLAYBACK;
        };
    }

    @NonNull
    public static AgentToolTraceView mapToolTrace(@NonNull ContentPart.ToolTrace trace) {
        AgentToolTraceView.Failure failure = null;
        if (trace.status() == ToolTraceStatus.FAILED || trace.failure() != null) {
            String rawCode = trace.failure() != null ? trace.failure().code() : null;
            failure = new AgentToolTraceView.Failure(mapToolFailureKind(rawCode, trace.status()), rawCode);
        }
        return new AgentToolTraceView(
                trace.callId(),
                trace.toolName(),
                trace.displayName(),
                mapToolCategory(trace.category()),
                mapToolOrigin(trace.origin()),
                mapToolTraceStatus(trace.status()),
                new AgentToolTraceView.Payload(
                        trace.payload().argumentsJson(),
                        trace.payload().resultJson(),
                        trace.payload().summary()),
                failure,
                new AgentToolTraceView.Metrics(
                        trace.metrics().startedAtMs(),
                        trace.metrics().durationMs(),
                        trace.metrics().retryCount()));
    }

    @NonNull
    private static AgentToolTraceView.FailureKind mapToolFailureKind(
            @Nullable String rawCode,
            @NonNull ToolTraceStatus status) {
        if (status == ToolTraceStatus.CANCELLED) {
            return AgentToolTraceView.FailureKind.CANCELLED;
        }
        if (rawCode == null || rawCode.isBlank()) {
            return AgentToolTraceView.FailureKind.EXECUTION_FAILED;
        }
        String normalized = rawCode.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "CAMERA_COVERED" -> AgentToolTraceView.FailureKind.CAMERA_COVERED;
            case "NOT_CONNECTED", "DEVICE_NOT_CONNECTED", "NETWORK_OFFLINE" ->
                    AgentToolTraceView.FailureKind.DEVICE_DISCONNECTED;
            case "BUSY_MEETING_RECORD" -> AgentToolTraceView.FailureKind.DEVICE_BUSY_RECORDING;
            case "BUSY_AUDIO_SESSION" -> AgentToolTraceView.FailureKind.DEVICE_BUSY_AUDIO;
            case "TIMEOUT", "TOOL_TIMEOUT" -> AgentToolTraceView.FailureKind.TIMEOUT;
            case "TOOL_POLICY_DENIED", "READ_ONLY_SANDBOX_DENIED", "GLOBAL_DISABLED",
                    "HUMAN_REJECTED", "OUTPUT_GUARDRAIL_BLOCKED" ->
                    AgentToolTraceView.FailureKind.PERMISSION_DENIED;
            case "TOOL_RATE_LIMITED", "TOOL_BULKHEAD_REJECTED", "TOOL_CIRCUIT_OPEN" ->
                    AgentToolTraceView.FailureKind.RATE_LIMITED;
            case "TOOL_CANCELLED" -> AgentToolTraceView.FailureKind.CANCELLED;
            case "UNSUPPORTED_OPERATION", "REASONER_UNAVAILABLE" ->
                    AgentToolTraceView.FailureKind.UNSUPPORTED;
            default -> AgentToolTraceView.FailureKind.EXECUTION_FAILED;
        };
    }

    @NonNull
    private static AgentToolTraceView.Origin mapToolOrigin(@NonNull ToolOrigin origin) {
        return switch (origin) {
            case BUILTIN_CORE -> AgentToolTraceView.Origin.BUILTIN;
            case HOST_ENDPOINT -> AgentToolTraceView.Origin.DEVICE;
            case EXTERNAL_MCP -> AgentToolTraceView.Origin.MCP;
            case AGENT_PRIVATE -> AgentToolTraceView.Origin.AGENT;
        };
    }

    @NonNull
    private static AgentToolTraceView.Status mapToolTraceStatus(@NonNull ToolTraceStatus status) {
        return switch (status) {
            case PREPARING -> AgentToolTraceView.Status.PREPARING;
            case AWAITING_APPROVAL -> AgentToolTraceView.Status.AWAITING_APPROVAL;
            case EXECUTING -> AgentToolTraceView.Status.EXECUTING;
            case RETRYING -> AgentToolTraceView.Status.RETRYING;
            case DISPATCHED_BACKGROUND -> AgentToolTraceView.Status.DISPATCHED_BACKGROUND;
            case COMPLETED -> AgentToolTraceView.Status.COMPLETED;
            case FAILED -> AgentToolTraceView.Status.FAILED;
            case CANCELLED -> AgentToolTraceView.Status.CANCELLED;
        };
    }

    @NonNull
    private static AgentToolCategory mapToolCategory(@NonNull ToolCategory category) {
        return switch (category) {
            case COGNITION_MEMORY -> AgentToolCategory.COGNITION_MEMORY;
            case MEDIA_PERCEPTION -> AgentToolCategory.MEDIA_PERCEPTION;
            case ENDPOINT_TELEMETRY -> AgentToolCategory.ENDPOINT_TELEMETRY;
            case ENDPOINT_CONTROL -> AgentToolCategory.ENDPOINT_CONTROL;
            case PERSONAL_DATA -> AgentToolCategory.PERSONAL_DATA;
            case EXTERNAL_SERVICE -> AgentToolCategory.EXTERNAL_SERVICE;
            case AGENT_ORCHESTRATION -> AgentToolCategory.AGENT_ORCHESTRATION;
        };
    }

    @NonNull
    private static AgentDualBrainView.TaskPhase mapSlowBrainPhase(@NonNull SlowBrainTaskStatus status) {
        return switch (status) {
            case QUEUED -> AgentDualBrainView.TaskPhase.QUEUED;
            case RETRIEVING_MEMORY -> AgentDualBrainView.TaskPhase.RETRIEVING_MEMORY;
            case REASONING -> AgentDualBrainView.TaskPhase.REASONING;
            case EXECUTING_TOOL -> AgentDualBrainView.TaskPhase.EXECUTING_TOOL;
            case AWAITING_APPROVAL -> AgentDualBrainView.TaskPhase.AWAITING_APPROVAL;
            case SYNTHESIZING -> AgentDualBrainView.TaskPhase.SYNTHESIZING;
            case AWAITING_DELIVERY -> AgentDualBrainView.TaskPhase.AWAITING_DELIVERY;
            case DELIVERED -> AgentDualBrainView.TaskPhase.DELIVERED;
            case COMPLETED -> AgentDualBrainView.TaskPhase.COMPLETED;
            case FAILED -> AgentDualBrainView.TaskPhase.FAILED;
            case CANCELLED -> AgentDualBrainView.TaskPhase.CANCELLED;
        };
    }

    @NonNull
    public static AgentModelOption mapModelOption(@NonNull ModelCandidate candidate) {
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
    public static AgentDuplex toSdkDuplex(@NonNull VoiceDuplex duplex) {
        return duplex == VoiceDuplex.HALF_DUPLEX ? AgentDuplex.HALF_DUPLEX : AgentDuplex.FULL_DUPLEX;
    }

    @NonNull
    public static RealtimeSessionMode toSdkMode(@NonNull AgentRealtimeMode mode) {
        return switch (mode) {
            case TOUCH_TO_TALK -> RealtimeSessionMode.TOUCH_TO_TALK;
            case AMBIENT_COMPANION -> RealtimeSessionMode.AMBIENT_COMPANION;
            case SINGLE_TURN_QA -> RealtimeSessionMode.SINGLE_TURN_QA;
            case INTERACTIVE_CALL -> RealtimeSessionMode.INTERACTIVE_CALL;
        };
    }

    @NonNull
    private static AgentRealtimeMode mapMode(@NonNull RealtimeSessionMode mode) {
        return switch (mode) {
            case TOUCH_TO_TALK -> AgentRealtimeMode.TOUCH_TO_TALK;
            case INTERACTIVE_CALL -> AgentRealtimeMode.INTERACTIVE_CALL;
            case SINGLE_TURN_QA -> AgentRealtimeMode.SINGLE_TURN_QA;
            case AMBIENT_COMPANION -> AgentRealtimeMode.AMBIENT_COMPANION;
        };
    }

    private static boolean matchesLastTurnOfRole(
            @NonNull List<AgentTurnView> turns,
            @NonNull AiRole targetRole,
            @NonNull String trimmedCandidate) {
        for (int i = turns.size() - 1; i >= 0; i--) {
            AgentTurnView t = turns.get(i);
            if (t.role() == targetRole) {
                return t.text().trim().equals(trimmedCandidate);
            }
        }
        return false;
    }

    @NonNull
    private static String formatToolSummary(@NonNull List<ContentPart> parts) {
        StringBuilder sb = new StringBuilder();
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.ToolOutput to) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(to.resultJson());
            } else if (part instanceof ContentPart.ToolInvocation ti) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(ti.toolName());
            }
        }
        return sb.toString();
    }

    /** 完整映射全部结构化 {@link AgentError.Kind}，避免不同错误塌缩为 UNKNOWN。 */
    @NonNull
    public static AiFailureKind mapFailureKind(@NonNull AgentError.Kind kind) {
        return switch (kind) {
            case NETWORK_OFFLINE, TRANSPORT_DROPPED -> AiFailureKind.NETWORK;
            case RATE_LIMITED -> AiFailureKind.RATE_LIMITED;
            case UPSTREAM_UNAVAILABLE -> AiFailureKind.SERVER;
            case AUTH_INVALID -> AiFailureKind.AUTHENTICATION;
            case MODEL_NOT_CONFIGURED -> AiFailureKind.VOICE_NOT_CONFIGURED;
            case MODEL_INCOMPATIBLE -> AiFailureKind.UNSUPPORTED_CAPABILITY;
            case STORAGE_CORRUPT -> AiFailureKind.STORAGE;
            case AUDIO_FOCUS_LOST -> AiFailureKind.CANCELLED;
            case CONTEXT_LENGTH -> AiFailureKind.CONTEXT_LENGTH;
            case TURN_REJECTED -> AiFailureKind.BAD_REQUEST;
            case TOOL_FAILED -> AiFailureKind.PROTOCOL;
            case TOOL_TIMEOUT -> AiFailureKind.TIMEOUT;
            case GUARDRAIL_BLOCKED -> AiFailureKind.CONTENT_FILTERED;
            case BUDGET_EXCEEDED -> AiFailureKind.QUOTA;
            case LOOP_DETECTED -> AiFailureKind.OVERLOADED;
            case INTERNAL -> AiFailureKind.UNKNOWN;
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
