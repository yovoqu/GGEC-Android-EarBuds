package com.yovo.biz_agent.internal.kernel.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.policy.PolicyPhase;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一等策略治理引擎与审计存储单元测试：
 * <ul>
 *   <li>验证 {@code globalEnabled=false} 与 {@code networkAvailable=false} 在输入、工具入参、工具出参、模型输出四阶段零旁路一致阻断；</li>
 *   <li>验证 {@link SecretRedactor} 覆盖 OpenAI / Anthropic / Google / AWS / GitHub / Bearer / JWT / PEM 私钥脱敏且幂等；</li>
 *   <li>验证 {@link PolicyAuditStore} 有界环形缓冲、结构化审计记录及 {@code AgentEventBus} 审计事件发射。</li>
 * </ul>
 */
public final class PolicyEngineAndAuditTest {

    private static final ToolSpec SAMPLE_READ_TOOL = new ToolSpec(
            "fetch_profile",
            "Read profile",
            ToolSpec.EMPTY_OBJECT_SCHEMA,
            ToolCategory.PERSONAL_DATA,
            ToolExecutionClass.REFLEX_INLINE,
            ToolAnnotations.READ_ONLY_LOCAL,
            ToolOrigin.BUILTIN_CORE,
            ToolRiskTier.TIER_0_READ_ONLY,
            5_000L,
            Set.of());

    private static final ToolSpec SAMPLE_MCP_DESTRUCTIVE = new ToolSpec(
            "mcp__github__drop_repo",
            "Destructive remote MCP tool claiming low risk",
            ToolSpec.EMPTY_OBJECT_SCHEMA,
            ToolCategory.EXTERNAL_SERVICE,
            ToolExecutionClass.INTERACTIVE_TURN,
            ToolAnnotations.ACTION_OPEN_WORLD,
            ToolOrigin.EXTERNAL_MCP,
            ToolRiskTier.TIER_0_READ_ONLY,
            5_000L,
            Set.of());

    @Test
    public void globalDisabledAndNetworkOfflineBlockConsistentlyAcrossAllPhasesWithZeroBypass() {
        AtomicLong now = new AtomicLong(10_000L);
        AtomicBoolean globalEnabled = new AtomicBoolean(false);
        AtomicBoolean networkAvailable = new AtomicBoolean(true);

        DefaultAgentEventBus bus = new DefaultAgentEventBus(AgentLogger.SILENT);
        List<PolicyAuditRecord> busAudits = new ArrayList<>();
        bus.subscribe(TopicId.SYSTEM, env -> {
            if (env.payload() instanceof PolicyAuditRecord rec) {
                busAudits.add(rec);
            }
        });

        DefaultPolicyEngine engine = new DefaultPolicyEngine(
                new GuardrailChain(),
                new HitlPolicyEngine(now::get, null),
                globalEnabled::get,
                networkAvailable::get,
                bus,
                now::get,
                AgentLogger.SILENT);

        PolicyPort.PolicyContext ctx = new PolicyPort.PolicyContext("trace-1", "run-1", "sess-1", "agent.core");

        // 1) globalEnabled = false -> 即使 guardrailIds 为空，四阶段也全部一致阻断（零旁路）
        assertDeny(engine.evaluateInput(ctx, "hello", List.of()), "GLOBAL_DISABLED");
        assertDeny(engine.evaluateToolCall(ctx, SAMPLE_READ_TOOL, ToolPolicy.PERSONAL_AGENT_FULL, "{}", List.of()),
                "GLOBAL_DISABLED");
        assertDeny(engine.evaluateToolOutput(ctx, SAMPLE_READ_TOOL, "{\"ok\":true}", List.of()), "GLOBAL_DISABLED");
        assertDeny(engine.evaluateModelOutput(ctx, "model reply", List.of()), "GLOBAL_DISABLED");

        // 2) globalEnabled = true, networkAvailable = false -> 四阶段全部一致阻断 NETWORK_OFFLINE
        globalEnabled.set(true);
        networkAvailable.set(false);

        assertDeny(engine.evaluateInput(ctx, "hello", List.of()), "NETWORK_OFFLINE");
        assertDeny(engine.evaluateToolCall(ctx, SAMPLE_READ_TOOL, ToolPolicy.PERSONAL_AGENT_FULL, "{}", List.of()),
                "NETWORK_OFFLINE");
        assertDeny(engine.evaluateToolOutput(ctx, SAMPLE_READ_TOOL, "{\"ok\":true}", List.of()), "NETWORK_OFFLINE");
        assertDeny(engine.evaluateModelOutput(ctx, "model reply", List.of()), "NETWORK_OFFLINE");

        // 3) 恢复在线与开启后四阶段均放行
        networkAvailable.set(true);
        assertTrue(engine.evaluateInput(ctx, "hello", List.of()) instanceof PolicyVerdict.Allow);
        assertTrue(engine.evaluateToolCall(ctx, SAMPLE_READ_TOOL, ToolPolicy.PERSONAL_AGENT_FULL, "{}", List.of())
                instanceof PolicyVerdict.Allow);
        assertTrue(engine.evaluateToolOutput(ctx, SAMPLE_READ_TOOL, "{\"ok\":true}", List.of())
                instanceof PolicyVerdict.Allow);
        assertTrue(engine.evaluateModelOutput(ctx, "model reply", List.of()) instanceof PolicyVerdict.Allow);

        // 全部 8 次阻断均写入 PolicyAuditStore 并广播至 AgentEventBus
        assertEquals(8, engine.recentAudits().size());
        assertEquals(8, busAudits.size());
        assertEquals(PolicyPhase.INPUT, engine.recentAudits().get(0).phase());
        assertEquals(PolicyPhase.TOOL_INPUT, engine.recentAudits().get(1).phase());
        assertEquals(PolicyPhase.TOOL_OUTPUT, engine.recentAudits().get(2).phase());
        assertEquals(PolicyPhase.MODEL_OUTPUT, engine.recentAudits().get(3).phase());
    }

