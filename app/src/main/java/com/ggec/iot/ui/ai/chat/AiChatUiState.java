package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentPendingApproval;

import java.util.List;
import java.util.Objects;

/**
 * 对话页的整体不可变界面状态（含草稿、HITL 待审批队列、结构化中间活动态与双脑状态）。
 */
public record AiChatUiState(
        boolean loaded,
        @NonNull List<AiMessageUi> messages,
        @NonNull Welcome welcome,
        @NonNull Composer composer,
        @NonNull String draft,
        @NonNull List<AgentPendingApproval> pendingApprovals,
        boolean storageFailed,
        boolean voiceReady,
        @NonNull AgentActivityView activityView,
        @NonNull AgentDualBrainView dualBrain) {

    public enum Welcome {
        NONE,
        SUGGESTIONS,
        NEEDS_PLATFORM,
        NEEDS_MODEL
    }

    /**
     * @param modelChip 输入区上方的模型文字；为空表示还没有可用模型，那一行不显示
     */
    public record Composer(boolean enabled, boolean generating, @Nullable String modelChip) {
    }

    public AiChatUiState {
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        Objects.requireNonNull(welcome, "welcome");
        Objects.requireNonNull(composer, "composer");
        draft = draft == null ? "" : draft;
        pendingApprovals = List.copyOf(Objects.requireNonNull(pendingApprovals, "pendingApprovals"));
        Objects.requireNonNull(activityView, "activityView");
        Objects.requireNonNull(dualBrain, "dualBrain");
    }

    public AiChatUiState(
            boolean loaded,
            @NonNull List<AiMessageUi> messages,
            @NonNull Welcome welcome,
            @NonNull Composer composer,
            @NonNull String draft,
            @NonNull List<AgentPendingApproval> pendingApprovals,
            boolean storageFailed,
            boolean voiceReady) {
        this(loaded, messages, welcome, composer, draft, pendingApprovals, storageFailed, voiceReady,
                AgentActivityView.IDLE, AgentDualBrainView.EMPTY);
    }

    @NonNull
    public AiChatUiState withDraft(@NonNull String nextDraft) {
        return new AiChatUiState(loaded, messages, welcome, composer, nextDraft,
                pendingApprovals, storageFailed, voiceReady, activityView, dualBrain);
    }

    public static AiChatUiState empty() {
        return new AiChatUiState(false, List.of(), Welcome.NONE,
                new Composer(false, false, null), "", List.of(), false, false,
                AgentActivityView.IDLE, AgentDualBrainView.EMPTY);
    }
}
