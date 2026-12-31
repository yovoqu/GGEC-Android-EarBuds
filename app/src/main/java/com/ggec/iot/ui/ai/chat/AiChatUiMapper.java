package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageFailure;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.ui.ai.common.AiFormat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 把领域侧 {@link AgentTextView} 翻译成界面状态。纯函数无副作用：
 * <ul>
 *   <li>{@link AiProcessDisplayMode#DEFAULT}：将连续工具步骤收敛为单一 {@link AgentToolPresentation.WorkflowSummary}；</li>
 *   <li>{@link AiProcessDisplayMode#DETAILED}：逐轮输出每一个 {@link AgentToolPresentation.WorkflowStep}；</li>
 *   <li>{@link AgentToolPresentation.MediaCapture}（拍照出图）在两档下均独立保留为简洁图片消息。</li>
 * </ul>
 */
public final class AiChatUiMapper {

    private static final String TOOL_SUMMARY_ID_PREFIX = "tool_summary:";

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
        List<AiMessageUi> items = new ArrayList<>(messages.size());

        String pendingGroupFirstId = null;
        List<AgentToolTraceView> pendingTraces = null;

        for (int i = 0; i < messages.size(); i++) {
            AiMessage message = messages.get(i);
            if (displayMode == AiProcessDisplayMode.DEFAULT
                    && message.role() == AiRole.TOOL
                    && message.toolPresentation() instanceof AgentToolPresentation.WorkflowStep step) {
                if (pendingTraces == null) {
                    pendingGroupFirstId = message.id();
                    pendingTraces = new ArrayList<>();
                }
                pendingTraces.add(step.trace());
                continue;
            }

            if (pendingTraces != null) {
                items.add(buildSummaryMessage(pendingGroupFirstId, pendingTraces, state));
                pendingGroupFirstId = null;
                pendingTraces = null;
            }

            items.add(map(message, i == messages.size() - 1, state, reasoningOverrides));
        }

        if (pendingTraces != null) {
            items.add(buildSummaryMessage(pendingGroupFirstId, pendingTraces, state));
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
                state.voiceReady(),
                state.activityView(),
                state.dualBrain());
    }

    @NonNull
    private static AiMessageUi buildSummaryMessage(
            @NonNull String firstMessageId,
            @NonNull List<AgentToolTraceView> traces,
            @NonNull AgentTextView state) {
        AgentToolPresentation.WorkflowSummary summary = AgentToolPresentation.summarize(traces);
        return new AiMessageUi(
                TOOL_SUMMARY_ID_PREFIX + firstMessageId,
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
                !state.generating(),
                null,
                null,
                summary,
                state.preferences().processDisplayMode());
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
        boolean isTool = message.role() == AiRole.TOOL;
        boolean canRegenerate = last && !message.user() && !isTool && !state.generating() && state.ready();
        AiMessageFailure failure = message.failure();
        String displayLabel = isTool
                ? "工具调用结果"
                : (message.modelLabel() == null ? "" : message.modelLabel());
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
                !state.generating(),
                message.imageBytes(),
                message.imageMimeType(),
                message.toolPresentation(),
                state.preferences().processDisplayMode());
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
