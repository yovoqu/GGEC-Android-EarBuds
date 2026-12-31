package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import java.util.ArrayList;
import java.util.List;

/**
 * 领域模型 -> 表现层字幕数据映射器 (Domain to UI Mapper)。
 *
 * <p>纯函数无状态转换，严格按 {@link AiProcessDisplayMode} 收敛工具调用过程：
 * <ul>
 *   <li>{@link AiProcessDisplayMode#DEFAULT}：将连续一轮或多轮 {@link AgentToolPresentation.WorkflowStep}
 *       合并为单一 {@link AgentToolPresentation.WorkflowSummary}（“工具调用中… / 工具调用完成”）；</li>
 *   <li>{@link AiProcessDisplayMode#DETAILED}：逐轮保留每一个 {@link AgentToolPresentation.WorkflowStep}，
 *       清晰呈现每一轮具体调用了什么工具动作；</li>
 *   <li>{@link AgentToolPresentation.MediaCapture}（拍照出图）在两档下均保留为简洁图片消息，不被吞并。</li>
 * </ul>
 */
public final class AiSubtitleMapper {

    private static final String TOOL_SUMMARY_ID_PREFIX = "tool_summary:";

    private AiSubtitleMapper() {}

    @NonNull
    public static List<AiSubtitleItem> fromAgentTurns(@NonNull List<AgentTurnView> turns) {
        return fromAgentTurns(turns, AiProcessDisplayMode.defaultMode());
    }

    @NonNull
    public static List<AiSubtitleItem> fromAgentTurns(
            @NonNull List<AgentTurnView> turns,
            @NonNull AiProcessDisplayMode displayMode) {
        if (turns.isEmpty()) {
            return List.of();
        }
        List<AiSubtitleItem> items = new ArrayList<>(turns.size());
        String pendingGroupFirstId = null;
        List<AgentToolTraceView> pendingTraces = null;

        for (AgentTurnView turn : turns) {
            if (displayMode == AiProcessDisplayMode.DEFAULT
                    && turn.role() == AiRole.TOOL
                    && turn.toolPresentation() instanceof AgentToolPresentation.WorkflowStep step) {
                if (pendingTraces == null) {
                    pendingGroupFirstId = turn.id();
                    pendingTraces = new ArrayList<>();
                }
                pendingTraces.add(step.trace());
                continue;
            }

            if (pendingTraces != null) {
                items.add(buildSummaryItem(pendingGroupFirstId, pendingTraces));
                pendingGroupFirstId = null;
                pendingTraces = null;
            }

            String normalized = normalizeText(turn.text(), turn.finalTranscript());
            if (normalized.isEmpty() && !turn.hasImage() && !turn.hasToolPresentation()) {
                continue;
            }
            AiSubtitleItem.Speaker speaker = switch (turn.role()) {
                case USER -> AiSubtitleItem.Speaker.USER;
                case TOOL -> AiSubtitleItem.Speaker.TOOL;
                case ASSISTANT -> AiSubtitleItem.Speaker.AI;
            };
            items.add(new AiSubtitleItem(
                    turn.id(),
                    speaker,
                    normalized,
                    turn.finalTranscript(),
                    turn.imageBytes(),
                    turn.imageMimeType(),
                    turn.toolPresentation()
            ));
        }

        if (pendingTraces != null) {
            items.add(buildSummaryItem(pendingGroupFirstId, pendingTraces));
        }

        return List.copyOf(items);
    }

    @NonNull
    private static AiSubtitleItem buildSummaryItem(
            @NonNull String firstTurnId,
            @NonNull List<AgentToolTraceView> traces) {
        AgentToolPresentation.WorkflowSummary summary = AgentToolPresentation.summarize(traces);
        return new AiSubtitleItem(
                TOOL_SUMMARY_ID_PREFIX + firstTurnId,
                AiSubtitleItem.Speaker.TOOL,
                "",
                !summary.isActive(),
                null,
                null,
                summary);
    }

    @NonNull
    private static String normalizeText(@NonNull String raw, boolean finalized) {
        int start = 0;
        int end = raw.length();
        while (start < end && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }
        if (finalized) {
            while (end > start && Character.isWhitespace(raw.charAt(end - 1))) {
                end--;
            }
        }
        return start == 0 && end == raw.length() ? raw : raw.substring(start, end);
    }
}
