package com.yovo.biz_agent.internal.kernel.orchestration;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Google ADK / LangGraph 风格确定性多 Agent 组合编排原语：
 * - Sequential：顺序流水线（前一步输出进入共享 state 供下一步读取）
 * - Parallel：并发 Fan-Out / Fan-In（多步并行执行并合并状态）
 * - Loop：Maker-Checker 迭代优化循环（受 maxIterations 强约束防死循环）
 */
public final class CompositeAgents {

    @FunctionalInterface
    public interface Step {
        @NonNull
        Map<String, Object> execute(@NonNull Map<String, Object> state);
    }

    private CompositeAgents() {
    }

    @NonNull
    public static Map<String, Object> runSequential(
            @NonNull List<Step> steps,
            @NonNull Map<String, Object> initialState) {
        Map<String, Object> state = new LinkedHashMap<>(initialState);
        for (Step step : steps) {
            Map<String, Object> delta = step.execute(Map.copyOf(state));
            state.putAll(delta);
        }
        return Map.copyOf(state);
    }

    @NonNull
    public static Map<String, Object> runParallel(
            @NonNull List<Step> steps,
            @NonNull Map<String, Object> initialState,
            @NonNull Executor executor,
            @NonNull Function<List<Map<String, Object>>, Map<String, Object>> reducer) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(reducer, "reducer");
        Map<String, Object> snapshot = Map.copyOf(initialState);
        List<CompletableFuture<Map<String, Object>>> futures = new ArrayList<>(steps.size());
        for (Step step : steps) {
            futures.add(CompletableFuture.supplyAsync(() -> step.execute(snapshot), executor));
        }
        List<Map<String, Object>> results = new ArrayList<>(steps.size());
        for (CompletableFuture<Map<String, Object>> f : futures) {
            results.add(f.join());
        }
        Map<String, Object> merged = new LinkedHashMap<>(initialState);
        merged.putAll(reducer.apply(results));
        return Map.copyOf(merged);
    }

    @NonNull
    public static Map<String, Object> runLoop(
            @NonNull Step body,
            @NonNull Predicate<Map<String, Object>> exitCondition,
            int maxIterations,
            @NonNull Map<String, Object> initialState) {
        int limit = Math.max(1, maxIterations);
        Map<String, Object> state = new LinkedHashMap<>(initialState);
        for (int i = 0; i < limit; i++) {
            state.put("_iteration", i);
            Map<String, Object> delta = body.execute(Map.copyOf(state));
            state.putAll(delta);
            if (exitCondition.test(Map.copyOf(state))) {
                break;
            }
        }
        return Map.copyOf(state);
    }
}
