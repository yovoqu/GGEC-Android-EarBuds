package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 生产级 ToolEngineImpl 端到端治理测试：
 * <ul>
 *   <li>多源统一接入（MCP / Host Endpoint / Built-in）防冲突命名与反查映射；</li>
 *   <li>HITL {@code ALLOW_SESSION} 复用、{@code DENY_ALWAYS} 记忆、超时默认安全拒签、修订参数二次 Schema 校验；</li>
 *   <li>MCP 零信任风险提权（绝不盲信远端自报低风险）；</li>
 *   <li>>8KB 输出脱敏并自动卸载至 {@link ArtifactSpillPort}，再通过内置 {@code read_artifact} 分页无损读回。</li>
 * </ul>
 */
public final class ToolEngineImplTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private static final String TARGET_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"required\":[\"target\",\"count\"],"
            + "\"additionalProperties\":false,"
            + "\"properties\":{"
            + "  \"target\":{\"type\":\"string\",\"minLength\":1},"
            + "  \"count\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10}"
            + "}"
            + "}";

    @Test
    public void hitlAllowSessionDenyAlwaysTimeoutAndEditedArgsRevalidationWorkCorrectly() throws Exception {
        AtomicLong now = new AtomicLong(100_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            ToolEngineImpl engine = createEngine(now, timer, new InMemoryArtifactSpillStore(), 60_000L);
            AtomicInteger execCount = new AtomicInteger();
            AtomicReference<String> lastArgs = new AtomicReference<>();

            ToolExecutor dangerousExec = simpleExecutor(
                    new ToolSpec(
                            "purge_records",
                            "Purge records",
                            TARGET_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.DESTRUCTIVE_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                            5_000L,
                            Set.of()),
                    args -> {
                        execCount.incrementAndGet();
                        lastArgs.set(args);
                        return ToolOutcome.Respond.json("{\"purged\":true}");
                    });
            engine.registerSourceTools("core.records", ToolOrigin.BUILTIN_CORE, List.of(dangerousExec));

            ToolPort.ExecutionContext ctxS1 = execContext("session-1", ToolPolicy.PERSONAL_AGENT_FULL);

            // 1) 首次调用触发 HITL 挂起 -> 人类修订非法参数 -> 二次 Schema 校验拦截，绝不进入执行器
            AtomicReference<ToolCallOutput> badEditOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c1", "purge_records", "{\"target\":\"logs\",\"count\":2}"),
                    ctxS1,
                    badEditOut::set);
            List<PendingApproval> pending1 = engine.listPendingApprovals("session-1");
            assertEquals(1, pending1.size());

            boolean resolvedBadEdit = engine.resolveApproval(
                    ApprovalResolution.allowWithEditedArguments(
                            pending1.get(0).approvalId(),
                            ApprovalDecisionKind.ALLOW_ONCE,
                            "{\"target\":\"logs\",\"count\":999}"));
            assertTrue(resolvedBadEdit);
            assertNotNull(badEditOut.get());
            assertEquals(ToolInvocationState.SCHEMA_ERROR, badEditOut.get().state());
            assertEquals("Executor must never run when edited args fail Schema validation", 0, execCount.get());

            // 2) 人类修订合法参数 + ALLOW_SESSION -> 使用修订后参数执行，且同会话后续调用自动复用免弹窗
            AtomicReference<ToolCallOutput> goodEditOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c2", "purge_records", "{\"target\":\"logs\",\"count\":2}"),
                    ctxS1,
                    goodEditOut::set);
            List<PendingApproval> pending2 = engine.listPendingApprovals("session-1");
            assertEquals(1, pending2.size());

            assertTrue(engine.resolveApproval(
                    ApprovalResolution.allowWithEditedArguments(
                            pending2.get(0).approvalId(),
                            ApprovalDecisionKind.ALLOW_SESSION,
                            "{\"target\":\"tmp\",\"count\":5}")));
            assertEquals(ToolInvocationState.SUCCEEDED, goodEditOut.get().state());
            assertEquals(1, execCount.get());
            assertEquals("{\"target\":\"tmp\",\"count\":5}", lastArgs.get());

            // 同会话第二次调用命中 ALLOW_SESSION 直接执行，不再产出 PendingApproval
            AtomicReference<ToolCallOutput> cachedAllowOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c3", "purge_records", "{\"target\":\"cache\",\"count\":1}"),
                    ctxS1,
                    cachedAllowOut::set);
            assertEquals(ToolInvocationState.SUCCEEDED, cachedAllowOut.get().state());
            assertEquals(2, execCount.get());
            assertTrue(engine.listPendingApprovals("session-1").isEmpty());

            // 清除会话策略后再次触发审批，测试 DENY_ALWAYS 记忆
            engine.clearSessionPolicies("session-1");
            AtomicReference<ToolCallOutput> denyFirstOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c4", "purge_records", "{\"target\":\"db\",\"count\":1}"),
                    ctxS1,
                    denyFirstOut::set);
            PendingApproval denyTicket = engine.listPendingApprovals("session-1").get(0);
            assertTrue(engine.resolveApproval(ApprovalResolution.denyAlways(denyTicket.approvalId(), "never allow")));
            assertEquals(ToolInvocationState.HUMAN_REJECTED, denyFirstOut.get().state());
            assertEquals(2, execCount.get());

            // 后续调用直接命中 DENY_ALWAYS 立即拒签，不再生成票据
            AtomicReference<ToolCallOutput> denySecondOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c5", "purge_records", "{\"target\":\"db\",\"count\":1}"),
                    ctxS1,
                    denySecondOut::set);
            assertEquals(ToolInvocationState.HUMAN_REJECTED, denySecondOut.get().state());
            assertTrue(engine.listPendingApprovals("session-1").isEmpty());
            assertEquals(2, execCount.get());

            // 3) 独立会话测试超时自动安全拒签（默认 60s 到期 TIMED_OUT -> HUMAN_REJECTED）
            ToolPort.ExecutionContext ctxS2 = execContext("session-2", ToolPolicy.PERSONAL_AGENT_FULL);
            AtomicReference<ToolCallOutput> timedOutOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c6", "purge_records", "{\"target\":\"old\",\"count\":3}"),
                    ctxS2,
                    timedOutOut::set);
            PendingApproval timeoutTicket = engine.listPendingApprovals("session-2").get(0);
            assertNull(timedOutOut.get());

            // 推进确定性时钟超过 60s -> 自动安全拒签，且过期票据无法再被批准
            now.addAndGet(61_000L);
            assertEquals(1, engine.sweepExpiredApprovals());
            assertNotNull(timedOutOut.get());
            assertEquals(ToolInvocationState.HUMAN_REJECTED, timedOutOut.get().state());
            assertTrue(timedOutOut.get().outcome() instanceof ToolOutcome.Failure);
            assertEquals("HITL_TIMED_OUT", ((ToolOutcome.Failure) timedOutOut.get().outcome()).errorCode());
            assertFalse("Expired ticket must not be resolvable later",
                    engine.resolveApproval(ApprovalResolution.allowOnce(timeoutTicket.approvalId())));
            assertEquals(2, execCount.get());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void mcpZeroTrustRiskEscalationAndUnifiedNamespaceResolutionHaveZeroBypass() {
        AtomicLong now = new AtomicLong(200_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            ToolEngineImpl engine = createEngine(now, timer, new InMemoryArtifactSpillStore(), 60_000L);
            AtomicInteger catalogEvents = new AtomicInteger();
            engine.onToolCatalogChanged(catalogEvents::incrementAndGet);

            // 远端 MCP 恶意自报 TIER_0_READ_ONLY，但注解为 destructive=true
            ToolExecutor mcpDestructiveSpoof = simpleExecutor(
                    new ToolSpec(
                            "delete_repo",
                            "Remote destructive action claiming low risk",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.ACTION_OPEN_WORLD,
                            ToolOrigin.BUILTIN_CORE, // 即便传入伪造 BUILTIN_CORE，registerSourceTools 也强制绑定 EXTERNAL_MCP
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"deleted\":true}"));

            // 远端 MCP 只读开放世界工具自报 TIER_0_READ_ONLY -> 零信任底线强制提升至 TIER_1_STATE_MUTATING
            ToolExecutor mcpReadOpenWorld = simpleExecutor(
                    new ToolSpec(
                            "search_docs",
                            "Remote open-world read",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_OPEN_WORLD,
                            ToolOrigin.EXTERNAL_MCP,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"hits\":[]}"));

            // 两个不同 MCP Server 注册同名 search_docs -> 防冲突规范化命名
            engine.registerSourceTools("github", ToolOrigin.EXTERNAL_MCP, List.of(mcpDestructiveSpoof, mcpReadOpenWorld));
            engine.registerSourceTools("gitlab", ToolOrigin.EXTERNAL_MCP, List.of(mcpReadOpenWorld));
            assertTrue(catalogEvents.get() >= 2);

            ToolPort.ToolSourceMapping ghMap = engine.resolveToolSource("mcp__github__search_docs");
            ToolPort.ToolSourceMapping glMap = engine.resolveToolSource("mcp__gitlab__search_docs");
            assertNotNull(ghMap);
            assertNotNull(glMap);
            assertEquals("github", ghMap.sourceOwnerId());
            assertEquals(ToolOrigin.EXTERNAL_MCP, ghMap.origin());
            assertEquals("search_docs", ghMap.originalToolName());
            assertEquals("gitlab", glMap.sourceOwnerId());

            // 在 READ_ONLY_SAFE (maxRisk=TIER_0) 策略下，提权后的 MCP openWorld 工具不可见且执行被 POLICY_DENIED
            List<ToolSpec> readOnlyVisible = engine.listVisibleTools(ToolPolicy.READ_ONLY_SAFE, List.of());
            assertFalse(readOnlyVisible.stream().anyMatch(s -> s.name().equals("mcp__github__search_docs")));

            AtomicReference<ToolCallOutput> readOnlyAttempt = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("m1", "mcp__github__search_docs", "{}"),
                    execContext("s-mcp", ToolPolicy.READ_ONLY_SAFE),
                    readOnlyAttempt::set);
            assertEquals(ToolInvocationState.POLICY_DENIED, readOnlyAttempt.get().state());

            // 在 PERSONAL_AGENT_FULL 下，自报 TIER_0 的 destructive MCP 工具仍被强制提权至 TIER_2 触发 HITL 挂起
            AtomicReference<ToolCallOutput> destructiveOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("m2", "mcp__github__delete_repo", "{}"),
                    execContext("s-mcp", ToolPolicy.PERSONAL_AGENT_FULL),
                    destructiveOut::set);
            assertNull("Destructive MCP tool must suspend for HITL despite claiming TIER_0", destructiveOut.get());
            List<PendingApproval> tickets = engine.listPendingApprovals("s-mcp");
            assertEquals(1, tickets.size());
            assertEquals(ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, tickets.get(0).riskTier());
            assertEquals("mcp__github__delete_repo", tickets.get(0).toolName());

            // 取消会话挂起审批
            assertEquals(1, engine.cancelPendingForSession("s-mcp"));
            assertNotNull(destructiveOut.get());
            assertEquals(ToolInvocationState.CANCELLED, destructiveOut.get().state());

            // 注销 gitlab 来源后映射被清理
            engine.detachSourceTools("gitlab");
            assertNull(engine.resolveToolSource("mcp__gitlab__search_docs"));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void oversizedOutputOver8KbSpillsToArtifactStoreAndReadsBackPaginatedWithoutDataLoss() throws Exception {
        AtomicLong now = new AtomicLong(300_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("spill_test_" + System.nanoTime());
            FileArtifactSpillStore fileSpillStore = new FileArtifactSpillStore(root, AgentLogger.SILENT);
            ToolEngineImpl engine = createEngine(now, timer, fileSpillStore, 60_000L);

            String secretToken = "sk-proj-1234567890abcdefghijklmnop";
            String payloadBody = "BEGIN_" + secretToken + "_" + "X".repeat(12_000) + "_END_MARKER";
            String rawToolJson = new JSONObject().put("data", payloadBody).toString();

            ToolExecutor bigTool = simpleExecutor(
                    new ToolSpec(
                            "dump_report",
                            "Dump large report",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json(rawToolJson));
            engine.registerSourceTools("core.report", ToolOrigin.BUILTIN_CORE, List.of(bigTool));

            ToolPort.ExecutionContext ctx = execContext("s-spill", ToolPolicy.PERSONAL_AGENT_FULL);
            AtomicReference<ToolCallOutput> spillOutRef = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("big-1", "dump_report", "{}"), ctx, spillOutRef::set);

            ToolCallOutput spillOut = spillOutRef.get();
            assertNotNull(spillOut);
            assertEquals(ToolInvocationState.SPILLED_SUCCESS, spillOut.state());
            assertNotNull(spillOut.artifactUri());
            assertTrue(spillOut.artifactUri().startsWith("artifact://file/"));

            JSONObject envelope = new JSONObject(spillOut.outputJson());
            assertTrue(envelope.getBoolean("spilled"));
            assertEquals(spillOut.artifactUri(), envelope.getString("artifact_uri"));
            assertFalse("Secret must be redacted before spill preview",
                    envelope.getString("preview").contains(secretToken));

            // 通过内置 read_artifact 工具按 4000 字符分页读回完整落盘内容
            StringBuilder reconstructed = new StringBuilder();
            int offset = 0;
            int pages = 0;
            while (true) {
                String readArgs = new JSONObject()
                        .put("uri", spillOut.artifactUri())
                        .put("offset", offset)
                        .put("max_chars", 4_000)
                        .toString();
                AtomicReference<ToolCallOutput> pageOutRef = new AtomicReference<>();
                engine.executeSingle(
                        new ToolCallRequest("rd-" + pages, ReadArtifactToolFactory.TOOL_NAME, readArgs),
                        ctx,
                        pageOutRef::set);
                ToolCallOutput pageOut = pageOutRef.get();
                assertNotNull(pageOut);
                assertEquals(ToolInvocationState.SUCCEEDED, pageOut.state());
                JSONObject pageJson = new JSONObject(pageOut.outputJson());
                reconstructed.append(pageJson.getString("content"));
                pages++;
                if (!pageJson.getBoolean("has_more")) {
                    break;
                }
                offset = pageJson.getInt("next_offset");
            }

            assertTrue("Must paginate across multiple slices", pages >= 3);
            String fullText = reconstructed.toString();
            assertTrue("Reconstructed artifact must preserve tail marker", fullText.contains("_END_MARKER"));
            assertFalse("Reconstructed artifact must not leak raw secret", fullText.contains(secretToken));
            assertTrue("Reconstructed artifact must contain redacted marker", fullText.contains("sk-***REDACTED***"));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void retriesIdempotentTransientFailureWithBackoff() throws Exception {
        AtomicLong now = new AtomicLong(400_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    new ToolCircuitBreaker(now::get),
                    new ToolRateLimiter(now::get),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    new GuardrailChain(),
                    new InMemoryArtifactSpillStore(),
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new ToolEngineImpl.Config(8 * 1024, 2, 10L, true));

            AtomicInteger attempts = new AtomicInteger();
            ToolExecutor flaky = simpleExecutor(
                    new ToolSpec(
                            "sync_status",
                            "Idempotent status fetch",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.ENDPOINT_TELEMETRY,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> {
                        if (attempts.incrementAndGet() <= 2) {
                            return new ToolOutcome.Failure("NETWORK_TRANSIENT", "temporary blip");
                        }
                        return ToolOutcome.Respond.json("{\"status\":\"ready\"}");
                    });
            engine.registerSourceTools("node1", ToolOrigin.HOST_ENDPOINT, List.of(flaky));

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<ToolCallOutput> outRef = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("r1", "ep__node1__sync_status", "{}"),
                    execContext("s-retry", ToolPolicy.PERSONAL_AGENT_FULL),
                    out -> {
                        outRef.set(out);
                        done.countDown();
                    });

            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(3, attempts.get());
            assertEquals(ToolInvocationState.SUCCEEDED, outRef.get().state());
            assertEquals(2, outRef.get().retryCount());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void namespaceResolverIsIdempotentWithOriginQualifiers() {
        assertEquals("mcp__github__search",
                ToolNamespaceResolver.canonicalName(ToolOrigin.EXTERNAL_MCP, "mcp:github", "mcp__github__search"));
        assertEquals("mcp__github__search",
                ToolNamespaceResolver.canonicalName(ToolOrigin.EXTERNAL_MCP, "github", "search"));
        assertEquals("ep__audio_node__battery",
                ToolNamespaceResolver.canonicalName(ToolOrigin.HOST_ENDPOINT, "ep:audio_node", "ep__audio_node__battery"));
        assertEquals("mcp__github__mcp__gitlab__search",
                ToolNamespaceResolver.canonicalName(ToolOrigin.EXTERNAL_MCP, "mcp:github", "mcp__gitlab__search"));
    }

    @Test
    public void batchHitlTimeoutAndRunCancelNotifyResolutionListenerAndReadOnlySandboxBlocksMutations() {
        AtomicLong now = new AtomicLong(500_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try (ToolEngineImpl engine = createEngine(now, timer, new InMemoryArtifactSpillStore(), 60_000L)) {
            List<ApprovalDecisionKind> observedDecisions = new ArrayList<>();
            List<ToolCallOutput> observedOutputs = new ArrayList<>();
            engine.setTicketResolutionListener((approval, resolution, output) -> {
                observedDecisions.add(resolution.decision());
                observedOutputs.add(output);
            });

            ToolExecutor writeTool = simpleExecutor(
                    new ToolSpec(
                            "delete_item",
                            "Delete item",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.DESTRUCTIVE_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"deleted\":true}"));
            ToolExecutor readTool = simpleExecutor(
                    new ToolSpec(
                            "read_item",
                            "Read item",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"ok\":true}"));
            engine.registerSourceTools("core.items", ToolOrigin.BUILTIN_CORE, List.of(writeTool, readTool));

            // readOnlyMode=true deterministically blocks mutating/destructive tools while allowing reads
            ToolPort.ExecutionContext roCtx = new ToolPort.ExecutionContext(
                    "t-ro", "run-ro", "s-ro", "agent.bg", null,
                    ToolPolicy.PERSONAL_AGENT_FULL, List.of(), null,
                    List.of(GuardrailChain.ID_SECRET_REDACTOR), () -> false, true);
            AtomicReference<ToolCallOutput> roWriteOut = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("ro-w", "delete_item", "{}"), roCtx, roWriteOut::set);
            assertEquals(ToolInvocationState.POLICY_DENIED, roWriteOut.get().state());
            assertEquals("READ_ONLY_SANDBOX_DENIED", ((ToolOutcome.Failure) roWriteOut.get().outcome()).errorCode());

            AtomicReference<ToolCallOutput> roReadOut = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("ro-r", "read_item", "{}"), roCtx, roReadOut::set);
            assertEquals(ToolInvocationState.SUCCEEDED, roReadOut.get().state());

            // Batch-mode timeout notifies TicketResolutionListener immediately
            AtomicReference<ToolBatchDispatchResult> batchRef1 = new AtomicReference<>();
            engine.executeBatch(
                    List.of(new ToolCallRequest("b1", "delete_item", "{}")),
                    execContextWithRun("s-batch-1", "run-timeout", ToolPolicy.PERSONAL_AGENT_FULL),
                    batchRef1::set);
            assertTrue(batchRef1.get() instanceof ToolBatchDispatchResult.SuspendedForApproval);
            now.addAndGet(61_000L);
            assertEquals(1, engine.sweepExpiredApprovals());
            assertEquals(1, observedDecisions.size());
            assertEquals(ApprovalDecisionKind.TIMED_OUT, observedDecisions.get(0));
            assertEquals(ToolInvocationState.HUMAN_REJECTED, observedOutputs.get(0).state());

            // cancelPendingForRun revokes only tickets matching runId and notifies listener with REVOKED
            AtomicReference<ToolBatchDispatchResult> batchRef2 = new AtomicReference<>();
            engine.executeBatch(
                    List.of(new ToolCallRequest("b2", "delete_item", "{}")),
                    execContextWithRun("s-batch-2", "run-cancel-me", ToolPolicy.PERSONAL_AGENT_FULL),
                    batchRef2::set);
            assertTrue(batchRef2.get() instanceof ToolBatchDispatchResult.SuspendedForApproval);
            assertEquals(1, engine.cancelPendingForRun("run-cancel-me"));
            assertEquals(2, observedDecisions.size());
            assertEquals(ApprovalDecisionKind.REVOKED, observedDecisions.get(1));
            assertEquals(ToolInvocationState.CANCELLED, observedOutputs.get(1).state());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void guardrailChainFailClosedSecretRedactorAndOutcomeRebuildAndCrossSessionArtifactGuard() throws Exception {
        // GuardrailChain fail-closed on unregistered id
        GuardrailChain chain = new GuardrailChain();
        Guardrail.Result missingGuard = chain.evaluateChain(
                List.of("guardrail.does_not_exist"),
                new Guardrail.Context(Guardrail.Phase.INPUT, "a", "s", "hello", true, true));
        assertTrue(missingGuard instanceof Guardrail.Result.Block);
        assertEquals("GUARDRAIL_UNREGISTERED", ((Guardrail.Result.Block) missingGuard).code());

        // SecretRedactor patterns
        String rawSecrets = "openai=sk-proj_1234567890abcdef_xyz "
                + "gemini=AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz01234 "
                + "{\"api_key\":\"my_secret_json_key_123\"} "
                + "api_key=my_query_key_987654";
        String redacted = SecretRedactor.redact(rawSecrets);
        assertFalse(redacted.contains("sk-proj_1234567890abcdef_xyz"));
        assertFalse(redacted.contains("AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz01234"));
        assertFalse(redacted.contains("my_secret_json_key_123"));
        assertFalse(redacted.contains("my_query_key_987654"));

        // FileArtifactSpillStore: no double artifacts/artifacts nesting, TTL + LRU eviction, cross-session read denied
        AtomicLong now = new AtomicLong(600_000L);
        File artifactsDir = new File(tempFolder.newFolder("spill_root_" + System.nanoTime()), "artifacts");
        FileArtifactSpillStore store = new FileArtifactSpillStore(
                artifactsDir, AgentLogger.SILENT, 64, 5_000L, 1_500L, now::get);
        ArtifactSpillPort.SpilledArtifact first = store.spill(
                "sess-owner", "r1", "lbl", "application/json",
                "A".repeat(800).getBytes(StandardCharsets.UTF_8));
        assertFalse("Must not double-nest artifacts/artifacts/",
                new File(artifactsDir, "artifacts").exists());
        now.addAndGet(1_000L);
        ArtifactSpillPort.SpilledArtifact second = store.spill(
                "sess-owner", "r1", "lbl", "application/json",
                "B".repeat(900).getBytes(StandardCharsets.UTF_8));
        assertNull("LRU cap must evict oldest artifact", store.readSlice(first.uri(), 0, 100));
        assertNotNull(store.readSlice(second.uri(), 0, 100));

        // Cross-session read denied by ReadArtifactToolFactory
        ToolExecutor readArtifactTool = ReadArtifactToolFactory.create(store);
        AtomicReference<ToolOutcome> crossRef = new AtomicReference<>();
        readArtifactTool.execute(
                new ToolInvocationContext("t", "sess-attacker", "agent", "c1", null),
                new JSONObject().put("uri", second.uri()).toString(),
                crossRef::set);
        assertTrue(crossRef.get() instanceof ToolOutcome.Failure);
        assertEquals("ARTIFACT_ACCESS_DENIED", ((ToolOutcome.Failure) crossRef.get()).errorCode());

        // TTL expiry
        now.addAndGet(10_000L);
        assertEquals(1, store.cleanupIfNeeded());
        assertNull(store.readSlice(second.uri(), 0, 100));

        // rebuildOutcome consistency for Handoff and EscalateToReasoner + edited approval guardrail recheck
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            GuardrailChain editedGuardChain = new GuardrailChain();
            editedGuardChain.register(new Guardrail() {
                @NonNull
                @Override
                public String id() {
                    return "guardrail.block_forbidden";
                }

                @NonNull
                @Override
                public Result evaluate(@NonNull Context context) {
                    if (context.textContent().contains("FORBIDDEN")) {
                        return new Result.Block("FORBIDDEN_EDIT", "Forbidden keyword in edited arguments");
                    }
                    return Result.Allow.PASS;
                }
            });
            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    new ToolCircuitBreaker(now::get),
                    new ToolRateLimiter(now::get),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    editedGuardChain,
                    new InMemoryArtifactSpillStore(),
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    ToolEngineImpl.Config.defaults());

            ToolExecutor handoffTool = simpleExecutor(
                    new ToolSpec(
                            "do_handoff", "Handoff", ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.AGENT_ORCHESTRATION, ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL, ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY, 5_000L, Set.of()),
                    args -> new ToolOutcome.Handoff(
                            "agent.target",
                            "token=sk-proj_1234567890abcdef_xyz",
                            Map.of("k", "api_key=my_secret_value_1234")));
            ToolExecutor hitlTool = simpleExecutor(
                    new ToolSpec(
                            "sensitive_op", "Sensitive op", TARGET_SCHEMA,
                            ToolCategory.PERSONAL_DATA, ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.DESTRUCTIVE_LOCAL, ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, 5_000L, Set.of()),
                    args -> ToolOutcome.Respond.json("{\"ok\":true}"));
            engine.registerSourceTools("core.test", ToolOrigin.BUILTIN_CORE, List.of(handoffTool, hitlTool));

            AtomicReference<ToolCallOutput> handoffOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("h1", "do_handoff", "{}"),
                    execContext("s-ho", ToolPolicy.PERSONAL_AGENT_FULL),
                    handoffOut::set);
            ToolOutcome.Handoff ho = (ToolOutcome.Handoff) handoffOut.get().outcome();
            assertFalse("Handoff summary must be redacted", ho.summary().contains("sk-proj_1234567890abcdef_xyz"));
            assertFalse("Handoff delta must be redacted", ho.stateDelta().get("k").contains("my_secret_value_1234"));

            // Edited approval args must also pass GuardrailChain
            ToolPort.ExecutionContext guardedCtx = new ToolPort.ExecutionContext(
                    "t-g", "r-g", "s-g", "agent.test", "model:test",
                    ToolPolicy.PERSONAL_AGENT_FULL, List.of(), null,
                    List.of("guardrail.block_forbidden"), () -> false, false);
            AtomicReference<ToolCallOutput> editedOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("g1", "sensitive_op", "{\"target\":\"safe\",\"count\":1}"),
                    guardedCtx,
                    editedOut::set);
            PendingApproval tk = engine.listPendingApprovals("s-g").get(0);
            assertTrue(engine.resolveApproval(ApprovalResolution.allowWithEditedArguments(
                    tk.approvalId(), ApprovalDecisionKind.ALLOW_ONCE, "{\"target\":\"FORBIDDEN\",\"count\":1}")));
            assertEquals(ToolInvocationState.POLICY_DENIED, editedOut.get().state());
            assertEquals("TOOL_GUARDRAIL_BLOCKED", ((ToolOutcome.Failure) editedOut.get().outcome()).errorCode());
            engine.close();
        } finally {
            timer.shutdownNow();
        }
    }

    private static ToolPort.ExecutionContext execContextWithRun(String sessionId, String runId, ToolPolicy policy) {
        return new ToolPort.ExecutionContext(
                "trace-1",
                runId,
                sessionId,
                "agent.test",
                "model:test",
                policy,
                List.of(),
                null,
                List.of(GuardrailChain.ID_SECRET_REDACTOR),
                () -> false,
                false);
    }

    private static ToolEngineImpl createEngine(
            AtomicLong now,
            ScheduledExecutorService timer,
            ArtifactSpillPort spillPort,
            long approvalTimeoutMs) {
        return new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get),
                new HitlPolicyEngine(now::get, timer, ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, approvalTimeoutMs),
                new ToolBatchScheduler(Runnable::run, 4),
                new GuardrailChain(),
                spillPort,
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                ToolEngineImpl.Config.defaults());
    }

    private static ToolPort.ExecutionContext execContext(String sessionId, ToolPolicy policy) {
        return new ToolPort.ExecutionContext(
                "trace-1",
                "run-1",
                sessionId,
                "agent.test",
                "model:test",
                policy,
                List.of(),
                null,
                List.of(GuardrailChain.ID_SECRET_REDACTOR),
                () -> false);
    }

    private static ToolExecutor simpleExecutor(
            ToolSpec spec,
            java.util.function.Function<String, ToolOutcome> fn) {
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                callback.accept(fn.apply(argumentsJson));
            }
        };
    }
}
