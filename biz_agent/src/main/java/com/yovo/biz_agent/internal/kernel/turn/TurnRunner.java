package com.yovo.biz_agent.internal.kernel.turn;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.Guardrail;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * Turn 型 Agent 协调器（基于统一 {@link ContextPort}、{@link ToolPort}、{@link SkillPort} 与三层极简内核快照）。
 */
public final class TurnRunner {

    public interface SnapshotSink {
        void onTextSessionChanged(@NonNull AgentSessionSnapshot snapshot, boolean historyChanged);
    }

    @FunctionalInterface
    public interface ReasonerEscalationSink {
        @Nullable
        String escalate(
                @NonNull String sessionId,
                @NonNull String agentId,
                @NonNull String goal,
                @Nullable String extraContext,
                int urgency);
    }

    private final GuardrailChain guardrailChain;
    private final SessionStore sessionStore;
    private final MemoryService memoryService;
    @Nullable
    private final SkillPort skillPort;
    private final ContextPort contextPort;
    private final AgentClock clock;
    private final SnapshotSink sink;
    @Nullable
    private final ReasonerEscalationSink escalationSink;
    @Nullable
    private final Runnable onUserActivityResumed;
    private final TurnExecutionLoop executionLoop;

    private AgentPlugin activePlugin;
    private AgentSessionRecord record;
    private AgentTurnState turnState = AgentTurnState.IDLE;
    @Nullable
    private String activeModelLabel;
    @Nullable
    private ModelRef activeModelRef;
    @Nullable
    private AgentError lastError;

    public TurnRunner(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ContextPort contextPort,
            @Nullable SkillPort skillPort,
            @Nullable AgentRegistry agentRegistry,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull GuardrailChain guardrailChain,
            @NonNull SessionStore sessionStore,
            @NonNull MemoryService memoryService,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull SnapshotSink sink,
            @Nullable ReasonerEscalationSink escalationSink,
            @Nullable Runnable onUserActivityResumed) {
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.contextPort = Objects.requireNonNull(contextPort, "contextPort");
        this.skillPort = skillPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.escalationSink = escalationSink;
        this.onUserActivityResumed = onUserActivityResumed;
        Objects.requireNonNull(logger, "logger");
        this.executionLoop = new TurnExecutionLoop(
                modelRouter, modelPool, modelGateway, toolPort, contextPort,
                agentRegistry, hostPersona, guardrailChain, tracer, clock, actorExecutor,
                new TurnExecutionLoop.Host() {
                    @NonNull
                    @Override
                    public AgentSessionRecord currentRecord() {
                        return record;
                    }

                    @Override
                    public void replaceRecord(@NonNull AgentSessionRecord updated, boolean publishHistory) {
                        record = updated;
                        publish(publishHistory);
                    }

                    @Override
                    public void onModelSelected(@NonNull String modelLabel, @NonNull ModelRef modelRef) {
                        activeModelLabel = modelLabel;
                        activeModelRef = modelRef;
                        lastError = null;
                        turnState = AgentTurnState.THINKING;
                    }

                    @Override
                    public void onAgentSwitched(@NonNull AgentPlugin newPlugin) {
                        activePlugin = newPlugin;
                        if (record != null) {
                            record = new AgentSessionRecord(
                                    record.sessionId(),
                                    newPlugin.spec().descriptor().id(),
                                    record.title(),
                                    record.messages(),
                                    record.metadata(),
                                    record.createdAtMs(),
                                    clock.nowMs(),
                                    record.pinned());
                        }
                    }

                    @Nullable
                    @Override
                    public String onEscalateToReasoner(
                            @NonNull String sessionId,
                            @NonNull String agentId,
                            @NonNull String goal,
                            @Nullable String extraContext,
                            int urgency) {
                        if (TurnRunner.this.escalationSink == null) {
                            return null;
                        }
                        return TurnRunner.this.escalationSink.escalate(sessionId, agentId, goal, extraContext, urgency);
                    }

                    @Override
                    public void onTurnCompleted(@Nullable AgentMessage finalized) {
                        turnState = AgentTurnState.IDLE;
                        if (finalized != null) {
                            persistAndRecordEpisode(finalized);
                        } else if (record != null) {
                            sessionStore.save(record);
                        }
                        publish(true);
                    }

                    @Override
                    public void onTurnFailed(@NonNull AgentError error, boolean persistRecord) {
                        lastError = error;
                        turnState = AgentTurnState.IDLE;
                        if (persistRecord && record != null) {
                            sessionStore.save(record);
                        }
                        publish(persistRecord);
                    }
                });
    }