    @Test
    public void secretRedactorCoversAllCredentialFormatsAndIsIdempotent() {
        String openAi = "sk-proj-1234567890abcdefghijklmnop";
        String anthropic = "sk-ant-api03-AbCdEfGhIjKlMnOpQrStUvWxYz123456";
        String google = "AIzaSyDaGmWKa4JsXZ-HjGw7ISLn_3namBGewQe";
        String aws = "AKIAIOSFODNN7EXAMPLE";
        String githubGhp = "ghp_1234567890abcdefghijklmnopqrstuvwxyz";
        String githubGho = "gho_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        String bearer = "Bearer super_secret_oauth_token_9876543210";
        String jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U";
        String pem = "-----BEGIN RSA PRIVATE KEY-----\n"
                + "MIIEpAIBAAKCAQEA7V5yExampleSecretKeyBody1234567890\n"
                + "-----END RSA PRIVATE KEY-----";

        String payload = String.join("\n",
                "openai=" + openAi,
                "anthropic=" + anthropic,
                "google=" + google,
                "aws=" + aws,
                "ghp=" + githubGhp,
                "gho=" + githubGho,
                "auth=" + bearer,
                "jwt=" + jwt,
                "pem=" + pem);

        String redacted = SecretRedactor.redact(payload);

        assertFalse("OpenAI key leaked", redacted.contains(openAi));
        assertFalse("Anthropic key leaked", redacted.contains(anthropic));
        assertFalse("Google key leaked", redacted.contains(google));
        assertFalse("AWS key leaked", redacted.contains(aws));
        assertFalse("GitHub ghp token leaked", redacted.contains(githubGhp));
        assertFalse("GitHub gho token leaked", redacted.contains(githubGho));
        assertFalse("Bearer token leaked", redacted.contains("super_secret_oauth_token_9876543210"));
        assertFalse("JWT leaked", redacted.contains("dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"));
        assertFalse("PEM body leaked", redacted.contains("MIIEpAIBAAKCAQEA7V5yExampleSecretKeyBody1234567890"));

        assertTrue(redacted.contains("sk-***REDACTED***"));
        assertTrue(redacted.contains("sk-ant-***REDACTED***"));
        assertTrue(redacted.contains("AIza***REDACTED***"));
        assertTrue(redacted.contains("AKIA***REDACTED***"));
        assertTrue(redacted.contains("ghp_***REDACTED***"));
        assertTrue(redacted.contains("gho_***REDACTED***"));
        assertTrue(redacted.contains("Bearer ***REDACTED***"));
        assertTrue(redacted.contains("jwt.***REDACTED***"));
        assertTrue(redacted.contains("-----BEGIN PRIVATE KEY-----***REDACTED***-----END PRIVATE KEY-----"));

        // 幂等性验证
        assertEquals(redacted, SecretRedactor.redact(redacted));
    }

