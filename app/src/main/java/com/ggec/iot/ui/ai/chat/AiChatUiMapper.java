package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageFailure;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.ui.ai.common.AiFormat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 把领域侧 {@link AgentTextView} 翻译成界面状态。纯函数无副作用。
 */
public final class AiChatUiMapper {

    public AiChatUiState map(AgentTextView state, Map<String, Boolean> reasoningOverrides) {
        return map(state, reasoningOverrides, "", List.of());
    }

    public AiChatUiState map(
            @NonNull AgentTextView state,
            @NonNull Map<String, Boolean> reasoningOverrides,
            @NonNull String draft,
            @NonNull List<AgentPendingApproval> pendingApprovals) {
        List<AiMessage> messages = state.conversation().messages();
        List<AiMessageUi> items = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            items.add(map(messages.get(i), i == messages.size() - 1, state, reasoningOverrides));
        }
        AiActiveModel model = state.model();
        String label = model == null ? ""
                : model.platform().name() + AiFormat.SEPARATOR + model.model().name();
        return new AiChatUiState(
                state.loaded(),
                items,
                welcome(state),
                new AiChatUiState.Composer(state.ready(), state.generating(), model == null ? null : label),
                draft,
                pendingApprovals,
                state.storageFailed(),
                state.voiceReady());
    }

    private static AiChatUiState.Welcome welcome(AgentTextView state) {
        if (!state.loaded() || !state.conversation().empty()) {
            return AiChatUiState.Welcome.NONE;
        }
        return switch (state.readiness()) {
            case NO_PLATFORM -> AiChatUiState.Welcome.NEEDS_PLATFORM;
            case NO_MODEL -> AiChatUiState.Welcome.NEEDS_MODEL;
            case READY -> AiChatUiState.Welcome.SUGGESTIONS;
        };
    }

    private static AiMessageUi map(AiMessage message, boolean last, AgentTextView state,
                                   Map<String, Boolean> reasoningOverrides) {
        boolean streaming = message.status() == AiMessageStatus.STREAMING;
        boolean showReasoning = state.preferences().showReasoning() && message.reasoning() != null;
        Boolean override = reasoningOverrides.get(message.id());
        boolean expanded = override != null ? override : streaming && message.text().isEmpty();
        AiMessageUi.Notice notice = notice(message);
        boolean canRegenerate = last && !message.user() && !state.generating() && state.ready();
        AiMessageFailure failure = message.failure();
        return new AiMessageUi(
                message.id(),
                message.user(),
                message.text(),
                showReasoning ? message.reasoning() : null,
                expanded,
                streaming,
                notice,
                failure == null ? null : failure.kind(),
                message.modelLabel() == null ? "" : message.modelLabel(),
                message.elapsedMillis(),
                message.usage() == null ? 0 : message.usage().outputTokens(),
                canRegenerate,
                canRegenerate && notice == AiMessageUi.Notice.TRUNCATED,
                !state.generating());
    }

    private static AiMessageUi.Notice notice(AiMessage message) {
        if (message.user()) {
            return AiMessageUi.Notice.NONE;
        }
        return switch (message.status()) {
            case STREAMING -> AiMessageUi.Notice.NONE;
            case ERROR -> AiMessageUi.Notice.ERROR;
            case STOPPED -> AiMessageUi.Notice.STOPPED;
            case COMPLETE -> {
                if (message.finishReason() == AiFinishReason.LENGTH) {
                    yield AiMessageUi.Notice.TRUNCATED;
                }
                if (message.finishReason() == AiFinishReason.FILTERED) {
                    yield AiMessageUi.Notice.FILTERED;
                }
                yield message.blank() ? AiMessageUi.Notice.EMPTY : AiMessageUi.Notice.NONE;
            }
        };
    }
}