    @NonNull
    public String createSession(@NonNull AgentPlugin plugin) {
        executionLoop.cancel();
        this.activePlugin = plugin;
        long now = clock.nowMs();
        String id = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.record = AgentSessionRecord.empty(id, plugin.spec().descriptor().id(), now);
        this.turnState = AgentTurnState.IDLE;
        this.lastError = null;
        publish(false);
        return id;
    }

    public void openOrLoad(@NonNull String sessionId, @NonNull AgentPlugin fallbackPlugin) {
        executionLoop.cancel();
        this.activePlugin = fallbackPlugin;
        AgentSessionRecord loaded = sessionStore.load(sessionId);
        this.record = loaded == null
                ? AgentSessionRecord.empty(sessionId, fallbackPlugin.spec().descriptor().id(), clock.nowMs())
                : TurnHistoryReducer.recoverInterrupted(loaded);
        this.turnState = AgentTurnState.IDLE;
        this.lastError = null;
        publish(false);
    }

    public void submitUserMessage(
            @NonNull AgentPlugin plugin,
            @NonNull List<ContentPart> parts,
            @Nullable ModelRef modelOverride,
            boolean globalEnabled,
            boolean networkAvailable) {
        if (onUserActivityResumed != null) {
            onUserActivityResumed.run();
        }
        if (record == null) {
            createSession(plugin);
        }
        this.activePlugin = plugin;
        String plain = TurnHistoryReducer.extractPlainText(parts);
        Guardrail.Result inputCheck = guardrailChain.evaluateChain(
                plugin.spec().guardrailIds(),
                new Guardrail.Context(
                        Guardrail.Phase.INPUT, plugin.spec().descriptor().id(),
                        record.sessionId(), plain, globalEnabled, networkAvailable));
        if (inputCheck instanceof Guardrail.Result.Block block) {
            this.lastError = new AgentError(
                    "NETWORK_OFFLINE".equals(block.code())
                            ? AgentError.Kind.NETWORK_OFFLINE : AgentError.Kind.GUARDRAIL_BLOCKED,
                    block.code(), block.reason(), false);
            this.turnState = AgentTurnState.IDLE;
            publish(false);
            return;
        }

        executionLoop.cancel();
        long now = clock.nowMs();
        AgentMessage userMsg = new AgentMessage(
                TurnHistoryReducer.newMessageId(), AgentMessage.Role.USER, parts, AgentMessage.Status.COMPLETE,
                plugin.spec().descriptor().id(), null, AgentUsage.EMPTY, null, null, now, now);
        record = TurnHistoryReducer.appendUserMessage(record, userMsg, plain, now);
        persistAndRecordEpisode(userMsg);
        executionLoop.run(plugin, modelOverride, null, 0);
    }

    public void stopGeneration() {
        if (!executionLoop.isRunning() || record == null) {
            return;
        }
        executionLoop.cancel();
        AgentSessionRecord stopped = TurnHistoryReducer.stopStreamingTail(record, clock.nowMs());
        if (stopped != null) {
            record = stopped;
            sessionStore.save(record);
        }
        turnState = AgentTurnState.IDLE;
        publish(true);
    }

    public boolean resolveApproval(@NonNull ApprovalResolution resolution) {
        return executionLoop.resolveApproval(resolution);
    }

    public void regenerateLastTurn(@NonNull AgentPlugin plugin, @Nullable ModelRef modelOverride) {
        if (record == null || record.messages().isEmpty()) {
            return;
        }
        executionLoop.cancel();
        this.activePlugin = plugin;
        AgentSessionRecord pruned = TurnHistoryReducer.pruneForRegenerate(record, clock.nowMs());
        if (pruned == null) {
            return;
        }
        record = pruned;
        sessionStore.save(record);
        executionLoop.run(plugin, modelOverride, null, 0);
    }

    public void continueGeneration(@NonNull AgentPlugin plugin, @Nullable ModelRef modelOverride) {
        if (record == null || record.messages().isEmpty()) {
            return;
        }
        AgentMessage last = record.messages().get(record.messages().size() - 1);
        if (last.role() != AgentMessage.Role.ASSISTANT) {
            return;
        }
        executionLoop.cancel();
        this.activePlugin = plugin;
        executionLoop.run(plugin, modelOverride, last.id(), 0);
    }

