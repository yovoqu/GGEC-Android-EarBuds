package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 纯状态机：输入 {@code (Model, Event, now)}，输出 {@code (Model, Effects)}。
 *
 * <p>同时统一支持两类全双工实时语音协议：
 * <ul>
 *   <li>轮次型 Realtime（OpenAI GA / Beta、Qwen）：由 {@code SpeechStarted}/{@code SpeechStopped}/
 *       {@code ResponseDone} 与本地 {@code PlaybackDrained} 驱动回合切换；</li>
 *   <li>连续流原生全双工（OpenAI Live Sessions）：无 {@code SpeechStarted}/{@code ResponseDone}，
 *       靠 {@code UserTranscriptDelta} 流式用户字幕、下行可听音频与 {@code ScheduleOutputIdle} /
 *       {@code OutputIdle} 驱动说话与聆听切换，并将静音/半双工闸门同步到远端。</li>
 * </ul>
 * 不碰线程、音频硬件与网络，所有副作用收敛为 {@link VoiceCallEffect} 数据。</p>
 */
public final class VoiceCallReducer {

    /** 排空后再多留一点余量，吸收播放器/混音器的尾部延迟。 */
    private static final long DRAIN_TAIL_MS = 120L;

    /** 原生全双工下行语音停顿多久视为助手本段话结束，回到聆听（吸收自然换气停顿，避免一句被拆两行）。 */
    private static final long LIVE_OUTPUT_IDLE_MS = 1_100L;

    /** 原生全双工用户两次发言间隔超过此值且期间已有助手回复时，开启新的用户回合。 */
    private static final long LIVE_USER_TURN_GAP_MS = 1_800L;

    /** 原生全双工助手音频停顿后尾部字幕延迟到达的合并宽限窗口。 */
    private static final long LIVE_ASSISTANT_TAIL_GRACE_MS = 2_000L;

    /** 已取消响应 id 最多保留条数（防止长通话无界增长）。 */
    private static final int MAX_CANCELLED_RESPONSES = 8;

    private VoiceCallReducer() {
    }

