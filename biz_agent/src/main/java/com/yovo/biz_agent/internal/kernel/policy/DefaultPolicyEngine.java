package com.yovo.biz_agent.internal.kernel.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.policy.PolicyPhase;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 一等策略治理引擎默认实现：
 * <ul>
 *   <li>通过注入的 {@code globalEnabledSupplier} 与 {@code networkAvailableSupplier} 跨输入、工具入参/出参、
 *       模型输出统一施加零旁路全局开关与离线阻断；</li>
 *   <li>统一整合 {@link GuardrailChain}、{@link SecretRedactor}、零信任有效风险底线与 {@link HitlPolicyEngine}；</li>
 *   <li>将每次阻断、审批要求、审批裁决与脱敏改写持久化至 {@link PolicyAuditStore} 并向 {@link AgentEventBus} 发射结构化审计事件。</li>
 * </ul>
 */
public final class DefaultPolicyEngine implements PolicyPort {

    private static final String TAG = "PolicyEngine";

    private final GuardrailChain guardrailChain;
    @Nullable
    private final HitlPolicyEngine hitlPolicyEngine;
    private final Supplier<Boolean> globalEnabledSupplier;
    private final Supplier<Boolean> networkAvailableSupplier;
    private final PolicyAuditStore auditStore;
    @Nullable
    private final AgentEventBus eventBus;
    private final AgentClock clock;
    private final AgentLogger logger;

    public DefaultPolicyEngine(
            @NonNull GuardrailChain guardrailChain,
            @Nullable HitlPolicyEngine hitlPolicyEngine,
            @NonNull Supplier<Boolean> globalEnabledSupplier,
            @NonNull Supplier<Boolean> networkAvailableSupplier,
            @Nullable AgentEventBus eventBus,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(
                guardrailChain,
                hitlPolicyEngine,
                globalEnabledSupplier,
                networkAvailableSupplier,
                new PolicyAuditStore(),
                eventBus,
                clock,
                logger);
    }

    public DefaultPolicyEngine(
            @NonNull GuardrailChain guardrailChain,
            @Nullable HitlPolicyEngine hitlPolicyEngine,
            @NonNull Supplier<Boolean> globalEnabledSupplier,
            @NonNull Supplier<Boolean> networkAvailableSupplier,
            @NonNull PolicyAuditStore auditStore,
            @Nullable AgentEventBus eventBus,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.hitlPolicyEngine = hitlPolicyEngine;
        this.globalEnabledSupplier = Objects.requireNonNull(globalEnabledSupplier, "globalEnabledSupplier");
        this.networkAvailableSupplier = Objects.requireNonNull(networkAvailableSupplier, "networkAvailableSupplier");
        this.auditStore = Objects.requireNonNull(auditStore, "auditStore");
        this.eventBus = eventBus;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public PolicyAuditStore auditStore() {
        return auditStore;
    }

    @NonNull
    @Override
    public ToolRiskTier effectiveRiskTier(@NonNull ToolSpec spec) {
        Objects.requireNonNull(spec, "spec");
        return hitlPolicyEngine != null ? hitlPolicyEngine.effectiveRiskTier(spec) : spec.riskTier();
    }

    @NonNull
    @Override
    public PolicyVerdict evaluateInput(
            @NonNull PolicyContext context,
            @NonNull String text,
            @NonNull List<String> guardrailIds) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(guardrailIds, "guardrailIds");

        PolicyVerdict.Deny gateDeny = checkRuntimeGates(context, PolicyPhase.INPUT, "user.input", null);
        if (gateDeny != null) {
            return gateDeny;
        }

        if (!guardrailIds.isEmpty()) {
            Guardrail.Result res = guardrailChain.evaluateChain(
                    guardrailIds,
                    new Guardrail.Context(
                            Guardrail.Phase.INPUT,
                            context.agentId(),
                            context.sessionId(),
                            text,
                            isGlobalEnabled(),
                            isNetworkAvailable()));
            if (res instanceof Guardrail.Result.Block block) {
                String safeReason = SecretRedactor.redact(block.reason());
                recordAudit(context, PolicyPhase.INPUT, "user.input", "DENY", block.code(), null, safeReason);
                return new PolicyVerdict.Deny(block.code(), safeReason);
            }
            if (res instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                if (!allow.sanitizedText().equals(text)) {
                    recordAudit(context, PolicyPhase.INPUT, "user.input", "REDACT",
                            "GUARDRAIL_SANITIZED", null, "Input sanitized by guardrail");
                }
                return new PolicyVerdict.Allow(allow.sanitizedText());
            }
        }
        return PolicyVerdict.Allow.PASS;
    }

