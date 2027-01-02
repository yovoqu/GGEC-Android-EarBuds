package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTimelineProjector;
import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageFailure;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.ui.ai.common.AiFormat;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把领域侧 {@link AgentTextView} 翻译成界面状态。纯函数无副作用，
 * 工具分组折叠逻辑统一委托 {@link AgentToolTimelineProjector}：
 * <ul>
 *   <li>{@link AiProcessDisplayMode#DEFAULT}：将连续工具步骤（含拍照工具）收敛为单一 {@code WorkflowSummary}（聚合媒体附件）；</li>
 *   <li>{@link AiProcessDisplayMode#DETAILED}：逐轮输出每一个具象 {@code WorkflowStep} 及其媒体附件。</li>
 * </ul>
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
        AiProcessDisplayMode displayMode = state.preferences().processDisplayMode();
        int lastIndex = messages.size() - 1;

        List<AiMessageUi> items = AgentToolTimelineProjector.project(
                messages,
                displayMode,
                AiMessage::id,
                message -> message.role() == AiRole.TOOL ? message.toolPresentation() : null,
                (message, index) -> map(message, index == lastIndex, state, reasoningOverrides),
                (summaryId, summary) -> new AiMessageUi(
                        summaryId,
                        AiRole.TOOL,
                        false,
                        "",
                        null,
                        false,
                        summary.isActive(),
                        AiMessageUi.Notice.NONE,
                        null,
                        "",
                        summary.totalDurationMs(),
                        0,
                        false,
                        false,
                        false,
                        null,
                        null,
                        summary,
                        AiMessageOrigin.TOOL_EXECUTION));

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
                state.voiceReady(),
                state.activityView(),
                state.dualBrain());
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
        boolean streaming = message.status() == AiMessageStatus.STREAMING
                || (message.toolPresentation() instanceof AgentToolPresentation.WorkflowStep step
                && step.trace().isActive());
        boolean showReasoning = state.preferences().showReasoning() && message.reasoning() != null;
        Boolean override = reasoningOverrides.get(message.id());
        boolean expanded = override != null ? override : streaming && message.text().isEmpty();
        AiMessageUi.Notice notice = notice(message);
        boolean isTool = message.role() == AiRole.TOOL;
        AiMessageOrigin origin = message.origin();
        boolean canRegenerate = last
                && origin == AiMessageOrigin.CONVERSATION
                && !message.user()
                && !isTool
                && !state.generating()
                && state.ready();
        AiMessageFailure failure = message.failure();
        String displayLabel = sanitizeModelLabel(message.modelLabel(), isTool, origin);
        return new AiMessageUi(
                message.id(),
                message.role(),
                message.user(),
                message.text(),
                showReasoning ? message.reasoning() : null,
                expanded,
                streaming,
                notice,
                failure == null ? null : failure.kind(),
                displayLabel,
                message.elapsedMillis(),
                message.usage() == null ? 0 : message.usage().outputTokens(),
                canRegenerate,
                canRegenerate && notice == AiMessageUi.Notice.TRUNCATED,
                !isTool && !state.generating(),
                message.imageBytes(),
                message.imageMimeType(),
                message.toolPresentation(),
                origin);
    }

    @NonNull
    private static String sanitizeModelLabel(
            @Nullable String rawLabel,
            boolean isTool,
            @NonNull AiMessageOrigin origin) {
        if (isTool
                || origin == AiMessageOrigin.PROACTIVE_COMPANION
                || origin == AiMessageOrigin.SYSTEM2_INSIGHT) {
            return "";
        }
        if (rawLabel == null) {
            return "";
        }
        String trimmed = rawLabel.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("proactive:")
                || lower.equals("system 2 reasoner")
                || lower.equals("proactive_companion")) {
            return "";
        }
        return trimmed;
    }

    private static AiMessageUi.Notice notice(AiMessage message) {
        if (message.user() || message.role() == AiRole.TOOL) {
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