    public record Model(
            @NonNull VoiceCallState state,
            @NonNull List<AiVoiceSnapshot.Turn> turns,
            float level,
            @Nullable AiFailure failure,
            @Nullable String assistantTurnId,
            long audioMicros,
            int playbackSampleRateHz,
            boolean micMuted,
            boolean playbackStarted,
            int turnsCreated,
            @NonNull VoiceDuplex duplex,
            boolean uplinkEnabled,
            int pendingUserIndex,
            @NonNull AiAudioRouteSnapshot audioRoute,
            boolean nativeFullDuplex,
            @Nullable String userTurnId,
            @Nullable String activeResponseId,
            @NonNull List<String> cancelledResponseIds,
            long lastUserDeltaAtMs,
            long lastAssistantDeltaAtMs) {

        public Model(
                @NonNull VoiceCallState state,
                @NonNull List<AiVoiceSnapshot.Turn> turns,
                float level,
                @Nullable AiFailure failure,
                @Nullable String assistantTurnId,
                long audioMicros,
                int playbackSampleRateHz,
                boolean micMuted,
                boolean playbackStarted,
                int turnsCreated,
                @NonNull VoiceDuplex duplex,
                boolean uplinkEnabled,
                int pendingUserIndex,
                @NonNull AiAudioRouteSnapshot audioRoute,
                boolean nativeFullDuplex,
                @Nullable String userTurnId) {
            this(state, turns, level, failure, assistantTurnId, audioMicros, playbackSampleRateHz,
                    micMuted, playbackStarted, turnsCreated, duplex, uplinkEnabled, pendingUserIndex,
                    audioRoute, nativeFullDuplex, userTurnId, null, List.of(), 0L, 0L);
        }

        public Model(
                @NonNull VoiceCallState state,
                @NonNull List<AiVoiceSnapshot.Turn> turns,
                float level,
                @Nullable AiFailure failure,
                @Nullable String assistantTurnId,
                long audioMicros,
                int playbackSampleRateHz,
                boolean micMuted,
                boolean playbackStarted,
                int turnsCreated,
                @NonNull VoiceDuplex duplex,
                boolean uplinkEnabled,
                int pendingUserIndex,
                @NonNull AiAudioRouteSnapshot audioRoute,
                boolean nativeFullDuplex,
                @Nullable String userTurnId,
                @Nullable String activeResponseId,
                @NonNull List<String> cancelledResponseIds) {
            this(state, turns, level, failure, assistantTurnId, audioMicros, playbackSampleRateHz,
                    micMuted, playbackStarted, turnsCreated, duplex, uplinkEnabled, pendingUserIndex,
                    audioRoute, nativeFullDuplex, userTurnId, activeResponseId, cancelledResponseIds,
                    0L, 0L);
        }

        public Model {
            turns = List.copyOf(turns);
            level = Math.max(0f, Math.min(1f, level));
            duplex = Objects.requireNonNull(duplex, "duplex");
            audioRoute = Objects.requireNonNull(audioRoute, "audioRoute");
            cancelledResponseIds = cancelledResponseIds == null
                    ? List.of() : List.copyOf(cancelledResponseIds);
        }

        public boolean isCancelledResponse(@Nullable String responseId) {
            return responseId != null && !responseId.isEmpty()
                    && cancelledResponseIds.contains(responseId);
        }

        @NonNull
        public VoiceDuplexStrategy duplexStrategy() {
            return duplex.strategy();
        }

        @NonNull
        public static Model initial(@NonNull VoiceDuplex duplex) {
            return initial(duplex, AiAudioRouteSnapshot.speaker());
        }

        @NonNull
        public static Model initial(@NonNull VoiceDuplex duplex,
                                    @NonNull AiAudioRouteSnapshot audioRoute) {
            return new Model(VoiceCallState.IDLE, List.of(), 0f, null, null, 0L, 0,
                    false, false, 0, duplex, false, -1, audioRoute, false, null,
                    null, List.of(), 0L, 0L);
        }

        public boolean terminal() {
            return state == VoiceCallState.FAILED || state == VoiceCallState.ENDED;
        }

        /** 助手正在发声（含“生成完但还没播完”）。 */
        public boolean assistantActive() {
            return state == VoiceCallState.THINKING
                    || state == VoiceCallState.SPEAKING
                    || state == VoiceCallState.DRAINING;
        }

        /** 还有未完成的生成（DRAINING 表示生成已结束）。 */
        public boolean generating() {
            return state == VoiceCallState.THINKING || state == VoiceCallState.SPEAKING;
        }

        /** 当前助手活动是否支持通过手动 Cancel/Truncate 打断；原生全双工不支持本地打断指令。 */
        public boolean interruptible() {
            return !nativeFullDuplex && assistantActive();
        }

        @NonNull
        public Model withDuplex(@NonNull VoiceDuplex nextDuplex) {
            return new Model(state, turns, level, failure, assistantTurnId, audioMicros,
                    playbackSampleRateHz, micMuted, playbackStarted, turnsCreated,
                    nextDuplex, uplinkEnabled, pendingUserIndex, audioRoute,
                    nativeFullDuplex, userTurnId, activeResponseId, cancelledResponseIds,
                    lastUserDeltaAtMs, lastAssistantDeltaAtMs);
        }

        @NonNull
        public Model withAudioRoute(@NonNull AiAudioRouteSnapshot nextRoute) {
            return new Model(state, turns, level, failure, assistantTurnId, audioMicros,
                    playbackSampleRateHz, micMuted, playbackStarted, turnsCreated,
                    duplex, uplinkEnabled, pendingUserIndex, nextRoute,
                    nativeFullDuplex, userTurnId, activeResponseId, cancelledResponseIds,
                    lastUserDeltaAtMs, lastAssistantDeltaAtMs);
        }

        @NonNull
        Model withResponseTracking(
                @Nullable String nextActiveResponseId,
                @NonNull List<String> nextCancelledResponseIds) {
            return new Model(state, turns, level, failure, assistantTurnId, audioMicros,
                    playbackSampleRateHz, micMuted, playbackStarted, turnsCreated,
                    duplex, uplinkEnabled, pendingUserIndex, audioRoute,
                    nativeFullDuplex, userTurnId, nextActiveResponseId, nextCancelledResponseIds,
                    lastUserDeltaAtMs, lastAssistantDeltaAtMs);
        }
    }

    public record Transition(@NonNull Model model, @NonNull List<VoiceCallEffect> effects) {
        public Transition(Model model, List<VoiceCallEffect> effects) {
            this.model = model;
            this.effects = List.copyOf(effects);
        }
    }