    @NonNull
    @Override
    public PolicyVerdict evaluateToolCall(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull ToolPolicy policy,
            @NonNull String argsJson,
            @NonNull List<String> guardrailIds) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(argsJson, "argsJson");
        Objects.requireNonNull(guardrailIds, "guardrailIds");

        ToolRiskTier effectiveRisk = effectiveRiskTier(spec);
        PolicyVerdict.Deny gateDeny = checkRuntimeGates(context, PolicyPhase.TOOL_INPUT, spec.name(), effectiveRisk);
        if (gateDeny != null) {
            return gateDeny;
        }

        if (policy.deniedToolNames().contains(spec.name())) {
            String reason = "Tool '" + spec.name() + "' is explicitly denied by policy";
            recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "DENY",
                    "TOOL_POLICY_DENIED", effectiveRisk, reason);
            return new PolicyVerdict.Deny("TOOL_POLICY_DENIED", reason);
        }
        if (effectiveRisk.ordinal() > policy.maxRiskTier().ordinal()) {
            String reason = "Tool '" + spec.name() + "' effective risk " + effectiveRisk
                    + " exceeds maxRiskTier " + policy.maxRiskTier();
            recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "DENY",
                    "TOOL_RISK_EXCEEDED", effectiveRisk, reason);
            return new PolicyVerdict.Deny("TOOL_RISK_EXCEEDED", reason);
        }

        PolicyVerdict argVerdict = evaluateToolInputGuardrails(context, spec, effectiveRisk, argsJson, guardrailIds);
        if (argVerdict instanceof PolicyVerdict.Deny) {
            return argVerdict;
        }
        String sanitizedArgs = argVerdict instanceof PolicyVerdict.Allow allow ? allow.sanitizedPayload() : null;

        if (hitlPolicyEngine != null) {
            String sessionKey = context.sessionId() != null ? context.sessionId() : "";
            HitlPolicyEngine.Evaluation eval = hitlPolicyEngine.evaluate(sessionKey, spec);
            if (eval instanceof HitlPolicyEngine.Evaluation.DeniedByPolicy denied) {
                recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "DENY",
                        "HITL_POLICY_DENIED", denied.effectiveRiskTier(), denied.reason());
                return new PolicyVerdict.Deny("HITL_POLICY_DENIED", denied.reason());
            }
            if (eval instanceof HitlPolicyEngine.Evaluation.RequiresApproval req) {
                String reason = "Tool '" + spec.name() + "' requires human approval (" + req.effectiveRiskTier() + ")";
                recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "REQUIRE_APPROVAL",
                        "HITL_REQUIRED", req.effectiveRiskTier(), reason);
                return new PolicyVerdict.RequireApproval(req.effectiveRiskTier(), reason);
            }
        } else if (effectiveRisk == ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL) {
            String reason = "Tool '" + spec.name() + "' requires human approval (" + effectiveRisk + ")";
            recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "REQUIRE_APPROVAL",
                    "HITL_REQUIRED", effectiveRisk, reason);
            return new PolicyVerdict.RequireApproval(effectiveRisk, reason);
        }

        return sanitizedArgs != null ? new PolicyVerdict.Allow(sanitizedArgs) : PolicyVerdict.Allow.PASS;
    }

    @NonNull
    @Override
    public PolicyVerdict evaluateToolArguments(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull String argsJson,
            @NonNull List<String> guardrailIds) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(argsJson, "argsJson");
        Objects.requireNonNull(guardrailIds, "guardrailIds");

        ToolRiskTier effectiveRisk = effectiveRiskTier(spec);
        PolicyVerdict.Deny gateDeny = checkRuntimeGates(context, PolicyPhase.TOOL_INPUT, spec.name(), effectiveRisk);
        if (gateDeny != null) {
            return gateDeny;
        }
        return evaluateToolInputGuardrails(context, spec, effectiveRisk, argsJson, guardrailIds);
    }

    @NonNull
    @Override
    public PolicyVerdict evaluateToolOutput(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull String outputJson,
            @NonNull List<String> guardrailIds) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(outputJson, "outputJson");
        Objects.requireNonNull(guardrailIds, "guardrailIds");

        ToolRiskTier effectiveRisk = effectiveRiskTier(spec);
        PolicyVerdict.Deny gateDeny = checkRuntimeGates(context, PolicyPhase.TOOL_OUTPUT, spec.name(), effectiveRisk);
        if (gateDeny != null) {
            return gateDeny;
        }

        String processed = SecretRedactor.redact(outputJson);
        boolean modified = !processed.equals(outputJson);
        if (modified) {
            recordAudit(context, PolicyPhase.TOOL_OUTPUT, spec.name(), "REDACT",
                    GuardrailChain.ID_SECRET_REDACTOR, effectiveRisk, "Secret redacted from tool output");
        }

        if (!guardrailIds.isEmpty()) {
            Guardrail.Result res = guardrailChain.evaluateChain(
                    guardrailIds,
                    new Guardrail.Context(
                            Guardrail.Phase.TOOL_OUTPUT,
                            context.agentId(),
                            context.sessionId(),
                            processed,
                            isGlobalEnabled(),
                            isNetworkAvailable()));
            if (res instanceof Guardrail.Result.Block block) {
                String safeReason = SecretRedactor.redact(block.reason());
                recordAudit(context, PolicyPhase.TOOL_OUTPUT, spec.name(), "DENY",
                        block.code(), effectiveRisk, safeReason);
                return new PolicyVerdict.Deny(block.code(), safeReason);
            }
            if (res instanceof Guardrail.Result.Allow allow
                    && allow.sanitizedText() != null
                    && !allow.sanitizedText().equals(processed)) {
                processed = allow.sanitizedText();
                modified = true;
                recordAudit(context, PolicyPhase.TOOL_OUTPUT, spec.name(), "REDACT",
                        "GUARDRAIL_SANITIZED", effectiveRisk, "Tool output sanitized by guardrail");
            }
        }
        return modified ? new PolicyVerdict.Allow(processed) : PolicyVerdict.Allow.PASS;
    }

    @NonNull
    @Override
    public PolicyVerdict evaluateModelOutput(
            @NonNull PolicyContext context,
            @NonNull String text,
            @NonNull List<String> guardrailIds) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(guardrailIds, "guardrailIds");

        PolicyVerdict.Deny gateDeny = checkRuntimeGates(context, PolicyPhase.MODEL_OUTPUT, "model.output", null);
        if (gateDeny != null) {
            return gateDeny;
        }

        String processed = SecretRedactor.redact(text);
        boolean modified = !processed.equals(text);
        if (modified) {
            recordAudit(context, PolicyPhase.MODEL_OUTPUT, "model.output", "REDACT",
                    GuardrailChain.ID_SECRET_REDACTOR, null, "Secret redacted from model output");
        }

        if (!guardrailIds.isEmpty()) {
            Guardrail.Result res = guardrailChain.evaluateChain(
                    guardrailIds,
                    new Guardrail.Context(
                            Guardrail.Phase.OUTPUT,
                            context.agentId(),
                            context.sessionId(),
                            processed,
                            isGlobalEnabled(),
                            isNetworkAvailable()));
            if (res instanceof Guardrail.Result.Block block) {
                String safeReason = SecretRedactor.redact(block.reason());
                recordAudit(context, PolicyPhase.MODEL_OUTPUT, "model.output", "DENY",
                        block.code(), null, safeReason);
                return new PolicyVerdict.Deny(block.code(), safeReason);
            }
            if (res instanceof Guardrail.Result.Allow allow
                    && allow.sanitizedText() != null
                    && !allow.sanitizedText().equals(processed)) {
                processed = allow.sanitizedText();
                modified = true;
                recordAudit(context, PolicyPhase.MODEL_OUTPUT, "model.output", "REDACT",
                        "GUARDRAIL_SANITIZED", null, "Model output sanitized by guardrail");
            }
        }
        return modified ? new PolicyVerdict.Allow(processed) : PolicyVerdict.Allow.PASS;
    }

    @NonNull
    @Override
    public String redactText(@NonNull String text) {
        return SecretRedactor.redact(Objects.requireNonNull(text, "text"));
    }

    @Override
    public void recordAudit(
            @NonNull PolicyContext context,
            @NonNull PolicyPhase phase,
            @NonNull String subject,
            @NonNull String verdictKind,
            @Nullable String ruleId,
            @Nullable ToolRiskTier riskTier,
            @Nullable String detail) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(verdictKind, "verdictKind");

        String safeDetail = detail != null ? SecretRedactor.redact(detail) : null;
        long now = clock.nowMs();
        String auditId = UUID.randomUUID().toString();
        PolicyAuditRecord record = new PolicyAuditRecord(
                auditId,
                context.traceId(),
                context.runId(),
                context.sessionId(),
                context.agentId(),
                phase,
                subject,
                verdictKind,
                ruleId,
                riskTier,
                safeDetail,
                now);
        auditStore.record(record);
        if ("DENY".equals(verdictKind) || "REQUIRE_APPROVAL".equals(verdictKind)) {
            logger.i(TAG, "Policy " + verdictKind + " phase=" + phase
                    + " subject=" + subject + " rule=" + ruleId);
        }
        if (eventBus != null) {
            String traceId = context.traceId() != null ? context.traceId() : auditId;
            eventBus.publish(new EventEnvelope<>(
                    auditId,
                    traceId,
                    TopicId.SYSTEM,
                    context.sessionId(),
                    context.agentId(),
                    now,
                    record));
        }
    }

    @NonNull
    @Override
    public List<PolicyAuditRecord> recentAudits() {
        return auditStore.snapshot();
    }

    @Nullable
    private PolicyVerdict.Deny checkRuntimeGates(
            @NonNull PolicyContext context,
            @NonNull PolicyPhase phase,
            @NonNull String subject,
            @Nullable ToolRiskTier riskTier) {
        if (!isGlobalEnabled()) {
            String reason = "AI service is disabled";
            recordAudit(context, phase, subject, "DENY", "GLOBAL_DISABLED", riskTier, reason);
            return new PolicyVerdict.Deny("GLOBAL_DISABLED", reason);
        }
        if (!isNetworkAvailable()) {
            String reason = "Network unavailable";
            recordAudit(context, phase, subject, "DENY", "NETWORK_OFFLINE", riskTier, reason);
            return new PolicyVerdict.Deny("NETWORK_OFFLINE", reason);
        }
        return null;
    }

    @NonNull
    private PolicyVerdict evaluateToolInputGuardrails(
            @NonNull PolicyContext context,
            @NonNull ToolSpec spec,
            @NonNull ToolRiskTier effectiveRisk,
            @NonNull String argsJson,
            @NonNull List<String> guardrailIds) {
        if (guardrailIds.isEmpty()) {
            return PolicyVerdict.Allow.PASS;
        }
        Guardrail.Result res = guardrailChain.evaluateChain(
                guardrailIds,
                new Guardrail.Context(
                        Guardrail.Phase.TOOL_INPUT,
                        context.agentId(),
                        context.sessionId(),
                        argsJson,
                        isGlobalEnabled(),
                        isNetworkAvailable()));
        if (res instanceof Guardrail.Result.Block block) {
            String safeReason = SecretRedactor.redact(block.reason());
            recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "DENY",
                    block.code(), effectiveRisk, safeReason);
            return new PolicyVerdict.Deny(block.code(), safeReason);
        }
        if (res instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
            if (!allow.sanitizedText().equals(argsJson)) {
                recordAudit(context, PolicyPhase.TOOL_INPUT, spec.name(), "REDACT",
                        "GUARDRAIL_SANITIZED", effectiveRisk, "Tool input sanitized by guardrail");
            }
            return new PolicyVerdict.Allow(allow.sanitizedText());
        }
        return PolicyVerdict.Allow.PASS;
    }

    private boolean isGlobalEnabled() {
        return Boolean.TRUE.equals(globalEnabledSupplier.get());
    }

    private boolean isNetworkAvailable() {
        return Boolean.TRUE.equals(networkAvailableSupplier.get());
    }
}
