package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 语音通话字幕与文本对话流共用的纯 Java 无状态工具时间线投影器（单一真源）：
 * <ul>
 *   <li>{@link AiProcessDisplayMode#DEFAULT}：将连续的 {@link AgentToolPresentation.WorkflowStep}
 *       （含拍照类多模态工具）折叠为一个 {@link AgentToolPresentation.WorkflowSummary}，并按顺序保留全部媒体附件；</li>
 *   <li>{@link AiProcessDisplayMode#DETAILED}：1:1 透传每一个具象 {@link AgentToolPresentation.WorkflowStep}
 *       及其各自携带的媒体附件。</li>
 * </ul>
 */
public final class AgentToolTimelineProjector {

    public static final String TOOL_SUMMARY_ID_PREFIX = "tool_summary:";

    @FunctionalInterface
    public interface SummaryFactory<R> {
        @NonNull
        R create(@NonNull String summaryId, @NonNull AgentToolPresentation.WorkflowSummary summary);
    }

    private AgentToolTimelineProjector() {
    }

    @NonNull
    public static <T, R> List<R> project(
            @NonNull List<T> source,
            @NonNull AiProcessDisplayMode displayMode,
            @NonNull Function<T, String> idExtractor,
            @NonNull Function<T, AgentToolPresentation> toolPresentationExtractor,
            @NonNull BiFunction<T, Integer, R> itemMapper,
            @NonNull SummaryFactory<R> summaryFactory) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(displayMode, "displayMode");
        Objects.requireNonNull(idExtractor, "idExtractor");
        Objects.requireNonNull(toolPresentationExtractor, "toolPresentationExtractor");
        Objects.requireNonNull(itemMapper, "itemMapper");
        Objects.requireNonNull(summaryFactory, "summaryFactory");

        if (source.isEmpty()) {
            return List.of();
        }

        List<R> projected = new ArrayList<>(source.size());
        String pendingGroupFirstId = null;
        List<AgentToolTraceView> pendingTraces = null;

        for (int i = 0; i < source.size(); i++) {
            T item = source.get(i);
            AgentToolPresentation presentation = toolPresentationExtractor.apply(item);
            if (displayMode == AiProcessDisplayMode.DEFAULT
                    && presentation instanceof AgentToolPresentation.WorkflowStep step) {
                if (pendingTraces == null) {
                    pendingGroupFirstId = Objects.requireNonNull(idExtractor.apply(item), "itemId");
                    pendingTraces = new ArrayList<>();
                }
                pendingTraces.add(step.trace());
                continue;
            }

            if (pendingTraces != null) {
                projected.add(buildSummary(pendingGroupFirstId, pendingTraces, summaryFactory));
                pendingGroupFirstId = null;
                pendingTraces = null;
            }

            R mapped = itemMapper.apply(item, i);
            if (mapped != null) {
                projected.add(mapped);
            }
        }

        if (pendingTraces != null) {
            projected.add(buildSummary(pendingGroupFirstId, pendingTraces, summaryFactory));
        }

        return List.copyOf(projected);
    }

    @NonNull
    private static <R> R buildSummary(
            @NonNull String firstItemId,
            @NonNull List<AgentToolTraceView> traces,
            @NonNull SummaryFactory<R> summaryFactory) {
        AgentToolPresentation.WorkflowSummary summary = AgentToolPresentation.summarize(traces);
        return summaryFactory.create(TOOL_SUMMARY_ID_PREFIX + firstItemId, summary);
    }
}
