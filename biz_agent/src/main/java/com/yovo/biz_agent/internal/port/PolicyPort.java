package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.policy.PolicyPhase;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.Objects;

/**
 * 一等策略治理引擎端口：统一收敛全局开关、网络可达性、护栏链、零信任风险评估、HITL 策略、脱敏与结构化审计。
 */
public interface PolicyPort {

    /** 策略评估链路上下文。 */
    record PolicyContext(
            @Nullable String traceId,
            @Nullable String runId,
            @Nullable String sessionId,
            @NonNull String agentId) {
        public PolicyContext {
            Objects.requireNonNull(agentId, "agentId");
        }
    }

    @NonNull
    PolicyVerdict evaluateInput(
            @NonNull PolicyContext context,
            @NonNull String text,
            @NonNull List<String> guardrailIds);

    @NonNull
    PolicyVerdict evaluateToolCall(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull ToolPolicy policy,
            @NonNull String argsJson,
            @NonNull List<String> guardrailIds);

    /**
     * 仅评估工具参数（含全局开关/网络可达性与 {@code TOOL_INPUT} 护栏，不重复触发 HITL 挂起），
     * 用于人工审批修订参数后的二次策略校验。
     */
    @NonNull
    default PolicyVerdict evaluateToolArguments(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull String argsJson,
            @NonNull List<String> guardrailIds) {
        return PolicyVerdict.Allow.PASS;
    }

    @NonNull
    PolicyVerdict evaluateToolOutput(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull String outputJson,
            @NonNull List<String> guardrailIds);

    @NonNull
    PolicyVerdict evaluateModelOutput(
            @NonNull PolicyContext context,
            @NonNull String text,
            @NonNull List<String> guardrailIds);

    @NonNull
    String redactText(@NonNull String text);

    void recordAudit(
            @NonNull PolicyContext context,
            @NonNull PolicyPhase phase,
            @NonNull String subject,
            @NonNull String verdictKind,
            @Nullable String ruleId,
            @Nullable ToolRiskTier riskTier,
            @Nullable String detail);

    @NonNull
    List<PolicyAuditRecord> recentAudits();

    @NonNull
    default ToolRiskTier effectiveRiskTier(@NonNull ToolSpec spec) {
        return Objects.requireNonNull(spec, "spec").riskTier();
    }
}
