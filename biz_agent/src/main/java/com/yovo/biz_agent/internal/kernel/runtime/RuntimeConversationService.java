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
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.run.ReasoningConfig;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.spi.AgentPlugin;

import java.util.ArrayList;
import java.util.List;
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
    private final ModelPoolPort modelPool;
    private final SessionStore sessionStore;
    private final MemoryService memoryService;
    @Nullable
    private final SleepTimeConsolidator sleepTimeConsolidator;
    private final RunCoordinator runCoordinator;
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

    RuntimeConversationService(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull SessionStore sessionStore,
            @NonNull MemoryService memoryService,
            @Nullable SleepTimeConsolidator sleepTimeConsolidator,
            @NonNull RunCoordinator runCoordinator,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Host host) {
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.sleepTimeConsolidator = sleepTimeConsolidator;
        this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator");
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

    void refreshHistorySync() {
        this.sessionHistory = sessionStore.listSummaries();
    }

    @NonNull
    String resolveDefaultTextAgentId() {
        AgentPlugin found = agentRegistry.findByCapability("text_chat");
        if (found != null) {
            return found.spec().descriptor().id();
        }
        AgentPlugin pa = agentRegistry.findByCapability("personal_agent");
        return pa != null ? pa.spec().descriptor().id() : "agent.yobot";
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
            if (modelOverride != null) {
                modelPool.setPerAgentBinding(agentId, modelOverride);
            }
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
            textSnapshot = toTextSnapshot(
                    new AgentSessionRecord(record.sessionId(), agentId, record.title(),
                            optimistic, record.metadata(), record.createdAtMs(), now, record.pinned()),
                    AgentTurnState.THINKING,
                    "",
                    null);
            host.onStateChanged();

            if (memoryService instanceof DefaultMemoryService defaultMem) {
                defaultMem.recordActivity();
            }
            RunRequest runRequest = new RunRequest(
                    sessionId, agentId, userMsg, RunBudget.DEFAULT, ReasoningConfig.DISABLED, null, null);
            runCoordinator.submitRun(runRequest, SessionLaneQueue.LanePolicy.FOLLOWUP);
        });
    }

    @Override
    public void stopGeneration(@NonNull String sessionId) {
        actorExecutor.execute(() -> {
            runCoordinator.cancelSession(sessionId, "Stopped by user");
            if (sessionId.equals(activeTextSessionId)) {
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
            sessionStore.delete(sessionId);
            if (sessionId.equals(activeTextSessionId)) {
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
                sessionStore.delete(s.sessionId());
            }
            String freshId = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            AgentSessionRecord fresh = AgentSessionRecord.empty(freshId, defaultAgentId, clock.nowMs());
            sessionStore.save(fresh);
            activeTextSessionId = freshId;
            textSnapshot = toTextSnapshot(fresh, AgentTurnState.IDLE, null, null);
            sessionHistory = sessionStore.listSummaries();
            host.onStateChanged();
        });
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
            if (event instanceof RunEvent.TextDelta td) {
                if (!td.sessionId().equals(activeTextSessionId)) {
                    return;
                }
                AgentSessionSnapshot cur = textSnapshot;
                if (cur != null) {
                    String nextLive = (cur.liveAssistantText() != null ? cur.liveAssistantText() : "") + td.delta();
                    textSnapshot = new AgentSessionSnapshot(
                            cur.sessionId(), cur.activeAgentId(), cur.archetype(), cur.channel(),
                            cur.mode(), cur.sessionPhase(), cur.transportState(), AgentTurnState.SPEAKING,
                            cur.audioGate(), cur.activeModelLabel(), cur.activeModelRef(), cur.duplex(),
                            cur.muted(), cur.mediaPerception(), false, 0f, cur.liveUserText(), nextLive,
                            cur.messages(), cur.pendingApproval(), null, cur.startedAtMs(), clock.nowMs(),
                            cur.activeToolName(), null);
                    host.onStateChanged();
                }
            } else if (event instanceof RunEvent.RunCompleted rc) {
                RunResult res = rc.result();
                if (rc.sessionId().equals(activeTextSessionId)) {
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
                host.onPublishEvent(TopicId.TOOL, ar.sessionId(), null, ar.approvals());
                host.onStateChanged();
            }
        });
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
        textSnapshot = toTextSnapshot(updated, AgentTurnState.IDLE, null, null);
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
        return agentRegistry.findByCapability("personal_agent");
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
                AgentDuplex.HALF_DUPLEX,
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
                null,
                null);
    }

    @NonNull
    private static String newMessageId() {
        return "msg_" + UUID.randomUUID().toString().replace("-", "");
    }
}
