package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 单条会话的不可变细粒度过程活动快照（覆盖快脑实时流与慢脑文本循环的全部中间状态）。
 */
public record SessionActivitySnapshot(
        @NonNull TurnActivityStage stage,
        @NonNull List<ActiveToolExecution> activeTools,
        @NonNull MediaTransferState mediaTransfer,
        @Nullable String liveReasoningText,
        @Nullable String detail,
        long stageEnteredAtMs) {

    public static final SessionActivitySnapshot IDLE = new SessionActivitySnapshot(
            TurnActivityStage.IDLE, List.of(), MediaTransferState.IDLE, null, null, 0L);

    public SessionActivitySnapshot {
        Objects.requireNonNull(stage, "stage");
        activeTools = List.copyOf(Objects.requireNonNull(activeTools, "activeTools"));
        Objects.requireNonNull(mediaTransfer, "mediaTransfer");
    }

    @NonNull
    public static SessionActivitySnapshot ofStage(@NonNull TurnActivityStage stage, long nowMs) {
        return new SessionActivitySnapshot(stage, List.of(), MediaTransferState.IDLE, null, null, nowMs);
    }

    @Nullable
    public ActiveToolExecution primaryTool() {
        return activeTools.isEmpty() ? null : activeTools.get(0);
    }

    @Nullable
    public String primaryToolName() {
        ActiveToolExecution primary = primaryTool();
        return primary != null ? primary.toolName() : null;
    }

    public boolean hasActiveTools() {
        return !activeTools.isEmpty();
    }
}
