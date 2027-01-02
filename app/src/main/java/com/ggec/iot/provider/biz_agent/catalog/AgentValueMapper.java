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
import com.ggec.iot.domain.ai.agent.ToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiConversationSummary;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageFailure;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiUsage;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.provider.biz_agent.BotPresentationMapper;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯无状态值对象翻译器（{@code :biz_agent} 内核事实 -&gt; {@code :app} 领域视图）。
 * <ul>
 *   <li>严禁向 UI 透传原始英文异常 {@code error().detail()}，仅暴露结构化 {@link AiFailureKind}；</li>
 *   <li>完整映射 {@link AgentError.Kind} 全枚举至语义匹配的 {@link AiFailureKind}；</li>
 *   <li>文本对话支持 {@code TOOL} 角色与多模态图片附件投影。</li>
 * </ul>
 */
public final class AgentValueMapper {

    private static final String INLINE_IMAGE_URI_PREFIX = "inline://image/";
    private static final Pattern LABEL_BYTES_PATTERN = Pattern.compile("(\\d+)\\s+bytes");

    private AgentValueMapper() {
    }

    @NonNull
    public static AgentRealtimeSnapshot mapRealtimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        return mapRealtimeSnapshot(raw, null);
    }

    @NonNull
    public static AgentRealtimeSnapshot mapRealtimeSnapshot(
            @NonNull AgentRuntimeSnapshot raw,
            @Nullable List<AgentTurnView> cachedTurns) {
        AgentRealtimeView realtime = raw.activeRealtimeSession() != null
                ? mapRealtime(raw.activeRealtimeSession(), cachedTurns) : null;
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
        return mapRealtime(s, null);
    }

    @NonNull
    public static AgentRealtimeView mapRealtime(
            @NonNull AgentSessionSnapshot s,
            @Nullable List<AgentTurnView> cachedTurns) {
        List<AgentTurnView> turns = cachedTurns != null ? cachedTurns : mapRealtimeTurns(s);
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
                s.turnPolicy() == AgentTurnPolicy.TURN_BY_TURN
                        ? VoiceTurnPolicy.TURN_BY_TURN
                        : VoiceTurnPolicy.BARGE_IN,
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
    private static List<AgentTurnView> mapRealtimeTurns(@NonNull AgentSessionSnapshot s) {
        List<AgentTurnView> turns = new ArrayList<>(s.messages().size() + 2);
        for (AgentMessage m : s.messages()) {
            if (m.role() == AgentMessage.Role.TOOL) {
                AgentToolTraceView mappedTrace = mapToolExecution(m);
                AgentToolPresentation presentation = AgentToolPresentation.from(mappedTrace);
                if (presentation == null) {
                    continue;
                }
                boolean finalized = !mappedTrace.isActive();
                turns.add(new AgentTurnView(
                        m.id(), AiRole.TOOL, false, "", finalized, null, null, presentation,
                        mapMessageOrigin(m.origin())));
                continue;
            }
            if (m.role() != AgentMessage.Role.USER && m.role() != AgentMessage.Role.ASSISTANT) {
                continue;
            }
            byte[] img = null;
            String mime = null;
            for (ContentPart p : m.parts()) {
                if (p instanceof ContentPart.Image i && i.data().length > 0) {
                    img = i.data();
                    mime = i.mimeType();
                    break;
                }
            }
            String text = m.plainText().trim();
            if (text.isEmpty() && img == null) {
                continue;
            }
            AiRole role = m.role() == AgentMessage.Role.USER ? AiRole.USER : AiRole.ASSISTANT;
            turns.add(new AgentTurnView(
                    m.id(), role, role == AiRole.USER, text, true, img, mime, null,
                    mapMessageOrigin(m.origin())));
        }
        if (s.liveUserText() != null && !s.liveUserText().isBlank()) {
            String trimmedUser = s.liveUserText().trim();
            if (!matchesLastTurnOfRole(turns, AiRole.USER, trimmedUser)) {
                turns.add(new AgentTurnView(
                        "live_user", AiRole.USER, true, trimmedUser, false, null, null, null,
                        AiMessageOrigin.CONVERSATION));
            }
        }
        if (s.liveAssistantText() != null && !s.liveAssistantText().isBlank()) {
            String trimmedAssistant = s.liveAssistantText().trim();
            if (!matchesLastTurnOfRole(turns, AiRole.ASSISTANT, trimmedAssistant)) {
                turns.add(new AgentTurnView(
                        "live_assistant", AiRole.ASSISTANT, false, s.liveAssistantText(), false, null, null, null,
                        AiMessageOrigin.CONVERSATION));
            }
        }
        return List.copyOf(turns);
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
        List<AiMessage> messages = new ArrayList<>(raw.messages().size() + 2);
        Set<String> persistedToolCallIds = new HashSet<>();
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
            if (role == AiRole.TOOL) {
                AgentToolTraceView mappedTrace = mapToolExecution(m);
                AgentToolPresentation toolPresentation = AgentToolPresentation.from(mappedTrace);
                if (toolPresentation == null) {
                    continue;
                }
                persistedToolCallIds.add(mappedTrace.callId());
                AiMessageStatus status = switch (m.status()) {
                    case PENDING, STREAMING -> AiMessageStatus.STREAMING;
                    case STOPPED, INTERRUPTED -> AiMessageStatus.STOPPED;
                    case FAILED -> AiMessageStatus.ERROR;
                    case COMPLETE -> mappedTrace.isActive()
                            ? AiMessageStatus.STREAMING
                            : AiMessageStatus.COMPLETE;
                };
                long elapsed = Math.max(0L, m.updatedAtMs() - m.createdAtMs());
                messages.add(new AiMessage(
                        m.id(),
                        AiRole.TOOL,
                        "",
                        null,
                        status,
                        null,
                        mapFinishReason(m.finishReason()),
                        m.modelLabel(),
                        m.createdAtMs(),
                        elapsed,
                        null,
                        null,
                        null,
                        toolPresentation,
                        mapMessageOrigin(m.origin())));
                continue;
            }
            byte[] img = null;
            String mime = null;
            boolean hasToolInvocation = false;
            for (ContentPart part : m.parts()) {
                if (part instanceof ContentPart.ToolInvocation) {
                    hasToolInvocation = true;
                } else if (img == null && part instanceof ContentPart.Image image && image.data().length > 0) {
                    img = image.data();
                    mime = image.mimeType();
                }
            }
            String text = m.plainText();
            if (role == AiRole.ASSISTANT
                    && hasToolInvocation
                    && text.isBlank()
                    && img == null
                    && m.error() == null) {
                // 纯工具调用触发的中间助手消息无面向用户的正文或图片：跳过输出，
                // 避免在多轮工具之间插入空助手气泡、打断连续 TOOL 分组或触发 Notice.EMPTY。
                continue;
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
                    null,
                    mapMessageOrigin(m.origin())));
        }

        SessionActivitySnapshot activity = raw.activity();
        boolean turnActive = raw.turnState() == AgentTurnState.THINKING
                || raw.turnState() == AgentTurnState.SPEAKING
                || isActivityBusy(activity);
        if (turnActive) {
            for (ActiveToolExecution activeTool : activity.activeTools()) {
                if (persistedToolCallIds.contains(activeTool.callId())) {
                    continue;
                }
                AgentToolTraceView liveTrace = mapActiveToolExecution(activeTool, raw.updatedAtMs());
                long startedAt = activeTool.startedAtMs() > 0L ? activeTool.startedAtMs() : raw.updatedAtMs();
                long elapsed = liveTrace.metrics().durationMs();
                messages.add(new AiMessage(
                        "live_tool_" + activeTool.callId(),
                        AiRole.TOOL,
                        "",
                        null,
                        AiMessageStatus.STREAMING,
                        null,
                        AiFinishReason.STOP,
                        raw.activeModelLabel(),
                        startedAt,
                        elapsed,
                        null,
                        null,
                        null,
                        new AgentToolPresentation.WorkflowStep(liveTrace),
                        AiMessageOrigin.TOOL_EXECUTION));
            }

            String liveText = raw.liveAssistantText() != null ? raw.liveAssistantText() : "";
            String rawLiveReasoning = activity.liveReasoningText();
            String liveReasoning = (rawLiveReasoning != null && !rawLiveReasoning.isBlank())
                    ? rawLiveReasoning
                    : null;
            boolean hasLiveText = !liveText.isBlank();
            boolean hasLiveReasoning = liveReasoning != null;
            boolean hasActiveTools = !activity.activeTools().isEmpty() || hasActiveTailTool(messages);
            boolean shouldAppendLiveAssistant = hasLiveText
                    || hasLiveReasoning
                    || (raw.turnState() == AgentTurnState.THINKING && !hasActiveTools);
            if (shouldAppendLiveAssistant && !isDuplicateLiveAssistant(messages, liveText, liveReasoning)) {
                String liveModelLabel = raw.activeModelLabel() != null
                        ? raw.activeModelLabel()
                        : (activeModel != null ? activeModel.model().name() : null);
                messages.add(new AiMessage(
                        "live_assistant_" + raw.sessionId(),
                        AiRole.ASSISTANT,
                        liveText,
                        liveReasoning,
                        AiMessageStatus.STREAMING,
                        null,
                        AiFinishReason.STOP,
                        liveModelLabel,
                        raw.updatedAtMs(),
                        0L,
                        null,
                        null,
                        null,
                        null,
                        AiMessageOrigin.CONVERSATION));
            }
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
        boolean generating = turnActive
                || raw.messages().stream().anyMatch(m -> m.status() == AgentMessage.Status.STREAMING);
        AgentActivityView activityView = mapActivity(activity, raw.pendingApproval());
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

    /**
     * 跨实时语音流与文本对话流共用的单条工具消息映射器：
     * 统一提取 {@link ContentPart.ToolTrace}、全部 {@link ContentPart.Image} 与历史重载 {@link ContentPart.DataRef}
     * 媒体附件元信息；无 {@code ToolTrace} 的原始 JSON 噪声消息直接跳过返回 {@code null}。
     */
    @Nullable
    public static AgentToolTraceView mapToolExecution(@NonNull AgentMessage m) {
        ContentPart.ToolTrace rawTrace = null;
        List<ToolMediaAttachment> attachments = new ArrayList<>();
        int mediaIndex = 0;
        for (ContentPart part : m.parts()) {
            if (rawTrace == null && part instanceof ContentPart.ToolTrace tt) {
                rawTrace = tt;
            } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                String attachmentId = m.id() + ":img:" + mediaIndex++;
                attachments.add(new ToolMediaAttachment(
                        attachmentId,
                        img.mimeType(),
                        img.data(),
                        img.data().length,
                        img.capturedAtMs()));
            } else if (part instanceof ContentPart.DataRef ref && isImageDataRef(ref)) {
                String attachmentId = !ref.uri().isBlank()
                        ? ref.uri()
                        : (m.id() + ":ref:" + mediaIndex++);
                attachments.add(new ToolMediaAttachment(
                        attachmentId,
                        ref.mimeType().isBlank() ? "image/jpeg" : ref.mimeType(),
                        null,
                        parseDataRefSizeBytes(ref.label()),
                        parseDataRefTimestampMs(ref.uri(), m.createdAtMs())));
            }
        }
        if (rawTrace == null) {
            return null;
        }
        return mapToolTrace(rawTrace, attachments);
    }

    private static boolean isImageDataRef(@NonNull ContentPart.DataRef ref) {
        String mime = ref.mimeType().toLowerCase(Locale.ROOT);
        return mime.startsWith("image/") || ref.uri().startsWith(INLINE_IMAGE_URI_PREFIX);
    }

    private static long parseDataRefSizeBytes(@Nullable String label) {
        if (label == null || label.isBlank()) {
            return 0L;
        }
        Matcher matcher = LABEL_BYTES_PATTERN.matcher(label);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static long parseDataRefTimestampMs(@NonNull String uri, long fallbackMs) {
        if (uri.startsWith(INLINE_IMAGE_URI_PREFIX)) {
            String suffix = uri.substring(INLINE_IMAGE_URI_PREFIX.length()).trim();
            try {
                long parsed = Long.parseLong(suffix);
                if (parsed > 0L) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                return Math.max(0L, fallbackMs);
            }
        }
        return Math.max(0L, fallbackMs);
    }

    @NonNull
    public static AgentToolTraceView mapToolTrace(@NonNull ContentPart.ToolTrace trace) {
        return mapToolTrace(trace, List.of());
    }

    @NonNull
    public static AgentToolTraceView mapToolTrace(
            @NonNull ContentPart.ToolTrace trace,
            @NonNull List<ToolMediaAttachment> mediaAttachments) {
        AgentToolTraceView.Failure failure = null;
        if (trace.status() == ToolTraceStatus.FAILED || trace.failure() != null) {
            String rawCode = trace.failure() != null ? trace.failure().code() : null;
            failure = new AgentToolTraceView.Failure(mapToolFailureKind(rawCode, trace.status()), rawCode);
        }
        String rawSummary = trace.payload().summary();
        String safeSummary = (trace.status() == ToolTraceStatus.FAILED
                || trace.status() == ToolTraceStatus.CANCELLED
                || trace.failure() != null
                || rawSummary == null
                || rawSummary.isBlank())
                ? null
                : rawSummary.trim();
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
                        safeSummary),
                failure,
                new AgentToolTraceView.Metrics(
                        trace.metrics().startedAtMs(),
                        trace.metrics().durationMs(),
                        trace.metrics().retryCount()),
                mediaAttachments);
    }

    private static boolean isActivityBusy(@NonNull SessionActivitySnapshot activity) {
        return activity.hasActiveTools()
                || activity.stage().isProcessingStage()
                || activity.stage().isOutputStage()
                || activity.mediaTransfer().isActive()
                || (activity.liveReasoningText() != null && !activity.liveReasoningText().isBlank());
    }

    private static boolean hasActiveTailTool(@NonNull List<AiMessage> messages) {
        if (messages.isEmpty()) {
            return false;
        }
        AiMessage last = messages.get(messages.size() - 1);
        return last.role() == AiRole.TOOL
                && last.toolPresentation() instanceof AgentToolPresentation.WorkflowStep step
                && step.trace().isActive();
    }

    private static boolean isDuplicateLiveAssistant(
            @NonNull List<AiMessage> messages,
            @NonNull String liveText,
            @Nullable String liveReasoning) {
        if (messages.isEmpty()) {
            return false;
        }
        AiMessage last = messages.get(messages.size() - 1);
        if (last.role() != AiRole.ASSISTANT) {
            return false;
        }
        if (last.streaming()) {
            return true;
        }
        if (!liveText.isBlank() && last.text().trim().equals(liveText.trim())) {
            return true;
        }
        return liveText.isBlank()
                && liveReasoning != null
                && last.reasoning() != null
                && last.reasoning().trim().equals(liveReasoning.trim());
    }

    @NonNull
    private static AgentToolTraceView mapActiveToolExecution(
            @NonNull ActiveToolExecution activeTool,
            long snapshotUpdatedAtMs) {
        long startedAt = activeTool.startedAtMs();
        long elapsedMs = (startedAt > 0L && snapshotUpdatedAtMs >= startedAt)
                ? (snapshotUpdatedAtMs - startedAt)
                : 0L;
        String rawProgress = activeTool.progressMessage();
        String safeProgress = (rawProgress != null && !rawProgress.isBlank())
                ? rawProgress.trim()
                : null;
        return new AgentToolTraceView(
                activeTool.callId(),
                activeTool.toolName(),
                activeTool.toolName(),
                mapToolCategory(activeTool.category()),
                mapToolOrigin(activeTool.origin()),
                mapActiveToolStatus(activeTool.state()),
                new AgentToolTraceView.Payload("{}", null, safeProgress),
                null,
                new AgentToolTraceView.Metrics(startedAt, elapsedMs, activeTool.retryCount()),
                List.of());
    }

    @NonNull
    private static AgentToolTraceView.Status mapActiveToolStatus(@NonNull ToolInvocationState state) {
        return switch (state) {
            case AWAITING_HUMAN -> AgentToolTraceView.Status.AWAITING_APPROVAL;
            case RETRY_BACKOFF -> AgentToolTraceView.Status.RETRYING;
            case RECEIVED, VALIDATING, CIRCUIT_CHECK, HITL_EVAL -> AgentToolTraceView.Status.PREPARING;
            case EXECUTING, POST_PROCESSING -> AgentToolTraceView.Status.EXECUTING;
            case SUCCEEDED, SPILLED_SUCCESS -> AgentToolTraceView.Status.COMPLETED;
            case POLICY_DENIED, SCHEMA_ERROR, FAST_FAILED, HUMAN_REJECTED, EXEC_FAILED ->
                    AgentToolTraceView.Status.FAILED;
            case CANCELLED -> AgentToolTraceView.Status.CANCELLED;
        };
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
        String normalized = rawCode.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "CAMERA_COVERED" -> AgentToolTraceView.FailureKind.CAMERA_COVERED;
            case "NOT_CONNECTED", "DEVICE_NOT_CONNECTED", "NETWORK_OFFLINE" ->
                    AgentToolTraceView.FailureKind.DEVICE_DISCONNECTED;
            case "BUSY_MEETING_RECORD" -> AgentToolTraceView.FailureKind.DEVICE_BUSY_RECORDING;
            case "BUSY_AUDIO_SESSION" -> AgentToolTraceView.FailureKind.DEVICE_BUSY_AUDIO;
            case "TIMEOUT", "TOOL_TIMEOUT", "MCP_TIMEOUT", "WORKFLOW_TOOL_TIMEOUT", "HITL_TIMED_OUT" ->
                    AgentToolTraceView.FailureKind.TIMEOUT;
            case "TOOL_POLICY_DENIED", "POLICY_DENIED", "PERMISSION_DENIED",
                    "READ_ONLY_SANDBOX_DENIED", "GLOBAL_DISABLED",
                    "HUMAN_REJECTED", "HITL_REJECTED", "HITL_POLICY_DENIED",
                    "OUTPUT_GUARDRAIL_BLOCKED", "TOOL_GUARDRAIL_BLOCKED",
                    "TOOL_RISK_EXCEEDED", "ARTIFACT_ACCESS_DENIED" ->
                    AgentToolTraceView.FailureKind.PERMISSION_DENIED;
            case "TOOL_RATE_LIMITED", "TOOL_BULKHEAD_REJECTED", "TOOL_CIRCUIT_OPEN" ->
                    AgentToolTraceView.FailureKind.RATE_LIMITED;
            case "TOOL_CANCELLED" -> AgentToolTraceView.FailureKind.CANCELLED;
            case "UNSUPPORTED", "UNSUPPORTED_OPERATION", "UNSUPPORTED_SETTING",
                    "UNSUPPORTED_CAPABILITY", "REASONER_UNAVAILABLE" ->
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
    public static AgentTurnPolicy toSdkTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
        return turnPolicy == VoiceTurnPolicy.TURN_BY_TURN
                ? AgentTurnPolicy.TURN_BY_TURN
                : AgentTurnPolicy.BARGE_IN;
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
    public static AiMessageOrigin mapMessageOrigin(@Nullable AgentMessage.MessageOrigin origin) {
        if (origin == null) {
            return AiMessageOrigin.CONVERSATION;
        }
        return switch (origin) {
            case CONVERSATION -> AiMessageOrigin.CONVERSATION;
            case TOOL_EXECUTION -> AiMessageOrigin.TOOL_EXECUTION;
            case PROACTIVE_COMPANION -> AiMessageOrigin.PROACTIVE_COMPANION;
            case SYSTEM2_INSIGHT -> AiMessageOrigin.SYSTEM2_INSIGHT;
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
