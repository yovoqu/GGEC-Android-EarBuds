package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.Guardrail;

import java.util.List;

/**
 * 护栏评估函数式适配口（隔离 Agent Core 与具体安全引擎实现类，零跨包耦合）。
 */
@FunctionalInterface
public interface GuardrailEvaluator {

    GuardrailEvaluator PASS_THROUGH = (guardrailIds, context) -> Guardrail.Result.Allow.PASS;

    @NonNull
    Guardrail.Result evaluate(
            @NonNull List<String> guardrailIds,
            @NonNull Guardrail.Context context);
}
