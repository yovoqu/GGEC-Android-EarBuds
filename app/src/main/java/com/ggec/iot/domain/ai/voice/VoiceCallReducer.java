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

    /** 原生全双工下行语音停顿多久视为助手本段话结束，回到聆听。 */
    private static final long LIVE_OUTPUT_IDLE_MS = 550L;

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
            @Nullable String userTurnId) {

        public Model {
            turns = List.copyOf(turns);
            level = Math.max(0f, Math.min(1f, level));
            duplex = Objects.requireNonNull(duplex, "duplex");
            audioRoute = Objects.requireNonNull(audioRoute, "audioRoute");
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
                    false, false, 0, duplex, false, -1, audioRoute, false, null);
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
                    nativeFullDuplex, userTurnId);
        }

        @NonNull
        public Model withAudioRoute(@NonNull AiAudioRouteSnapshot nextRoute) {
            return new Model(state, turns, level, failure, assistantTurnId, audioMicros,
                    playbackSampleRateHz, micMuted, playbackStarted, turnsCreated,
                    duplex, uplinkEnabled, pendingUserIndex, nextRoute,
                    nativeFullDuplex, userTurnId);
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

        if (event instanceof VoiceCallEvent.UserTranscriptDelta userDelta) {
            if (linkNotOpen(model)) {
                return same(model);
            }
            String delta = userDelta.delta();
            if (delta.isEmpty()) {
                return same(model);
            }
            List<AiVoiceSnapshot.Turn> turns = model.turns();
            String assistantId = model.assistantTurnId();
            if (assistantId != null) {
                turns = finalizeTurn(turns, assistantId);
                assistantId = null;
            }
            String userId = model.userTurnId();
            int created = model.turnsCreated();
            if (userId == null) {
                created++;
                userId = userDelta.itemId() != null && !userDelta.itemId().isBlank()
                        ? userDelta.itemId()
                        : "user-" + created;
                turns = appendUserTurn(turns, userId, delta, now);
            } else {
                Optional<List<AiVoiceSnapshot.Turn>> appended = appendUserText(turns, userId, delta);
                if (appended.isPresent()) {
                    turns = appended.get();
                } else {
                    created++;
                    userId = userDelta.itemId() != null && !userDelta.itemId().isBlank()
                            ? userDelta.itemId()
                            : "user-" + created;
                    turns = appendUserTurn(turns, userId, delta, now);
                }
            }
            Model next = new Model(model.state(), turns, model.level(), model.failure(),
                    assistantId, model.audioMicros(), model.playbackSampleRateHz(),
                    model.micMuted(), model.playbackStarted(), created, model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    model.nativeFullDuplex(), userId);
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.AssistantText text) {
            if (linkNotOpen(model)) {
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
            Model next = new Model(state, turns, model.level(), model.failure(), turnId,
                    model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                    model.playbackStarted(), created, model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    false, null);
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.AssistantAudio audio) {
            if (linkNotOpen(model)) {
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
            Model next = new Model(state, model.turns(), model.level(), model.failure(),
                    model.assistantTurnId(), model.audioMicros() + chunkMicros, rate,
                    model.micMuted(), true, model.turnsCreated(), model.duplex(),
                    model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                    false, model.userTurnId());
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
            Model next = new Model(VoiceCallState.LISTENING,
                    finalizeTurn(model.turns(), model.assistantTurnId()), 0f, null, null, 0L,
                    model.playbackSampleRateHz(), model.micMuted(), model.playbackStarted(),
                    model.turnsCreated(), model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    true, model.userTurnId());
            effects.add(new VoiceCallEffect.Publish());
            next = addGateEffect(model, next, effects);
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.ResponseDone) {
            List<AiVoiceSnapshot.Turn> turns = finalizeTurn(model.turns(), model.assistantTurnId());
            if (model.audioMicros() > 0L) {
                long playbackMillis = (model.audioMicros() + 999L) / 1_000L;
                Model next = new Model(VoiceCallState.DRAINING, turns, 0f, model.failure(), null,
                        model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                        model.playbackStarted(), model.turnsCreated(), model.duplex(),
                        model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                        model.nativeFullDuplex(), model.userTurnId());
                effects.add(new VoiceCallEffect.ScheduleDrain(playbackMillis + DRAIN_TAIL_MS));
                effects.add(new VoiceCallEffect.Publish());
                return new Transition(next, effects);
            }
            Model next = new Model(VoiceCallState.LISTENING, turns, 0f, null, null, 0L,
                    model.playbackSampleRateHz(), model.micMuted(), model.playbackStarted(),
                    model.turnsCreated(), model.duplex(), model.uplinkEnabled(),
                    model.pendingUserIndex(), model.audioRoute(),
                    model.nativeFullDuplex(), model.userTurnId());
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
                            model.nativeFullDuplex(), model.userTurnId());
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
                    model.nativeFullDuplex(), model.userTurnId());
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
                    model.nativeFullDuplex(), null);
            effects.add(new VoiceCallEffect.Publish());
            return new Transition(next, effects);
        }

        if (event instanceof VoiceCallEvent.SetMicMuted muteEvent) {
            float level = muteEvent.micMuted() ? 0f : model.level();
            Model next = new Model(model.state(), model.turns(), level, model.failure(),
                    model.assistantTurnId(), model.audioMicros(), model.playbackSampleRateHz(),
                    muteEvent.micMuted(), model.playbackStarted(), model.turnsCreated(),
                    model.duplex(), model.uplinkEnabled(), model.pendingUserIndex(),
                    model.audioRoute(), model.nativeFullDuplex(), model.userTurnId());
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

        return same(model);
    }

    @NonNull
    private static Transition reduceLiveAssistantText(
            @NonNull Model model,
            @NonNull String delta,
            long now,
            @NonNull List<VoiceCallEffect> effects) {
        List<AiVoiceSnapshot.Turn> baseTurns = model.userTurnId() != null
                ? finalizeTurn(model.turns(), model.userTurnId())
                : model.turns();
        String turnId = model.assistantTurnId();
        int created = model.turnsCreated();
        List<AiVoiceSnapshot.Turn> turns;
        if (turnId != null) {
            Optional<List<AiVoiceSnapshot.Turn>> appended = appendText(baseTurns, turnId, delta);
            if (appended.isEmpty()) {
                return fail(model, AiFailureKind.PROTOCOL);
            }
            turns = appended.get();
        } else if (model.userTurnId() == null
                && model.state() == VoiceCallState.LISTENING
                && !baseTurns.isEmpty()
                && !baseTurns.get(baseTurns.size() - 1).user()) {
            // 原生全双工尾部字幕可能略晚于音频停顿到达：直接追加到上一条已定稿助手回合，不进 THINKING，也不锁上行或触发 15 秒超时。
            String lastAssistantId = baseTurns.get(baseTurns.size() - 1).id();
            Optional<List<AiVoiceSnapshot.Turn>> appended =
                    appendText(baseTurns, lastAssistantId, delta);
            if (appended.isEmpty()) {
                return fail(model, AiFailureKind.PROTOCOL);
            }
            turns = appended.get();
        } else {
            created++;
            turnId = "turn-" + created;
            turns = appendTurn(baseTurns, turnId, delta, now);
        }
        Model next = new Model(model.state(), turns, model.level(), model.failure(), turnId,
                model.audioMicros(), model.playbackSampleRateHz(), model.micMuted(),
                model.playbackStarted(), created, model.duplex(), model.uplinkEnabled(),
                model.pendingUserIndex(), model.audioRoute(), true, null);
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
                    true, model.userTurnId());
            return new Transition(next, effects);
        }
        boolean finalizedUser = model.userTurnId() != null;
        List<AiVoiceSnapshot.Turn> turns = finalizedUser
                ? finalizeTurn(model.turns(), model.userTurnId())
                : model.turns();
        long samples = audio.pcm16().length / 2L;
        long chunkMillis = (samples * 1_000L + rate - 1L) / rate;
        Model next = new Model(VoiceCallState.SPEAKING, turns, model.level(), model.failure(),
                model.assistantTurnId(), model.audioMicros(), rate,
                model.micMuted(), true, model.turnsCreated(), model.duplex(),
                model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                true, null);
        effects.add(new VoiceCallEffect.ScheduleOutputIdle(chunkMillis + LIVE_OUTPUT_IDLE_MS));
        if (model.state() != VoiceCallState.SPEAKING || finalizedUser) {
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
        Model next = new Model(VoiceCallState.LISTENING,
                finalizeTurn(model.turns(), model.assistantTurnId()), 0f, model.failure(),
                null, 0L, model.playbackSampleRateHz(), model.micMuted(),
                model.playbackStarted(), model.turnsCreated(), model.duplex(),
                model.uplinkEnabled(), model.pendingUserIndex(), model.audioRoute(),
                model.nativeFullDuplex(), model.userTurnId());
        effects.add(new VoiceCallEffect.Publish());
        next = addGateEffect(model, next, effects);
        return new Transition(next, effects);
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
                model.nativeFullDuplex(), model.userTurnId());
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
                -1, base.audioRoute(), base.nativeFullDuplex(), null);
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> finalizeActiveTurns(
            @NonNull List<AiVoiceSnapshot.Turn> turns,
            @Nullable String assistantTurnId,
            @Nullable String userTurnId) {
        List<AiVoiceSnapshot.Turn> next = finalizeTurn(turns, assistantTurnId);
        return finalizeTurn(next, userTurnId);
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
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        next.add(new AiVoiceSnapshot.Turn(id, false, text, false, now));
        return next;
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> appendUserTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        next.add(new AiVoiceSnapshot.Turn(id, true, text, false, now));
        return next;
    }

    @NonNull
    private static Optional<List<AiVoiceSnapshot.Turn>> appendUserText(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id, @NonNull String delta) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        for (int i = 0; i < next.size(); i++) {
            AiVoiceSnapshot.Turn turn = next.get(i);
            if (turn.id().equals(id) && turn.user()) {
                next.set(i, new AiVoiceSnapshot.Turn(id, true, turn.text() + delta,
                        false, turn.atMillis()));
                return Optional.of(next);
            }
        }
        return Optional.empty();
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> insertUserTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now,
            int pendingUserIndex, @Nullable String assistantTurnId) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        for (int i = 0; i < next.size(); i++) {
            AiVoiceSnapshot.Turn existing = next.get(i);
            if (existing.id().equals(id)) {
                next.set(i, new AiVoiceSnapshot.Turn(id, true, text, true, existing.atMillis()));
                return next;
            }
        }
        AiVoiceSnapshot.Turn turn = new AiVoiceSnapshot.Turn(id, true, text, true, now);
        if (pendingUserIndex >= 0) {
            int insertAt = Math.min(pendingUserIndex, next.size());
            next.add(insertAt, turn);
            return next;
        }
        if (assistantTurnId != null) {
            for (int i = 0; i < next.size(); i++) {
                if (next.get(i).id().equals(assistantTurnId)) {
                    next.add(i, turn);
                    return next;
                }
            }
        }
        next.add(turn);
        return next;
    }

    @NonNull
    private static Optional<List<AiVoiceSnapshot.Turn>> appendText(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id, @NonNull String delta) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        for (int i = 0; i < next.size(); i++) {
            AiVoiceSnapshot.Turn turn = next.get(i);
            if (turn.id().equals(id) && !turn.user()) {
                next.set(i, new AiVoiceSnapshot.Turn(id, false, turn.text() + delta,
                        turn.finalTranscript(), turn.atMillis()));
                return Optional.of(next);
            }
        }
        return Optional.empty();
    }

    @NonNull
    private static List<AiVoiceSnapshot.Turn> finalizeTurn(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @Nullable String id) {
        if (id == null) {
            return turns;
        }
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        for (int i = 0; i < next.size(); i++) {
            AiVoiceSnapshot.Turn turn = next.get(i);
            if (turn.id().equals(id) && !turn.finalTranscript()) {
                next.set(i, new AiVoiceSnapshot.Turn(id, turn.user(), turn.text(), true,
                        turn.atMillis()));
                return next;
            }
        }
        return turns;
    }
}