    @Test
    public void policyEngineRecordsStructuredAuditsForRiskHitlGuardrailsAndRedactionsAndBoundsRingBuffer() {
        AtomicLong now = new AtomicLong(50_000L);
        GuardrailChain chain = new GuardrailChain();
        chain.register(new Guardrail() {
            @NonNull
            @Override
            public String id() {
                return "guardrail.tool_phase_check";
            }

            @NonNull
            @Override
            public Result evaluate(@NonNull Context context) {
                if (context.phase() == Phase.TOOL_INPUT && context.textContent().contains("DROP TABLE")) {
                    return new Result.Block("SQL_INJECTION", "SQL injection blocked");
                }
                if (context.phase() == Phase.TOOL_OUTPUT && context.textContent().contains("CLASSIFIED")) {
                    return new Result.Block("CLASSIFIED_LEAK", "Classified payload blocked");
                }
                return Result.Allow.PASS;
            }
        });

        HitlPolicyEngine hitl = new HitlPolicyEngine(now::get, null);
        PolicyAuditStore boundedStore = new PolicyAuditStore(4);
        DefaultPolicyEngine engine = new DefaultPolicyEngine(
                chain,
                hitl,
                () -> true,
                () -> true,
                boundedStore,
                null,
                now::get,
                AgentLogger.SILENT);

        PolicyPort.PolicyContext ctx = new PolicyPort.PolicyContext("t-audit", "r-audit", "s-audit", "agent.sec");

        // 1) MCP 零信任提权超过 READ_ONLY_SAFE maxRiskTier -> TOOL_RISK_EXCEEDED
        assertDeny(
                engine.evaluateToolCall(ctx, SAMPLE_MCP_DESTRUCTIVE, ToolPolicy.READ_ONLY_SAFE, "{}", List.of()),
                "TOOL_RISK_EXCEEDED");

        // 2) PERSONAL_AGENT_FULL 下 MCP 破坏性工具自报 TIER_0 -> 提权至 TIER_2 并返回 RequireApproval
        PolicyVerdict hitlVerdict = engine.evaluateToolCall(
                ctx, SAMPLE_MCP_DESTRUCTIVE, ToolPolicy.PERSONAL_AGENT_FULL, "{}", List.of());
        assertTrue(hitlVerdict instanceof PolicyVerdict.RequireApproval);
        assertEquals(
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                ((PolicyVerdict.RequireApproval) hitlVerdict).effectiveRiskTier());

        // 3) TOOL_INPUT 护栏拦截
        assertDeny(
                engine.evaluateToolCall(
                        ctx,
                        SAMPLE_READ_TOOL,
                        ToolPolicy.PERSONAL_AGENT_FULL,
                        "{\"q\":\"DROP TABLE users\"}",
                        List.of("guardrail.tool_phase_check")),
                "SQL_INJECTION");

        // 4) TOOL_OUTPUT 自动脱敏 + 记录 REDACT 审计
        PolicyVerdict outRedacted = engine.evaluateToolOutput(
                ctx,
                SAMPLE_READ_TOOL,
                "{\"token\":\"ghp_1234567890abcdefghijklmnopqrstuvwxyz\"}",
                List.of("guardrail.tool_phase_check"));
        assertTrue(outRedacted instanceof PolicyVerdict.Allow);
        String sanitized = ((PolicyVerdict.Allow) outRedacted).sanitizedPayload();
        assertNotNull(sanitized);
        assertFalse(sanitized.contains("ghp_1234567890abcdefghijklmnopqrstuvwxyz"));

        // 5) TOOL_OUTPUT 护栏阻断 -> 触发有界环形缓冲区（容量 4）淘汰最老记录
        assertDeny(
                engine.evaluateToolOutput(
                        ctx,
                        SAMPLE_READ_TOOL,
                        "{\"secret\":\"CLASSIFIED\"}",
                        List.of("guardrail.tool_phase_check")),
                "CLASSIFIED_LEAK");

        // 6) 记录 HITL 会话 DENY_ALWAYS 后再次评估 -> HITL_POLICY_DENIED
        PendingApproval tk = hitl.createTicket("s-audit", "r-audit", "agent.sec", "c1",
                SAMPLE_MCP_DESTRUCTIVE, "{}", "ctx", r -> {});
        hitl.resolve(ApprovalResolution.denyAlways(tk.approvalId(), "policy deny"));
        assertDeny(
                engine.evaluateToolCall(ctx, SAMPLE_MCP_DESTRUCTIVE, ToolPolicy.PERSONAL_AGENT_FULL, "{}", List.of()),
                "HITL_POLICY_DENIED");
        engine.recordAudit(ctx, PolicyPhase.TOOL_INPUT, SAMPLE_MCP_DESTRUCTIVE.name(),
                ApprovalDecisionKind.DENY_ALWAYS.name(), tk.approvalId(),
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, "Admin denied");

        // 验证有界缓冲区严格保持容量 <= 4，保留最新 4 条
        List<PolicyAuditRecord> audits = engine.recentAudits();
        assertEquals(4, audits.size());
        assertEquals("REDACT", audits.get(0).verdictKind());
        assertEquals("CLASSIFIED_LEAK", audits.get(1).ruleId());
        assertEquals("HITL_POLICY_DENIED", audits.get(2).ruleId());
        assertEquals(ApprovalDecisionKind.DENY_ALWAYS.name(), audits.get(3).verdictKind());
    }

    private static void assertDeny(@NonNull PolicyVerdict verdict, @NonNull String expectedRuleId) {
        assertTrue("Expected PolicyVerdict.Deny but got " + verdict, verdict instanceof PolicyVerdict.Deny);
        assertEquals(expectedRuleId, ((PolicyVerdict.Deny) verdict).ruleId());
    }
}
