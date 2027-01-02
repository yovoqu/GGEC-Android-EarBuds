package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.core.SessionLaneQueue;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.SleepTimeConsolidator;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.ReasoningConfig;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.MediaTransferState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AgentPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * 文本对话会话状态机与 {@link ConversationApi} 协作者：
 * <ul>
 *   <li>独占持有 {@code textSnapshot}、{@code sessionHistory} 与 {@code activeTextSessionId}（仅在 {@code actorExecutor} 访问）；</li>
 *   <li>全部文本回合 100% 路由至 {@link RunCoordinator} + {@link SessionLaneQueue}；</li>
 *   <li>在 {@link #onCoreRunEvent(RunEvent)} 中统一同步快照、历史索引、情景记忆与 Sleep-Time 巩固节拍。</li>
 * </ul>
 */
final class RuntimeConversationService implements ConversationApi {

    private static final String TAG = "RuntimeConversationService";

    interface Host {
        void onStateChanged();

        void onPublishEvent(
                @NonNull TopicId topic,
                @Nullable String sessionId,
                @Nullable String sourceAgentId,
                @NonNull Object payload);
    }

    private final AgentRegistry agentRegistry;
    private final SessionStore sessionStore;
    private final MemoryService memoryService;
    @Nullable
    private final SleepTimeConsolidator sleepTimeConsolidator;
    private final RunCoordinator runCoordinator;
    @Nullable
    private final ToolPort toolPort;
    @Nullable
    private final ContextPort contextPort;
    @Nullable
    private final SkillPort skillPort;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Host host;

    // 仅 actorExecutor 单线程访问
    @Nullable
    private AgentSessionSnapshot textSnapshot;
    @Nullable
    private String activeTextSessionId;
    private List<AgentSessionSummary> sessionHistory = List.of();
    private final Map<String, ActiveToolExecution> activeTextTools = new LinkedHashMap<>();
    private final StringBuilder liveReasoningBuffer = new StringBuilder();
    @Nullable
    private PendingApproval activeTextPendingApproval;
    private volatile boolean textTurnActive;

    RuntimeConversationService(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull SessionStore sessionStore,
            @NonNull MemoryService memoryService,
            @Nullable SleepTimeConsolidator sleepTimeConsolidator,
            @NonNull RunCoordinator runCoordinator,
            @Nullable ToolPort toolPort,
            @Nullable ContextPort contextPort,
            @Nullable SkillPort skillPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Host host) {
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        Objects.requireNonNull(modelPool, "modelPool");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.sleepTimeConsolidator = sleepTimeConsolidator;
        this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator");
        this.toolPort = toolPort;
        this.contextPort = contextPort;
        this.skillPort = skillPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.host = Objects.requireNonNull(host, "host");
    }

    @Nullable
    AgentSessionSnapshot textSnapshot() {
        return textSnapshot;
    }

    @NonNull
    List<AgentSessionSummary> sessionHistory() {
        return sessionHistory;
    }

    /** 线程安全只读判断当前是否存在活跃文本推理回合（供主动性仲裁器零锁查询）。 */
    boolean isTextTurnActive() {
        return textTurnActive;
    }

    void refreshHistorySync() {
        this.sessionHistory = sessionStore.listSummaries();
    }

    @NonNull
    String resolveDefaultTextAgentId() {
        AgentPlugin found = agentRegistry.findByCapability(AgentCapabilities.TEXT_CHAT);
        if (found != null) {
            return found.spec().descriptor().id();
        }
        AgentPlugin pa = agentRegistry.findByCapability(AgentCapabilities.PERSONAL_AGENT);
        if (pa != null) {
            return pa.spec().descriptor().id();
        }
        List<AgentDescriptor> registered = agentRegistry.listAll();
        return registered.isEmpty() ? "" : registered.get(0).id();
    }

    @Override
    @NonNull
    public String create(@NonNull String agentId) {
        String id = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        actorExecutor.execute(() -> {
            long now = clock.nowMs();
            AgentSessionRecord record = AgentSessionRecord.empty(id, agentId, now);
            sessionStore.save(record);
            activeTextSessionId = id;
            textSnapshot = toTextSnapshot(record, AgentTurnState.IDLE, null, null);
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
        return id;
    }

    @Override
    public void openOrLoad(@NonNull String sessionId, @NonNull String defaultAgentId) {
        actorExecutor.execute(() -> {
            AgentSessionRecord record = loadOrCreateSession(sessionId, defaultAgentId);
            activeTextSessionId = sessionId;
            textSnapshot = toTextSnapshot(record, AgentTurnState.IDLE, null, null);
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    @Override
    public void sendUserMessage(
            @NonNull String sessionId,
            @NonNull List<ContentPart> parts,
            @Nullable ModelRef modelOverride) {
        actorExecutor.execute(() -> {
            AgentPlugin plugin = resolveTextPluginForSession(sessionId);
            if (plugin == null) {
                logger.w(TAG, "No text chat agent registered for session=" + sessionId);
                return;
            }
            String agentId = plugin.spec().descriptor().id();
            AgentSessionRecord record = loadOrCreateSession(sessionId, agentId);
            activeTextSessionId = sessionId;
            long now = clock.nowMs();
            AgentMessage userMsg = new AgentMessage(
                    newMessageId(),
                    AgentMessage.Role.USER,
                    parts,
                    AgentMessage.Status.COMPLETE,
                    null,
                    null,
                    AgentUsage.EMPTY,
                    null,
                    null,
                    now,
                    now);
            List<AgentMessage> optimistic = new ArrayList<>(record.messages());
            optimistic.add(userMsg);
            textTurnActive = true;
            textSnapshot = toTextSnapshot(
                    new AgentSessionRecord(record.sessionId(), agentId, record.title(),
                            optimistic, record.metadata(), record.createdAtMs(), now, record.pinned()),
                    AgentTurnState.THINKING,
                    "",
                    null);
            host.onStateChanged();

            if (sleepTimeConsolidator != null) {
                sleepTimeConsolidator.onUserActivityResumed();
            }
            RunRequest runRequest = new RunRequest(
                    sessionId, agentId, userMsg, RunBudget.DEFAULT, ReasoningConfig.DISABLED, null, null)
                    .withModelOverride(modelOverride);
            runCoordinator.submitRun(runRequest, SessionLaneQueue.LanePolicy.FOLLOWUP);
        });
    }

    @Override
    public void stopGeneration(@NonNull String sessionId) {
        actorExecutor.execute(() -> {
            runCoordinator.cancelSession(sessionId, "Stopped by user");
            if (sessionId.equals(activeTextSessionId)) {
                textTurnActive = false;
                AgentSessionRecord record = sessionStore.load(sessionId);
                if (record != null) {
                    textSnapshot = toTextSnapshot(record, AgentTurnState.IDLE, null, null);
                    host.onStateChanged();
                }
            }
        });
    }

    @Override
    public void regenerateLastTurn(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
        actorExecutor.execute(() -> {
            AgentSessionRecord record = sessionStore.load(sessionId);
            if (record == null || record.messages().isEmpty()) {
                return;
            }
            List<AgentMessage> trimmed = new ArrayList<>(record.messages());
            while (!trimmed.isEmpty() && trimmed.get(trimmed.size() - 1).role() != AgentMessage.Role.USER) {
                trimmed.remove(trimmed.size() - 1);
            }
            if (trimmed.isEmpty()) {
                return;
            }
            AgentMessage lastUser = trimmed.remove(trimmed.size() - 1);
            long now = clock.nowMs();
            sessionStore.save(new AgentSessionRecord(
                    record.sessionId(), record.primaryAgentId(), record.title(),
                    trimmed, record.metadata(), record.createdAtMs(), now, record.pinned()));
            sendUserMessage(sessionId, lastUser.parts(), modelOverride);
        });
    }

    @Override
    public void continueGeneration(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
        sendUserMessage(sessionId, List.of(new ContentPart.Text("Continue from where you left off.")), modelOverride);
    }

    @Override
    public void editAndBranch(
            @NonNull String sessionId,
            @NonNull String userMessageId,
            @NonNull List<ContentPart> newParts,
            @Nullable ModelRef modelOverride) {
        actorExecutor.execute(() -> {
            AgentSessionRecord record = sessionStore.load(sessionId);
            if (record == null) {
                return;
            }
            int cutIdx = -1;
            List<AgentMessage> messages = record.messages();
            for (int i = 0; i < messages.size(); i++) {
                if (userMessageId.equals(messages.get(i).id())) {
                    cutIdx = i;
                    break;
                }
            }
            if (cutIdx < 0) {
                return;
            }
            List<AgentMessage> prefix = new ArrayList<>(messages.subList(0, cutIdx));
            long now = clock.nowMs();
            sessionStore.save(new AgentSessionRecord(
                    record.sessionId(), record.primaryAgentId(), record.title(),
                    prefix, record.metadata(), record.createdAtMs(), now, record.pinned()));
            sendUserMessage(sessionId, newParts, modelOverride);
        });
    }

    @Override
    public void deleteMessage(@NonNull String sessionId, @NonNull String messageId) {
        actorExecutor.execute(() -> {
            AgentSessionRecord record = sessionStore.load(sessionId);
            if (record == null) {
                return;
            }
            List<AgentMessage> next = new ArrayList<>();
            for (AgentMessage m : record.messages()) {
                if (!messageId.equals(m.id())) {
                    next.add(m);
                }
            }
            AgentSessionRecord updated = new AgentSessionRecord(
                    record.sessionId(), record.primaryAgentId(), record.title(),
                    next, record.metadata(), record.createdAtMs(), clock.nowMs(), record.pinned());
            sessionStore.save(updated);
            if (sessionId.equals(activeTextSessionId)) {
                textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
            }
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    @Override
    public void rename(@NonNull String sessionId, @NonNull String newTitle) {
        actorExecutor.execute(() -> {
            AgentSessionRecord record = sessionStore.load(sessionId);
            if (record == null) {
                return;
            }
            AgentSessionRecord updated = new AgentSessionRecord(
                    record.sessionId(), record.primaryAgentId(), newTitle,
                    record.messages(), record.metadata(), record.createdAtMs(), clock.nowMs(), record.pinned());
            sessionStore.save(updated);
            if (sessionId.equals(activeTextSessionId)) {
                textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
            }
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    @Override
    public void delete(@NonNull String sessionId) {
        actorExecutor.execute(() -> {
            runCoordinator.cancelSession(sessionId, "Session deleted");
            cleanupSessionResources(sessionId);
            sessionStore.delete(sessionId);
            if (sessionId.equals(activeTextSessionId)) {
                textTurnActive = false;
                activeTextSessionId = null;
                textSnapshot = null;
            }
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    @Override
    public void clearAll(@NonNull String defaultAgentId) {
        actorExecutor.execute(() -> {
            for (AgentSessionSummary s : sessionStore.listSummaries()) {
                runCoordinator.cancelSession(s.sessionId(), "All sessions cleared");
                cleanupSessionResources(s.sessionId());
                sessionStore.delete(s.sessionId());
            }
            String freshId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            AgentSessionRecord fresh = AgentSessionRecord.empty(freshId, defaultAgentId, clock.nowMs());
            sessionStore.save(fresh);
            activeTextSessionId = freshId;
            textTurnActive = false;
            textSnapshot = toTextSnapshot(fresh, AgentTurnState.IDLE, null, null);
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    private void cleanupSessionResources(@NonNull String sessionId) {
        if (contextPort != null) {
            contextPort.clearSession(sessionId);
        }
        if (skillPort != null) {
            skillPort.clearSession(sessionId);
        }
        if (toolPort != null) {
            toolPort.clearSessionPolicies(sessionId);
        }
    }

    @Override
    public void refreshHistory() {
        actorExecutor.execute(() -> {
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
    }

    void onCoreRunEvent(@NonNull RunEvent event) {
        actorExecutor.execute(() -> {
            if (event instanceof RunEvent.StateChanged sc) {
                if (!sc.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                if (sc.currentState() == AgentRunState.COMPLETED) {
                    // 等待紧随其后的 RunCompleted 原子刷新已持久化消息与 IDLE 状态，避免 UI 观测到“已 IDLE 但缺回复”的撕裂快照
                    return;
                }
                TurnActivityStage nextStage = mapRunStateToStage(sc.currentState());
                AgentTurnState nextTurn = sc.currentState() == AgentRunState.FAILED
                        || sc.currentState() == AgentRunState.CANCELLED
                        ? AgentTurnState.IDLE : AgentTurnState.THINKING;
                textTurnActive = nextTurn != AgentTurnState.IDLE;
                if (sc.currentState() != AgentRunState.AWAITING_APPROVAL) {
                    activeTextPendingApproval = null;
                }
                if (sc.currentState() == AgentRunState.PREPARING) {
                    activeTextTools.clear();
                    liveReasoningBuffer.setLength(0);
                }
                if (sc.currentState() == AgentRunState.REASONING) {
                    // 多轮工具调用中，上一轮的 assistant(tool_calls) 与 tool_result（含工具卡片与图片附件）
                    // 在进入下一轮 REASONING 前已原子落盘，立刻重载使 UI 实时呈现已完成工具结果。
                    reloadPersistedMessagesIntoSnapshot(sc.sessionId(), true);
                }
                updateActiveTextActivity(nextTurn, nextStage, sc.reason(), null);
            } else if (event instanceof RunEvent.ReasoningDelta rd) {
                if (!rd.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                liveReasoningBuffer.append(rd.delta());
                updateActiveTextActivity(AgentTurnState.THINKING, TurnActivityStage.REASONING_DEEP, null, null);
            } else if (event instanceof RunEvent.ToolBatchStarted tb) {
                if (!tb.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                long now = clock.nowMs();
                AgentPlugin plugin = agentRegistry.find(tb.agentId());
                List<ToolSpec> visible = (toolPort != null && plugin != null)
                        ? toolPort.listVisibleTools(plugin.spec().toolPolicy(), plugin.spec().privateTools(), null)
                        : List.of();
                for (ToolCallRequest call : tb.calls()) {
                    ToolSpec spec = findToolSpec(visible, call.toolName());
                    activeTextTools.put(call.callId(), new ActiveToolExecution(
                            call.callId(),
                            call.toolName(),
                            spec != null ? spec.category() : ToolCategory.EXTERNAL_SERVICE,
                            spec != null ? spec.executionClass() : ToolExecutionClass.INTERACTIVE_TURN,
                            spec != null ? spec.origin() : ToolOrigin.BUILTIN_CORE,
                            ToolInvocationState.EXECUTING,
                            spec == null || spec.annotations().readOnly(),
                            spec != null && spec.asyncBackground(),
                            null,
                            0,
                            now));
                }
                updateActiveTextActivity(AgentTurnState.THINKING, TurnActivityStage.EXECUTING_TOOL, null, null);
            } else if (event instanceof RunEvent.ToolCallFinished tf) {
                if (!tf.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                activeTextTools.remove(tf.output().callId());
                reloadPersistedMessagesIntoSnapshot(tf.sessionId(), false);
                TurnActivityStage stage = activeTextTools.isEmpty()
                        ? TurnActivityStage.THINKING_FAST
                        : TurnActivityStage.EXECUTING_TOOL;
                updateActiveTextActivity(AgentTurnState.THINKING, stage, null, null);
            } else if (event instanceof RunEvent.DelegationStarted ds) {
                if (!ds.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                updateActiveTextActivity(AgentTurnState.THINKING, TurnActivityStage.DELEGATING, ds.brief(), null);
            } else if (event instanceof RunEvent.HandoffOccurred ho) {
                if (!ho.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                updateActiveTextActivity(AgentTurnState.THINKING, TurnActivityStage.HANDING_OFF, ho.summary(), null);
            } else if (event instanceof RunEvent.TextDelta td) {
                if (!td.sessionId().equals(activeTextSessionId) || textSnapshot == null) {
                    return;
                }
                String nextLive = (textSnapshot.liveAssistantText() != null ? textSnapshot.liveAssistantText() : "")
                        + td.delta();
                updateActiveTextActivity(AgentTurnState.THINKING, TurnActivityStage.STREAMING_TEXT, null, nextLive);
            } else if (event instanceof RunEvent.RunCompleted rc) {
                RunResult res = rc.result();
                if (rc.sessionId().equals(activeTextSessionId)) {
                    textTurnActive = false;
                    activeTextTools.clear();
                    liveReasoningBuffer.setLength(0);
                    activeTextPendingApproval = null;
                    AgentSessionRecord loaded = sessionStore.load(rc.sessionId());
                    if (loaded != null) {
                        textSnapshot = toTextSnapshot(loaded, AgentTurnState.IDLE, null, res.error());
                    }
                    sessionHistory = sessionStore.listSummaries();
                    host.onStateChanged();
                }
                if (memoryService.isEnabled() && res.finalAssistantMessage() != null) {
                    String text = res.finalAssistantMessage().plainText();
                    if (!text.isBlank()) {
                        memoryService.recordEpisode(new MemoryEpisode(
                                "ep_run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                rc.sessionId(),
                                res.finalAgentId(),
                                Modality.TEXT,
                                "assistant",
                                text,
                                0.55,
                                false,
                                clock.nowMs()));
                    }
                }
                if (memoryService instanceof DefaultMemoryService defaultMem) {
                    defaultMem.recordActivity();
                } else if (sleepTimeConsolidator != null) {
                    sleepTimeConsolidator.onActivityRecorded();
                }
            } else if (event instanceof RunEvent.ApprovalRequested ar) {
                if (ar.sessionId().equals(activeTextSessionId) && textSnapshot != null && !ar.approvals().isEmpty()) {
                    activeTextPendingApproval = ar.approvals().get(0);
                    for (PendingApproval approval : ar.approvals()) {
                        ActiveToolExecution existing = activeTextTools.get(approval.callId());
                        if (existing != null) {
                            activeTextTools.put(approval.callId(),
                                    existing.withState(ToolInvocationState.AWAITING_HUMAN, null));
                        }
                    }
                    updateActiveTextActivity(
                            AgentTurnState.THINKING, TurnActivityStage.AWAITING_APPROVAL,
                            activeTextPendingApproval.toolName(), null);
                }
                host.onPublishEvent(TopicId.TOOL, ar.sessionId(), null, ar.approvals());
                host.onStateChanged();
            }
        });
    }

    /** 当无活跃实时语音通道时，将 System 2 异步推理洞见平滑写入活跃文本会话。 */
    boolean appendSystem2Insight(@NonNull String taskId, @NonNull String source, @NonNull String summary) {
        if (activeTextSessionId == null || summary.isBlank()) {
            return false;
        }
        AgentSessionRecord existing = sessionStore.load(activeTextSessionId);
        if (existing == null) {
            return false;
        }
        long now = clock.nowMs();
        AgentMessage insightMsg = new AgentMessage(
                "s2_msg_" + taskId,
                AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.Text(summary.trim())),
                AgentMessage.Status.COMPLETE,
                existing.primaryAgentId(),
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                now,
                now,
                AgentMessage.MessageOrigin.SYSTEM2_INSIGHT);
        List<AgentMessage> merged = new ArrayList<>(existing.messages());
        merged.add(insightMsg);
        AgentSessionRecord updated = new AgentSessionRecord(
                existing.sessionId(), existing.primaryAgentId(), existing.title(),
                merged, existing.metadata(), existing.createdAtMs(), now, existing.pinned());
        sessionStore.save(updated);
        if (!textTurnActive) {
            textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
        } else if (textSnapshot != null && updated.sessionId().equals(textSnapshot.sessionId())) {
            reloadPersistedMessagesIntoSnapshot(updated.sessionId(), false);
        }
        sessionHistory = sessionStore.listSummaries();
        host.onStateChanged();
        return true;
    }

    /**
     * 将门控放行且经文案编排的主动陪伴提醒作为结构化 {@link AgentMessage.Role#ASSISTANT} 卡片写入活跃文本会话
     * （绝不伪造 {@code Role.USER} 气泡；仅在 {@code actorExecutor} 调用）。
     */
    boolean recordProactiveCard(@NonNull ProactiveDeliveryEvent event) {
        Objects.requireNonNull(event, "event");
        String text = event.composedMessage().trim();
        if (text.isEmpty()) {
            return false;
        }
        String targetSessionId = activeTextSessionId;
        String defaultAgentId = resolveDefaultTextAgentId();
        if (targetSessionId == null) {
            List<AgentSessionSummary> summaries = sessionStore.listSummaries();
            if (!summaries.isEmpty()) {
                targetSessionId = summaries.get(0).sessionId();
            } else if (!defaultAgentId.isEmpty()) {
                targetSessionId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            } else {
                return false;
            }
        }
        AgentSessionRecord existing = loadOrCreateSession(targetSessionId, defaultAgentId);
        long now = event.createdAtMs() > 0L ? event.createdAtMs() : clock.nowMs();
        List<ContentPart> parts = new ArrayList<>(2);
        parts.add(new ContentPart.Text(text));
        byte[] imgBytes = event.triggerImageBytes();
        String imgMime = event.triggerImageMimeType();
        if (imgBytes != null && imgBytes.length > 0 && imgMime != null && !imgMime.isBlank()) {
            parts.add(new ContentPart.Image(imgBytes, imgMime, now));
        }
        AgentMessage proactiveMsg = new AgentMessage(
                "pro_msg_" + event.eventId(),
                AgentMessage.Role.ASSISTANT,
                parts,
                AgentMessage.Status.COMPLETE,
                existing.primaryAgentId(),
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                now,
                now,
                AgentMessage.MessageOrigin.PROACTIVE_COMPANION);
        List<AgentMessage> merged = new ArrayList<>(existing.messages());
        merged.add(proactiveMsg);
        AgentSessionRecord updated = new AgentSessionRecord(
                existing.sessionId(), existing.primaryAgentId(), existing.title(),
                merged, existing.metadata(), existing.createdAtMs(), now, existing.pinned());
        sessionStore.save(updated);
        activeTextSessionId = updated.sessionId();
        if (!textTurnActive) {
            textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
        } else if (textSnapshot != null && updated.sessionId().equals(textSnapshot.sessionId())) {
            reloadPersistedMessagesIntoSnapshot(updated.sessionId(), false);
        }
        sessionHistory = sessionStore.listSummaries();
        host.onStateChanged();
        return true;
    }

    private void reloadPersistedMessagesIntoSnapshot(@NonNull String sessionId, boolean clearLiveAssistantOnGrowth) {
        AgentSessionSnapshot cur = textSnapshot;
        if (cur == null || !sessionId.equals(cur.sessionId())) {
            return;
        }
        AgentSessionRecord loaded = sessionStore.load(sessionId);
        if (loaded == null || loaded.messages().size() < cur.messages().size()) {
            return;
        }
        boolean grew = loaded.messages().size() > cur.messages().size();
        String nextLiveAssistant = (clearLiveAssistantOnGrowth && grew) ? null : cur.liveAssistantText();
        textSnapshot = new AgentSessionSnapshot(
                cur.sessionId(),
                cur.activeAgentId(),
                cur.archetype(),
                cur.channel(),
                cur.mode(),
                cur.sessionPhase(),
                cur.transportState(),
                cur.turnState(),
                cur.audioGate(),
                cur.activeModelLabel(),
                cur.activeModelRef(),
                cur.turnPolicy(),
                cur.muted(),
                cur.mediaPerception(),
                cur.userSpeaking(),
                cur.inputAudioLevel(),
                cur.liveUserText(),
                nextLiveAssistant,
                loaded.messages(),
                cur.pendingApproval(),
                cur.error(),
                cur.startedAtMs(),
                clock.nowMs(),
                cur.activity(),
                cur.resumptionHandle());
    }

    private void updateActiveTextActivity(
            @NonNull AgentTurnState turnState,
            @NonNull TurnActivityStage stage,
            @Nullable String detail,
            @Nullable String liveAssistantOverride) {
        AgentSessionSnapshot cur = textSnapshot;
        if (cur == null) {
            return;
        }
        long now = clock.nowMs();
        String reasoning = liveReasoningBuffer.length() > 0 ? liveReasoningBuffer.toString() : null;
        SessionActivitySnapshot activity = new SessionActivitySnapshot(
                stage,
                List.copyOf(activeTextTools.values()),
                MediaTransferState.IDLE,
                reasoning,
                detail,
                now);
        textSnapshot = new AgentSessionSnapshot(
                cur.sessionId(),
                cur.activeAgentId(),
                cur.archetype(),
                cur.channel(),
                cur.mode(),
                turnState == AgentTurnState.IDLE ? SessionPhase.STANDBY : SessionPhase.RUNNING,
                cur.transportState(),
                turnState,
                cur.audioGate(),
                cur.activeModelLabel(),
                cur.activeModelRef(),
                cur.turnPolicy(),
                cur.muted(),
                cur.mediaPerception(),
                false,
                0f,
                cur.liveUserText(),
                liveAssistantOverride != null ? liveAssistantOverride : cur.liveAssistantText(),
                cur.messages(),
                activeTextPendingApproval,
                null,
                cur.startedAtMs(),
                now,
                activity,
                null);
        host.onStateChanged();
    }

    @NonNull
    private static TurnActivityStage mapRunStateToStage(@NonNull AgentRunState state) {
        return switch (state) {
            case QUEUED, PREPARING -> TurnActivityStage.PREPARING_CONTEXT;
            case REASONING, RETRY_BACKOFF -> TurnActivityStage.REASONING_DEEP;
            case EXECUTING_TOOLS -> TurnActivityStage.EXECUTING_TOOL;
            case AWAITING_APPROVAL -> TurnActivityStage.AWAITING_APPROVAL;
            case DELEGATING -> TurnActivityStage.DELEGATING;
            case FINALIZING -> TurnActivityStage.STREAMING_TEXT;
            case PAUSED, COMPLETED, FAILED, CANCELLED -> TurnActivityStage.IDLE;
        };
    }

    @Nullable
    private static ToolSpec findToolSpec(@NonNull List<ToolSpec> specs, @NonNull String name) {
        for (ToolSpec spec : specs) {
            if (name.equals(spec.name())) {
                return spec;
            }
        }
        return null;
    }

    void appendExternalTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }
        String sid = activeTextSessionId != null
                ? activeTextSessionId
                : ("sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        AgentSessionRecord existing = loadOrCreateSession(sid, agentId);
        List<AgentMessage> merged = new ArrayList<>(existing.messages());
        merged.addAll(messages);
        AgentSessionRecord updated = new AgentSessionRecord(
                existing.sessionId(), existing.primaryAgentId(), existing.title(),
                merged, existing.metadata(), existing.createdAtMs(), clock.nowMs(), existing.pinned());
        sessionStore.save(updated);
        activeTextSessionId = sid;
        if (!textTurnActive) {
            textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
        } else if (textSnapshot != null && updated.sessionId().equals(textSnapshot.sessionId())) {
            reloadPersistedMessagesIntoSnapshot(updated.sessionId(), false);
        }
        sessionHistory = sessionStore.listSummaries();
        host.onStateChanged();
    }

    @NonNull
    List<AgentMessage> recentSeedMessages(int max) {
        AgentSessionSnapshot snap = this.textSnapshot;
        if (snap == null || snap.messages().isEmpty()) {
            return List.of();
        }
        List<AgentMessage> msgs = snap.messages();
        if (msgs.size() <= max) {
            return List.copyOf(msgs);
        }
        return List.copyOf(msgs.subList(msgs.size() - max, msgs.size()));
    }

    @NonNull
    private AgentSessionRecord loadOrCreateSession(@NonNull String sessionId, @NonNull String agentId) {
        AgentSessionRecord existing = sessionStore.load(sessionId);
        if (existing != null) {
            return existing;
        }
        AgentSessionRecord created = AgentSessionRecord.empty(sessionId, agentId, clock.nowMs());
        sessionStore.save(created);
        return created;
    }

    @Nullable
    private AgentPlugin resolveTextPluginForSession(@NonNull String sessionId) {
        AgentSessionRecord existing = sessionStore.load(sessionId);
        if (existing != null) {
            AgentPlugin found = agentRegistry.find(existing.primaryAgentId());
            if (found != null) {
                return found;
            }
        }
        AgentPlugin byCap = agentRegistry.findByCapability("text_chat");
        if (byCap != null) {
            return byCap;
        }
        AgentPlugin personal = agentRegistry.findByCapability("personal_agent");
        if (personal != null) {
            return personal;
        }
        List<AgentDescriptor> registered = agentRegistry.listAll();
        return registered.isEmpty() ? null : agentRegistry.find(registered.get(0).id());
    }

    @NonNull
    private AgentSessionSnapshot toTextSnapshot(
            @NonNull AgentSessionRecord record,
            @NonNull AgentTurnState turnState,
            @Nullable String liveAssistantText,
            @Nullable AgentError error) {
        long now = clock.nowMs();
        return new AgentSessionSnapshot(
                record.sessionId(),
                record.primaryAgentId(),
                AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT,
                RealtimeSessionMode.INTERACTIVE_CALL,
                turnState == AgentTurnState.IDLE ? SessionPhase.STANDBY : SessionPhase.RUNNING,
                TransportState.DISCONNECTED,
                turnState,
                AudioGateState.MUTED,
                null,
                null,
                AgentTurnPolicy.TURN_BY_TURN,
                false,
                MediaPerceptionSnapshot.EMPTY,
                false,
                0f,
                null,
                liveAssistantText,
                record.messages(),
                null,
                error,
                record.createdAtMs(),
                now,
                turnState == AgentTurnState.IDLE
                        ? SessionActivitySnapshot.IDLE
                        : SessionActivitySnapshot.ofStage(TurnActivityStage.PREPARING_CONTEXT, now),
                null);
    }

    @NonNull
    private static String newMessageId() {
        return "msg_" + UUID.randomUUID().toString().replace("-", "");
    }
}