    @NonNull
    public static Transition reduce(@NonNull Model model, @NonNull VoiceCallEvent event, long now) {
        List<VoiceCallEffect> effects = new ArrayList<>();

        if (event instanceof VoiceCallEvent.Stop) {
            if (model.terminal()) {
                return same(model);
            }
            Model next = with(model, VoiceCallState.ENDED, 0f, null, null, 0L, 0, false, false);
            effects.add(new VoiceCallEffect.StopUplink());
            effects.add(new VoiceCallEffect.StopPlayback());
            effects.add(new VoiceCallEffect.ReleaseAudioRoute());
            effects.add(new VoiceCallEffect.CloseLink());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }
        if (event instanceof VoiceCallEvent.Failed failed) {
            if (model.terminal()) {
                return same(model);
            }
            Model next = with(model, VoiceCallState.FAILED, 0f, failed.failure(), null, 0L, 0, false, false);
            effects.add(new VoiceCallEffect.StopUplink());
            effects.add(new VoiceCallEffect.StopPlayback());
            effects.add(new VoiceCallEffect.ReleaseAudioRoute());
            effects.add(new VoiceCallEffect.CloseLink());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }
        if (model.terminal()) {
            return same(model);
        }

        if (event instanceof VoiceCallEvent.SetDuplex set) {
            if (model.duplex() == set.duplex()) {
                return same(model);
            }
            Model next = model.withDuplex(set.duplex());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            if (!next.nativeFullDuplex() && isActiveCallState(next.state())) {
                effects.add(new VoiceCallEffect.SyncRemoteTurnDetection(
                        next.duplex() == VoiceDuplex.FULL_DUPLEX, false));
            }
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.SelectAudioRoute selectRoute) {
            effects.add(new VoiceCallEffect.SelectAudioRoute(selectRoute.route()));
            return new Transition(model, effects);
        }

        if (event instanceof VoiceCallEvent.AudioRouteChanged routeChanged) {
            if (Objects.equals(model.audioRoute(), routeChanged.route())) {
                return same(model);
            }
            Model next = model.withAudioRoute(routeChanged.route());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.Start) {
            if (model.assistantActive() || model.playbackStarted()) {
                effects.add(new VoiceCallEffect.StopAssistant(model.generating()));
            }
            effects.add(new VoiceCallEffect.StopPlayback());
            effects.add(new VoiceCallEffect.ActivateAudioRoute());
            Model next = with(model, VoiceCallState.CONNECTING, 0f, null, null, 0L, 0, false, false);
            next = addGateEffect(model, next, effects);
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }
        if (event instanceof VoiceCallEvent.Opened opened) {
            if (model.state() != VoiceCallState.CONNECTING) {
                return same(model);
            }
            Model next = new Model(VoiceCallState.LISTENING,
                    finalizeActiveTurns(model.turns(), model.assistantTurnId(), model.userTurnId()),
                    0f, null, null, 0L, 0, model.micMuted(), false, model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), -1, model.audioRoute(),
                    opened.nativeFullDuplex(), null);
            effects.add(new VoiceCallEffect.StartUplink(opened.inputWireRateHz()));
            next = addGateEffect(model, next, effects);
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.InputCommitted committed) {
            if (linkNotOpen(model) || model.nativeFullDuplex()) {
                return same(model);
            }
            String itemId = committed.itemId();
            if (itemId == null || itemId.isBlank() || hasTurnId(model.turns(), itemId)) {
                return same(model);
            }
            List<AiVoiceSnapshot.Turn> turns = appendUserTurn(model.turns(), itemId, "", now);
            Model next = new Model(model.state(), turns, model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), model.turnsCreated() + 1,
                    model.duplex(), model.uplinkEnabled(), -1, model.audioRoute(),
                    false, itemId, model.activeResponseId(), model.cancelledResponseIds());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.ResponseCreated created) {
            if (linkNotOpen(model) || model.nativeFullDuplex()) {
                return same(model);
            }
            String responseId = created.responseId();
            if (model.isCancelledResponse(responseId)) {
                return same(model);
            }
            VoiceCallState nextState = model.state() == VoiceCallState.LISTENING
                    ? VoiceCallState.THINKING : model.state();
            Model next = new Model(nextState, model.turns(), model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), model.pendingUserIndex(),
                    model.audioRoute(), false, model.userTurnId(),
                    responseId, model.cancelledResponseIds());
            if (nextState != model.state()) {
                effects.add(new VoiceCallEffect.Publish());
            }
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.UserTranscriptDelta userDelta) {
            if (linkNotOpen(model)) {
                return same(model);
            }
            String delta = userDelta.delta();
            if (delta.isEmpty()) {
                return same(model);
            }
            // 双轨并发模型：用户转写流与助手输出流相互独立，绝不因对方增量到达而强行截断当前发言回合。
            List<AiVoiceSnapshot.Turn> turns = model.turns();
            String itemId = userDelta.itemId() != null && !userDelta.itemId().isBlank()
                    ? userDelta.itemId() : null;
            String userId = model.userTurnId();
            int created = model.turnsCreated();

            boolean startNewLiveUserTurn = model.nativeFullDuplex()
                    && userId != null
                    && itemId == null
                    && model.lastUserDeltaAtMs() > 0L
                    && (now - model.lastUserDeltaAtMs() >= LIVE_USER_TURN_GAP_MS)
                    && !turns.isEmpty()
                    && !turns.get(turns.size() - 1).id().equals(userId);

            if (startNewLiveUserTurn) {
                turns = finalizeTurn(turns, userId);
                userId = null;
            }

            String targetId = itemId != null ? itemId : userId;
            if (targetId == null) {
                created++;
                targetId = "user-" + created;
                turns = appendUserTurn(turns, targetId, delta, now);
            } else {
                Optional<List<AiVoiceSnapshot.Turn>> appended = appendUserText(turns, targetId, delta);
                if (appended.isPresent()) {
                    turns = appended.get();
                } else {
                    if (userId != null && !userId.equals(targetId)) {
                        turns = finalizeTurn(turns, userId);
                    }
                    created++;
                    targetId = itemId != null ? itemId : "user-" + created;
                    turns = appendUserTurn(turns, targetId, delta, now);
                }
            }
            Model next = new Model(model.state(), turns, model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), created, model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    model.nativeFullDuplex(), targetId,
                    model.activeResponseId(), model.cancelledResponseIds(),
                    now, model.lastAssistantDeltaAtMs());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.AssistantText text) {
            if (linkNotOpen(model)) {
                return same(model);
            }
            if (model.isCancelledResponse(text.responseId())) {
                return same(model);
            }
            String delta = text.delta();
            if (delta == null || delta.isEmpty()) {
                return same(model);
            }
            if (model.nativeFullDuplex()) {
                return reduceLiveAssistantText(model, delta, now, effects);
            }
            List<AiVoiceSnapshot.Turn> baseTurns = model.userTurnId() != null
                    ? finalizeTurn(model.turns(), model.userTurnId())
                    : model.turns();
            String turnId = model.assistantTurnId();
            int created = model.turnsCreated();
            List<AiVoiceSnapshot.Turn> turns;
            if (turnId == null) {
                created++;
                turnId = "turn-" + created;
                turns = appendTurn(baseTurns, turnId, delta, now);
            } else {
                Optional<List<AiVoiceSnapshot.Turn>> appended =
                        appendText(baseTurns, turnId, delta);
                if (appended.isEmpty()) {
                    return fail(model, AiFailureKind.PROTOCOL);
                }
                turns = appended.get();
            }
            VoiceCallState state = model.assistantActive() ? model.state() : VoiceCallState.THINKING;
            String activeResponseId = model.activeResponseId() != null
                    ? model.activeResponseId() : text.responseId();
            Model next = new Model(state, turns, model.level(), model.failure(), turnId,
                    model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                    model.playbackStarted(), created, model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    false, null, activeResponseId, model.cancelledResponseIds());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.AssistantAudio audio) {
            if (linkNotOpen(model)) {
                return same(model);
            }
            if (model.isCancelledResponse(audio.responseId())) {
                return same(model);
            }
            if (audio.pcm16().length == 0 || audio.sampleRateHz() <= 0) {
                return same(model);
            }
            int rate = audio.sampleRateHz();
            if (!model.playbackStarted() || model.playbackSampleRateHz() != rate) {
                effects.add(new VoiceCallEffect.StartPlayback(rate));
            }
            effects.add(new VoiceCallEffect.PlayAudio(
                    audio.pcm16(), audio.itemId(), audio.contentIndex()));
            if (model.nativeFullDuplex()) {
                return reduceLiveAudio(model, audio, rate, effects);
            }
            long samples = audio.pcm16().length / 2L;
            long chunkMicros = samples * 1_000_000L / rate;
            VoiceCallState state = model.state() == VoiceCallState.DRAINING
                    ? VoiceCallState.DRAINING : VoiceCallState.SPEAKING;
            String activeResponseId = model.activeResponseId() != null
                    ? model.activeResponseId() : audio.responseId();
            Model next = new Model(state, model.turns(), model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros() + chunkMicros, rate,
                    model.micMuted(), true, model.turnsCreated(), model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    false, model.userTurnId(), activeResponseId, model.cancelledResponseIds());
            if (state != model.state()) {
                effects.add(new VoiceCallEffect.Publish());
            }
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.OutputIdle) {
            if (!model.nativeFullDuplex()
                    || (model.state() != VoiceCallState.SPEAKING
                    && model.state() != VoiceCallState.DRAINING)) {
                return same(model);
            }
            List<AiVoiceSnapshot.Turn> turns = finalizeTurn(model.turns(), model.assistantTurnId());
            String nextUserId = model.userTurnId();
            // 仅当用户也已停顿超过一轮间隔时才收口用户回合，避免在用户连续说话期间把一句切成多行。
            if (nextUserId != null
                    && model.lastUserDeltaAtMs() > 0L
                    && (now - model.lastUserDeltaAtMs() >= LIVE_OUTPUT_IDLE_MS)) {
                turns = finalizeTurn(turns, nextUserId);
                nextUserId = null;
            }
            Model next = new Model(VoiceCallState.LISTENING,
                    turns, 0f, null, null, 0L,
                    model.playbackSampleRateHz(), model.micMuted(), model.playbackStarted(),
                    model.turnsCreated(), model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    true, nextUserId, model.activeResponseId(), model.cancelledResponseIds(),
                    model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.ResponseDone done) {
            if (model.isCancelledResponse(done.responseId())) {
                return same(model);
            }
            List<AiVoiceSnapshot.Turn> turns = finalizeTurn(model.turns(), model.assistantTurnId());
            if (model.audioMicros() > 0L) {
                long playbackMillis = (model.audioMicros() + 999L) / 1_000L;
                Model next = new Model(VoiceCallState.DRAINING, turns, 0f, model.failure(), null,
                        model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                        model.playbackStarted(), model.turnsCreated(), model.duplex(),
                        model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                        model.nativeFullDuplex(), model.userTurnId(),
                        null, model.cancelledResponseIds());
                effects.add(new VoiceCallEffect.ScheduleDrain(playbackMillis + DRAIN_TAIL_MS));
                effects.add(new VoiceCallEffect.Publish());
                return new Transition(next, effects);
            }
            Model next = new Model(VoiceCallState.LISTENING, turns, 0f, null, null, 0L,
                    model.playbackSampleRateHz(), model.micMuted(), model.playbackStarted(),
                    model.turnsCreated(), model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    model.nativeFullDuplex(), model.userTurnId(),
                    null, model.cancelledResponseIds());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.PlaybackDrained) {
            if (model.state() != VoiceCallState.DRAINING) {
                return same(model);
            }
            Model next = with(model, VoiceCallState.LISTENING, 0f, null, null, 0L,
                    model.playbackSampleRateHz(), model.playbackStarted(), model.uplinkEnabled());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.CaptureLevel frame) {
            if (!model.uplinkEnabled()) {
                return same(model);
            }
            if (model.state() == VoiceCallState.LISTENING) {
                float level = Math.max(0f, Math.min(1f, frame.level()));
                if (Math.abs(level - model.level()) >= 0.01f) {
                    Model next = new Model(model.state(), model.turns(), level, model.failure(),
                            model.assistantTurnId(), model.audioMicros(),
                            model.playbackSampleRateHz(), model.micMuted(),
                            model.playbackStarted(), model.turnsCreated(), model.duplex(),
                            model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                            model.nativeFullDuplex(), model.userTurnId(),
                            model.activeResponseId(), model.cancelledResponseIds(),
                            model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
                    effects.add(new VoiceCallEffect.Publish());
                    return new Transition(next, effects);
                }
            }
            return same(model);
        }

        if (event instanceof VoiceCallEvent.SpeechStarted) {
            if (!model.duplexStrategy().shouldInterruptOnSpeech(model.assistantActive())) {
                return same(model);
            }
            return stopAssistant(model, effects, false);
        }

        if (event instanceof VoiceCallEvent.SpeechStopped) {
            if (model.state() != VoiceCallState.LISTENING) {
                return same(model);
            }
            int anchor = model.pendingUserIndex() >= 0
                    ? model.pendingUserIndex()
                    : model.turns().size();
            Model next = new Model(VoiceCallState.THINKING, model.turns(), 0f, model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), anchor, model.audioRoute(),
                    model.nativeFullDuplex(), model.userTurnId(),
                    model.activeResponseId(), model.cancelledResponseIds());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.Timeout) {
            if (model.state() == VoiceCallState.CONNECTING) {
                return fail(model, AiFailureKind.TIMEOUT);
            }
            if (model.state() != VoiceCallState.THINKING) {
                return same(model);
            }
            effects.add(new VoiceCallEffect.StopAssistant(model.generating()));
            Model next = with(model, VoiceCallState.LISTENING, 0f,
                    new AiFailure(AiFailureKind.TIMEOUT, null), null, 0L,
                    model.playbackSampleRateHz(), model.playbackStarted(), model.uplinkEnabled());
            next = addGateEffect(model, next, effects);
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.UserTranscript user) {
            String text = user.transcript().trim();
            if (text.isEmpty()) {
                return same(model);
            }
            int created = model.turnsCreated() + 1;
            String turnId = user.itemId() != null && !user.itemId().isBlank()
                    ? user.itemId()
                    : "user-" + created;
            List<AiVoiceSnapshot.Turn> turns = insertUserTurn(
                    model.turns(), turnId, text, now,
                    model.pendingUserIndex(), model.assistantTurnId());
            Model next = new Model(model.state(), turns, model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), created, model.duplex(),
                    model.uplinkEnabled(), -1, model.audioRoute(),
                    model.nativeFullDuplex(), null,
                    model.activeResponseId(), model.cancelledResponseIds());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.SetMicMuted muteEvent) {
            float level = muteEvent.micMuted() ? 0f : model.level();
            Model next = new Model(model.state(), model.turns(), level, model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    muteEvent.micMuted(), model.playbackStarted(), model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), model.pendingUserIndex(),
                    model.audioRoute(), model.nativeFullDuplex(), model.userTurnId(),
                    model.activeResponseId(), model.cancelledResponseIds(),
                    model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
            if (muteEvent.micMuted() != model.micMuted()) {
                effects.add(new VoiceCallEffect.Publish());
            }
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.Interrupt) {
            if (!model.interruptible()) {
                return same(model);
            }
            return stopAssistant(model, effects, true);
        }

        if (event instanceof VoiceCallEvent.CommitTurn) {
            if (linkNotOpen(model) || model.nativeFullDuplex()
                    || model.state() != VoiceCallState.LISTENING) {
                return same(model);
            }
            int anchor = model.pendingUserIndex() >= 0
                    ? model.pendingUserIndex()
                    : model.turns().size();
            Model next = new Model(VoiceCallState.THINKING, model.turns(), 0f, model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), anchor, model.audioRoute(),
                    false, model.userTurnId(), model.activeResponseId(), model.cancelledResponseIds());
            effects.add(new VoiceCallEffect.CommitUplink());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.SendText sendText) {
            if (linkNotOpen(model) || model.nativeFullDuplex()) {
                return same(model);
            }
            String text = sendText.text().trim();
            if (text.isEmpty()) {
                return same(model);
            }
            Model base = model;
            if (base.interruptible()) {
                Transition interrupted = stopAssistant(base, effects, true);
                base = interrupted.model();
            }
            int created = base.turnsCreated() + 1;
            String turnId = "user-" + created;
            List<AiVoiceSnapshot.Turn> turns = new ArrayList<>(base.turns());
            turns.add(new AiVoiceSnapshot.Turn(turnId, true, text, true, now));
            Model next = new Model(VoiceCallState.THINKING, turns, 0f, null, null, 0L,
                    base.playbackSampleRateHz(), base.micMuted(), base.playbackStarted(),
                    created, base.duplex(), base.uplinkEnabled(), -1, base.audioRoute(),
                    false, null, base.activeResponseId(), base.cancelledResponseIds());
            effects.add(new VoiceCallEffect.SendTextMessage(false, text, true));
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(base, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.ImageMessage image) {
            if (image.data().length == 0) {
                return same(model);
            }
            int created = model.turnsCreated() + 1;
            String turnId = "img-" + created;
            String caption = image.caption() == null ? "" : image.caption().trim();
            List<AiVoiceSnapshot.Turn> turns = new ArrayList<>(model.turns());
            turns.add(new AiVoiceSnapshot.Turn(
                    turnId, true, caption, true, now, image.data(), image.mimeType()));
            Model next = new Model(model.state(), turns, model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), created, model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    model.nativeFullDuplex(), model.userTurnId(),
                    model.activeResponseId(), model.cancelledResponseIds(),
                    model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        return same(model);
    }

    @NonNull
    private static Transition reduceLiveAssistantText(
            @NonNull Model model,
            @NonNull String delta,
            long now,
            @NonNull List<VoiceCallEffect> effects) {
        // 双轨并发：助手字幕流绝不强行关闭或清空 userTurnId。
        List<AiVoiceSnapshot.Turn> baseTurns = model.turns();
        String turnId = model.assistantTurnId();
        int created = model.turnsCreated();
        List<AiVoiceSnapshot.Turn> turns;
        if (turnId != null) {
            Optional<List<AiVoiceSnapshot.Turn>> appended = appendText(baseTurns, turnId, delta);
            if (appended.isEmpty()) {
                return fail(model, AiFailureKind.PROTOCOL);
            }
            turns = appended.get();
        } else {
            // 若尾部字幕在 OutputIdle 后宽限期内到达且其后尚无新用户回合，直接并入上一条助手回合，杜绝单字/标点孤行。
            AiVoiceSnapshot.Turn lastTurn = baseTurns.isEmpty() ? null : baseTurns.get(baseTurns.size() - 1);
            boolean canMergeTail = lastTurn != null
                    && !lastTurn.user()
                    && model.lastAssistantDeltaAtMs() > 0L
                    && (now - model.lastAssistantDeltaAtMs() <= LIVE_ASSISTANT_TAIL_GRACE_MS);
            if (canMergeTail) {
                turnId = lastTurn.id();
                Optional<List<AiVoiceSnapshot.Turn>> appended = appendText(baseTurns, turnId, delta);
                if (appended.isEmpty()) {
                    return fail(model, AiFailureKind.PROTOCOL);
                }
                turns = appended.get();
            } else {
                created++;
                turnId = "turn-" + created;
                turns = appendTurn(baseTurns, turnId, delta, now);
            }
        }
        Model next = new Model(model.state(), turns, model.level(), model.failure(), turnId,
                model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                model.playbackStarted(), created, model.duplex(), model.uplinkEnabled(),
                model.pendingUserIndex(), model.audioRoute(), true, model.userTurnId(),
                model.activeResponseId(), model.cancelledResponseIds(),
                model.lastUserDeltaAtMs(), now);
        effects.add(new VoiceCallEffect.Publish());
        return new Transition(next, effects);
    }

    @NonNull
    private static Transition reduceLiveAudio(
            @NonNull Model model,
            @NonNull VoiceCallEvent.AssistantAudio audio,
            int rate,
            @NonNull List<VoiceCallEffect> effects) {
        if (!audio.audible()) {
            Model next = new Model(model.state(), model.turns(), model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros(), rate,
                    model.micMuted(), true, model.turnsCreated(), model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    true, model.userTurnId(), model.activeResponseId(), model.cancelledResponseIds(),
                    model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
            return new Transition(next, effects);
        }
        // 原生全双工下行音频块绝不截断用户转写回合，仅维护播放态与静音回落定时器。
        long samples = audio.pcm16().length / 2L;
        long chunkMillis = (samples * 1_000L + rate - 1L) / rate;
        Model next = new Model(VoiceCallState.SPEAKING, model.turns(), model.level(), model.failure(),
                model.assistantTurnId(), model.audioMicros(), rate,
                model.micMuted(), true, model.turnsCreated(), model.duplex(),
                model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                true, model.userTurnId(), model.activeResponseId(), model.cancelledResponseIds(),
                model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
        effects.add(new VoiceCallEffect.ScheduleOutputIdle(chunkMillis + LIVE_OUTPUT_IDLE_MS));
        if (model.state() != VoiceCallState.SPEAKING) {
            effects.add(new VoiceCallEffect.Publish());
        }
        next = addGateEffect(model, next, effects);
        return new Transition(next, effects);
    }

    @NonNull
    private static Transition stopAssistant(@NonNull Model model,
                                            @NonNull List<VoiceCallEffect> effects,
                                            boolean clearUplink) {
        boolean cancelGeneration = model.generating();
        effects.add(new VoiceCallEffect.StopAssistant(cancelGeneration, clearUplink));
        List<String> cancelled = recordCancelled(model.cancelledResponseIds(), model.activeResponseId());
        Model next = new Model(VoiceCallState.LISTENING,
                finalizeTurn(model.turns(), model.assistantTurnId()), 0f, model.failure(),
                null, 0L, model.playbackSampleRateHz(), model.micMuted(),
                model.playbackStarted(), model.turnsCreated(), model.duplex(),
                model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                model.nativeFullDuplex(), model.userTurnId(), null, cancelled);
        effects.add(new VoiceCallEffect.Publish());
        next = addGateEffect(model, next, effects);
        return new Transition(next, effects);
    }

    @NonNull
    private static List<String> recordCancelled(
            @NonNull List<String> existing,
            @Nullable String responseId) {
        if (responseId == null || responseId.isBlank() || existing.contains(responseId)) {
            return existing;
        }
        List<String> next = new ArrayList<>(existing);
        next.add(responseId);
        while (next.size() > MAX_CANCELLED_RESPONSES) {
            next.remove(0);
        }
        return List.copyOf(next);
    }

    private static boolean hasTurnId(@NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id) {
        return VoiceTurnLedger.hasTurnId(turns, id);
    }

    private static Model addGateEffect(@NonNull Model before, @NonNull Model after,
                                       @NonNull List<VoiceCallEffect> effects) {
        Model settled = withGate(after);
        if (settled.uplinkEnabled() != before.uplinkEnabled()) {
            effects.add(new VoiceCallEffect.SetUplinkEnabled(settled.uplinkEnabled()));
            if (settled.nativeFullDuplex()
                    && isActiveCallState(settled.state())
                    && (before.state() != VoiceCallState.CONNECTING || !settled.uplinkEnabled())) {
                effects.add(new VoiceCallEffect.SyncRemoteMute(!settled.uplinkEnabled()));
            }
        }
        return settled;
    }

    private static boolean isActiveCallState(@NonNull VoiceCallState state) {
        return state == VoiceCallState.LISTENING
                || state == VoiceCallState.THINKING
                || state == VoiceCallState.SPEAKING
                || state == VoiceCallState.DRAINING;
    }

    @NonNull
    private static Model withGate(@NonNull Model model) {
        boolean wanted = uplinkWanted(model);
        if (wanted == model.uplinkEnabled()) {
            return model;
        }
        return new Model(model.state(), model.turns(), model.level(), model.failure(),
                model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                model.micMuted(), model.playbackStarted(), model.turnsCreated(),
                model.duplex(), wanted, model.pendingUserIndex(), model.audioRoute(),
                model.nativeFullDuplex(), model.userTurnId(),
                model.activeResponseId(), model.cancelledResponseIds(),
                model.lastUserDeltaAtMs(), model.lastAssistantDeltaAtMs());
    }

    /** 该不该允许上行推流。非活跃通话期或本地静音时关闭；其余由双工策略裁决。 */
    public static boolean uplinkWanted(@NonNull Model model) {
        if (model.micMuted()
                || model.terminal()
                || model.state() == VoiceCallState.IDLE
                || model.state() == VoiceCallState.CONNECTING) {
            return false;
        }
        return model.duplexStrategy().allowsUplink(model.assistantActive());
    }

    @NonNull
    private static Model with(@NonNull Model base, @NonNull VoiceCallState state, float level,
                              @Nullable AiFailure failure, @Nullable String assistantTurnId,
                              long audioMicros, int playbackSampleRateHz,
                              boolean playbackStarted, boolean uplinkEnabled) {
        return new Model(state,
                finalizeActiveTurns(base.turns(), base.assistantTurnId(), base.userTurnId()),
                level, failure, assistantTurnId, audioMicros, playbackSampleRateHz, base.micMuted(),
                playbackStarted, base.turnsCreated(), base.duplex(), uplinkEnabled,
                -1, base.audioRoute(), base.nativeFullDuplex(), null,
                null, base.cancelledResponseIds());
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> finalizeActiveTurns(
            @NonNull List<AiVoiceSnapshot.Turn> turns,
            @Nullable String assistantTurnId,
            @Nullable String userTurnId) {
        return VoiceTurnLedger.finalizeActiveTurns(turns, assistantTurnId, userTurnId);
    }

    @NonNull
    private static Transition same(@NonNull Model model) {
        return new Transition(model, List.of());
    }

    /** 链路还没 Opened（甚至还没 Start）：此时到达的下行数据一律不进入状态机。 */
    private static boolean linkNotOpen(@NonNull Model model) {
        return model.state() == VoiceCallState.IDLE || model.state() == VoiceCallState.CONNECTING;
    }

    /** 就地判死：状态机自己发现的不一致一律按分类失败收场，不留在中间态里。 */
    @NonNull
    private static Transition fail(@NonNull Model model, @NonNull AiFailureKind kind) {
        List<VoiceCallEffect> effects = new ArrayList<>();
        Model next = with(model, VoiceCallState.FAILED, 0f, new AiFailure(kind, null), null,
                0L, 0, false, false);
        effects.add(new VoiceCallEffect.StopUplink());
        effects.add(new VoiceCallEffect.StopPlayback());
        effects.add(new VoiceCallEffect.ReleaseAudioRoute());
        effects.add(new VoiceCallEffect.CloseLink());
        effects.add(new VoiceCallEffect.Publish());
        return new Transition(next, effects);
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> appendTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now) {
        return VoiceTurnLedger.appendAssistant(turns, id, text, now);
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> appendUserTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now) {
        return VoiceTurnLedger.appendUser(turns, id, text, now);
    }

    @NonNull
    private static Optional<List<AiVoiceSnapshot.Turn>> appendUserText(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id, @NonNull String delta) {
        return VoiceTurnLedger.appendUserText(turns, id, delta);
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> insertUserTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now,
            int pendingUserIndex, @Nullable String assistantTurnId) {
        return VoiceTurnLedger.insertUserTurn(turns, id, text, now, pendingUserIndex, assistantTurnId);
    }

    @NonNull
    private static Optional<List<AiVoiceSnapshot.Turn>> appendText(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id, @NonNull String delta) {
        return VoiceTurnLedger.appendAssistantText(turns, id, delta);
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> finalizeTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @Nullable String id) {
        return VoiceTurnLedger.finalizeTurn(turns, id);
    }
}
