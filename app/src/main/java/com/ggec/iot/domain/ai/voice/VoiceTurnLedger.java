package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 语音通话字幕回合账本（纯函数、不可变列表操作）：
 * 收拢用户/助手回合的追加、流式增量拼接、按 {@code itemId} 原地回填与定稿逻辑，
 * 使 {@link VoiceCallReducer} 专注于通话阶段与副作用迁移。
 */
final class VoiceTurnLedger {

    private VoiceTurnLedger() {
    }

    static boolean hasTurnId(@NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id) {
        for (AiVoiceSnapshot.Turn turn : turns) {
            if (turn.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    static List<AiVoiceSnapshot.Turn> appendAssistant(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        next.add(new AiVoiceSnapshot.Turn(id, false, text, false, now));
        return next;
    }

    @NonNull
    static List<AiVoiceSnapshot.Turn> appendUser(
            @NonNull List<AiVoiceSnapshot.Turn> turns, @NonNull String id,
            @NonNull String text, long now) {
        List<AiVoiceSnapshot.Turn> next = new ArrayList<>(turns);
        next.add(new AiVoiceSnapshot.Turn(id, true, text, false, now));
        return next;
    }

    @NonNull
    static Optional<List<AiVoiceSnapshot.Turn>> appendUserText(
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
    static List<AiVoiceSnapshot.Turn> insertUserTurn(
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
    static Optional<List<AiVoiceSnapshot.Turn>> appendAssistantText(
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
    static List<AiVoiceSnapshot.Turn> finalizeTurn(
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

    @NonNull
    static List<AiVoiceSnapshot.Turn> finalizeActiveTurns(
            @NonNull List<AiVoiceSnapshot.Turn> turns,
            @Nullable String assistantTurnId,
            @Nullable String userTurnId) {
        List<AiVoiceSnapshot.Turn> next = finalizeTurn(turns, assistantTurnId);
        return finalizeTurn(next, userTurnId);
    }
}
