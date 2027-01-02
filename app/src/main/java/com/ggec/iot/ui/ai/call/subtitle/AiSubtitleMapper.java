package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentToolTimelineProjector;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import java.util.List;

/**
 * 领域模型 -> 表现层字幕数据映射器 (Domain to UI Mapper)。
 *
 * <p>纯函数无状态转换，工具分组折叠逻辑统一委托 {@link AgentToolTimelineProjector}：
 * <ul>
 *   <li>{@link AiProcessDisplayMode#DEFAULT}：将连续工具步骤（含拍照工具）收敛为单一 {@code WorkflowSummary}（聚合媒体附件）；</li>
 *   <li>{@link AiProcessDisplayMode#DETAILED}：逐轮保留每一个具象 {@code WorkflowStep} 及其媒体附件。</li>
 * </ul>
 */
public final class AiSubtitleMapper {

    private AiSubtitleMapper() {}

    @NonNull
    public static List<AiSubtitleItem> fromAgentTurns(@NonNull List<AgentTurnView> turns) {
        return fromAgentTurns(turns, AiProcessDisplayMode.defaultMode());
    }

    @NonNull
    public static List<AiSubtitleItem> fromAgentTurns(
            @NonNull List<AgentTurnView> turns,
            @NonNull AiProcessDisplayMode displayMode) {
        return AgentToolTimelineProjector.project(
                turns,
                displayMode,
                AgentTurnView::id,
                turn -> turn.role() == AiRole.TOOL ? turn.toolPresentation() : null,
                (turn, index) -> {
                    String normalized = normalizeText(turn.text(), turn.finalTranscript());
                    if (normalized.isEmpty() && !turn.hasImage() && !turn.hasToolPresentation()) {
                        return null;
                    }
                    AiSubtitleItem.Speaker speaker = switch (turn.role()) {
                        case USER -> AiSubtitleItem.Speaker.USER;
                        case TOOL -> AiSubtitleItem.Speaker.TOOL;
                        case ASSISTANT -> AiSubtitleItem.Speaker.AI;
                    };
                    return new AiSubtitleItem(
                            turn.id(),
                            speaker,
                            normalized,
                            turn.finalTranscript(),
                            turn.imageBytes(),
                            turn.imageMimeType(),
                            turn.toolPresentation(),
                            turn.origin());
                },
                (summaryId, summary) -> new AiSubtitleItem(
                        summaryId,
                        AiSubtitleItem.Speaker.TOOL,
                        "",
                        !summary.isActive(),
                        null,
                        null,
                        summary,
                        AiMessageOrigin.TOOL_EXECUTION));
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