    public void editAndBranch(
            @NonNull AgentPlugin plugin,
            @NonNull String userMessageId,
            @NonNull List<ContentPart> newParts,
            @Nullable ModelRef modelOverride) {
        if (record == null) {
            return;
        }
        executionLoop.cancel();
        this.activePlugin = plugin;
        AgentSessionRecord branched = TurnHistoryReducer.branchOnEdit(
                record, userMessageId, newParts, plugin.spec().descriptor().id(), clock.nowMs());
        if (branched == null) {
            return;
        }
        record = branched;
        sessionStore.save(record);
        executionLoop.run(plugin, modelOverride, null, 0);
    }

    public void deleteMessage(@NonNull String sessionId, @NonNull String messageId) {
        if (record != null && record.sessionId().equals(sessionId)) {
            executionLoop.cancel();
            AgentSessionRecord updated = TurnHistoryReducer.deleteMessage(record, messageId, clock.nowMs());
            if (updated != null) {
                record = updated;
                sessionStore.save(record);
                publish(true);
            }
            return;
        }
        AgentSessionRecord loaded = sessionStore.load(sessionId);
        if (loaded != null) {
            AgentSessionRecord updated = TurnHistoryReducer.deleteMessage(loaded, messageId, clock.nowMs());
            if (updated != null) {
                sessionStore.save(updated);
            }
        }
    }

    public void appendExternalTurns(
            @NonNull String agentId,
            @NonNull List<AgentMessage> externalMessages,
            @Nullable String fallbackAgentId) {
        if (externalMessages.isEmpty()) {
            return;
        }
        record = TurnHistoryReducer.appendExternalTurns(
                record, agentId, externalMessages, fallbackAgentId, clock.nowMs());
        sessionStore.save(record);
        publish(true);
    }

    public void renameSession(@NonNull String sessionId, @NonNull String newTitle) {
        String clean = newTitle.trim();
        if (clean.isEmpty()) {
            return;
        }
        long now = clock.nowMs();
        if (record != null && record.sessionId().equals(sessionId)) {
            record = new AgentSessionRecord(
                    record.sessionId(), record.primaryAgentId(), clean, record.messages(),
                    record.metadata(), record.createdAtMs(), now, record.pinned());
            sessionStore.save(record);
            publish(true);
            return;
        }
        AgentSessionRecord loaded = sessionStore.load(sessionId);
        if (loaded != null) {
            sessionStore.save(new AgentSessionRecord(
                    loaded.sessionId(), loaded.primaryAgentId(), clean, loaded.messages(),
                    loaded.metadata(), loaded.createdAtMs(), now, loaded.pinned()));
        }
    }

    public void deleteSession(@NonNull String sessionId, @NonNull AgentPlugin defaultPlugin) {
        sessionStore.delete(sessionId);
        contextPort.clearSession(sessionId);
        if (skillPort != null) {
            skillPort.clearSession(sessionId);
        }
        if (record != null && record.sessionId().equals(sessionId)) {
            createSession(defaultPlugin);
        }
    }

    @Nullable
    public AgentSessionSnapshot currentSnapshot() {
        if (record == null) {
            return null;
        }
        String agentId = activePlugin != null
                ? activePlugin.spec().descriptor().id()
                : record.primaryAgentId();
        return new AgentSessionSnapshot(
                record.sessionId(),
                agentId,
                AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT,
                RealtimeSessionMode.INTERACTIVE_CALL,
                SessionPhase.RUNNING,
                TransportState.CONNECTED,
                turnState,
                AudioGateState.MUTED,
                activeModelLabel,
                activeModelRef,
                AgentDuplex.FULL_DUPLEX,
                false,
                MediaPerceptionSnapshot.EMPTY,
                false,
                0f,
                null,
                null,
                record.messages(),
                null,
                lastError,
                record.createdAtMs(),
                record.updatedAtMs(),
                null,
                null);
    }

    private void persistAndRecordEpisode(@NonNull AgentMessage message) {
        sessionStore.save(record);
        if (activePlugin != null && activePlugin.spec().memoryPolicy().recordEpisodes() && memoryService.isEnabled()) {
            String text = message.plainText().trim();
            if (!text.isEmpty()) {
                memoryService.recordEpisode(new MemoryEpisode(
                        "ep_" + message.id(), record.sessionId(), activePlugin.spec().descriptor().id(),
                        Modality.TEXT, message.role().name().toLowerCase(), text, 0.5, false, clock.nowMs()));
            }
        }
    }

    private void publish(boolean historyChanged) {
        AgentSessionSnapshot snap = currentSnapshot();
        if (snap != null) {
            sink.onTextSessionChanged(snap, historyChanged);
        }
    }
}
