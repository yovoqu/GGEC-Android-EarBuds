package com.yovo.agent.demo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.mcp.McpOAuthConfig;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.mcp.McpServerState;
import com.yovo.biz_agent.model.mcp.McpTransportType;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.skill.SkillLifecycleState;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.workflow.JoinPolicy;
import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowInterrupt;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.McpAuthProvider;
import com.yovo.biz_agent.spi.StateReducer;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowNode;
import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.models.YoServiceKind;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.realtime.YoChatGptRealtime;
import com.yovo.lib_ai.realtime.YoLiveSessionOptions;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_ai.realtime.YoRealtimeSessionKind;
import com.yovo.lib_common.log.YoLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 9-Engine Real-Device E2E Verification Suite：
 * 仅通过 {@link YoAgentPlatform} 公开 API + 嵌入式环回 {@link DemoEmbeddedMcpServer}
 * 对全部九大核心引擎（Harness / Policy / Context / Memory / Skill / Tool / MCP / Workflow / Model Gateway）
 * 执行端到端实机验证，并输出结构化 {@code [DEMO_E2E]} 判决日志。
 */
public final class DemoNineEngineSuite {

    private static final String E2E_TAG = "DEMO_E2E";

    public record SuiteSummary(int passed, int failed, @NonNull List<String> details) {
        public boolean allPassed() {
            return failed == 0 && passed > 0;
        }
    }

    /** 可旋转令牌的测试用 McpAuthProvider，用于验证 HTTP 401 静默续签恢复。 */
    public static final class RotatingDemoMcpAuthProvider implements McpAuthProvider {
        private final AtomicReference<String> staleToken = new AtomicReference<>("demo-stale-token-001");
        private final AtomicReference<String> freshToken = new AtomicReference<>("demo-fresh-token-002");
        private final AtomicBoolean forceRefreshObserved = new AtomicBoolean(false);
        private final AtomicReference<String> lastWwwAuthenticate = new AtomicReference<>("");
        private final AtomicInteger acquireCount = new AtomicInteger(0);

        public void configure(@NonNull String initialStale, @NonNull String refreshedFresh) {
            staleToken.set(Objects.requireNonNull(initialStale, "initialStale"));
            freshToken.set(Objects.requireNonNull(refreshedFresh, "refreshedFresh"));
            forceRefreshObserved.set(false);
            lastWwwAuthenticate.set("");
            acquireCount.set(0);
        }

        public boolean forceRefreshObserved() {
            return forceRefreshObserved.get();
        }

        @NonNull
        public String lastWwwAuthenticate() {
            return lastWwwAuthenticate.get();
        }

        public int acquireCount() {
            return acquireCount.get();
        }

        @NonNull
        @Override
        public CompletableFuture<AuthResult> acquireToken(
                @NonNull McpServerConfig config,
                boolean forceRefresh) {
            return resolveAuth(config, forceRefresh, null);
        }

        @NonNull
        @Override
        public CompletableFuture<AuthResult> resolveAuth(
                @NonNull McpServerConfig config,
                boolean forceRefresh,
                @Nullable String wwwAuthenticateHeader) {
            acquireCount.incrementAndGet();
            if (forceRefresh) {
                forceRefreshObserved.set(true);
                if (wwwAuthenticateHeader != null) {
                    lastWwwAuthenticate.set(wwwAuthenticateHeader);
                }
                return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                        new AuthToken(freshToken.get(), "Bearer", System.currentTimeMillis() + 300_000L)));
            }
            return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                    new AuthToken(staleToken.get(), "Bearer", System.currentTimeMillis() + 300_000L)));
        }
    }

    private final YoAgentPlatform platform;
    private final DemoConfigStore configStore;
    private final DemoModelPool modelPool;
    private final DemoTools demoTools;
    private final RotatingDemoMcpAuthProvider mcpAuthProvider;
    private final Consumer<String> consoleSink;

    public DemoNineEngineSuite(
            @NonNull YoAgentPlatform platform,
            @NonNull DemoConfigStore configStore,
            @NonNull DemoModelPool modelPool,
            @NonNull DemoTools demoTools,
            @NonNull RotatingDemoMcpAuthProvider mcpAuthProvider,
            @NonNull Consumer<String> consoleSink) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.configStore = Objects.requireNonNull(configStore, "configStore");
        this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
        this.demoTools = Objects.requireNonNull(demoTools, "demoTools");
        this.mcpAuthProvider = Objects.requireNonNull(mcpAuthProvider, "mcpAuthProvider");
        this.consoleSink = Objects.requireNonNull(consoleSink, "consoleSink");
    }

    @NonNull
    public SuiteSummary runAllEngines() {
        List<String> details = new ArrayList<>();
        int passed = 0;
        int failed = 0;

        DemoEmbeddedMcpServer loopbackServer = new DemoEmbeddedMcpServer();
        try {
            loopbackServer.start();
            modelPool.setLocalLoopbackBaseUrl(loopbackServer.openaiCompatibleBaseUrl());

            if (runEngine("ENGINE_1_HARNESS_LIFECYCLE", () -> verifyEngine1Harness(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_2_POLICY_ENGINE", () -> verifyEngine2Policy(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_3_CONTEXT_ENGINE", () -> verifyEngine3Context(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_4_MEMORY_ENGINE", () -> verifyEngine4Memory(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_5_SKILL_ENGINE", this::verifyEngine5Skill, details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_6_TOOL_ENGINE", () -> verifyEngine6Tool(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_7_MCP_ADAPTER", () -> verifyEngine7Mcp(loopbackServer), details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_8_WORKFLOW_ENGINE", this::verifyEngine8Workflow, details)) {
                passed++;
            } else {
                failed++;
            }
            if (runEngine("ENGINE_9_MODEL_GATEWAY", this::verifyEngine9ModelGateway, details)) {
                passed++;
            } else {
                failed++;
            }
        } catch (Throwable fatal) {
            failed++;
            String msg = "NINE_ENGINE_HARNESS_BOOT FAIL: " + fatal.getMessage();
            details.add(msg);
            YoLog.e(E2E_TAG, msg, fatal);
            consoleSink.accept("[E2E] " + msg);
        } finally {
            platform.governance().setGlobalEnabled(true);
            loopbackServer.setChatCompletionsHandler(null);
            modelPool.setLocalLoopbackBaseUrl(null);
            loopbackServer.close();
        }

        String summaryLine = "NINE_ENGINE_SUMMARY pass=" + passed + " fail=" + failed;
        YoLog.i(E2E_TAG, summaryLine);
        consoleSink.accept("[E2E] " + summaryLine);
        return new SuiteSummary(passed, failed, List.copyOf(details));
    }

    private boolean runEngine(
            @NonNull String engineName,
            @NonNull CheckedAction action,
            @NonNull List<String> details) {
        long start = System.currentTimeMillis();
        YoLog.i(E2E_TAG, "[" + engineName + "] START");
        try {
            action.run();
            long elapsed = System.currentTimeMillis() - start;
            String line = "[" + engineName + "] PASS (" + elapsed + "ms)";
            details.add(line);
            YoLog.i(E2E_TAG, line);
            consoleSink.accept("[E2E] " + line);
            return true;
        } catch (Throwable err) {
            long elapsed = System.currentTimeMillis() - start;
            String line = "[" + engineName + "] FAIL (" + elapsed + "ms): " + err.getMessage();
            details.add(line);
            YoLog.e(E2E_TAG, line, err);
            consoleSink.accept("[E2E] " + line);
            return false;
        }
    }

    // =========================================================================
    // Engine 1 — Agent Harness (submitRun -> pause -> PAUSED -> steer -> resume -> COMPLETED, plus cancelRun)
    // =========================================================================

    private void verifyEngine1Harness(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        String suffix = shortId();
        String slowToolName = "demo_e2e_harness_gate_" + suffix;
        String ownerId = "demo.e2e.harness." + suffix;
        CountDownLatch toolEntered = new CountDownLatch(1);
        CountDownLatch toolRelease = new CountDownLatch(1);

        ToolExecutor gateTool = createSimpleTool(
                slowToolName,
                ToolRiskTier.TIER_0_READ_ONLY,
                (ctx, args, cb) -> {
                    toolEntered.countDown();
                    try {
                        toolRelease.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    cb.accept(ToolOutcome.Respond.json("{\"gate\":\"released\"}"));
                });

        AgentSubscription toolSub = platform.extensions().registerTool(ownerId, gateTool);
        String sessionId = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        String cancelSessionId = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        try {
            AtomicInteger stepCounter = new AtomicInteger(0);
            AtomicReference<String> step2RequestBody = new AtomicReference<>("");
            server.setChatCompletionsHandler((body, callIdx) -> {
                int step = stepCounter.incrementAndGet();
                if (step == 1) {
                    return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                            "call_harness_1", resolveWireToolName(body, slowToolName), "{}", 0L);
                }
                step2RequestBody.set(body);
                return DemoEmbeddedMcpServer.LocalChatResponse.text(
                        "HARNESS_RESUMED_OK_WITH_STEER");
            });

            RunRequest req = RunRequest.ofText(
                    sessionId,
                    YoBotAgentPlugin.AGENT_ID,
                    "Trigger harness lifecycle gate tool",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF);

            List<AgentRunState> observedStates = new CopyOnWriteArrayList<>();
            RunHandle handle = platform.runs().submitRun(req);
            AgentSubscription evSub = handle.subscribe(ev -> {
                if (ev instanceof RunEvent.StateChanged sc) {
                    observedStates.add(sc.currentState());
                }
            });
            try {
                assertTrue(toolEntered.await(10, TimeUnit.SECONDS),
                        "Harness gate tool did not start within 10s");

                // 1) Request pause while tool is running so ReasoningLoop pauses at the safe boundary after tool batch
                boolean pausedAccepted = platform.runs().pauseRun(handle.runId(), "e2e_harness_pause");
                assertTrue(pausedAccepted, "pauseRun must return true for active run");

                // 2) Inject steering instruction before resuming
                boolean steered = platform.runs().steerRun(
                        handle.runId(), "E2E_STEER_DIRECTIVE: confirm checkpoint resume");
                assertTrue(steered, "steerRun must return true for active run");

                // Release tool so ReasoningLoop hits PauseGate -> PAUSED
                toolRelease.countDown();

                Boolean reachedPaused = awaitCondition(10_000L, () ->
                        handle.state() == AgentRunState.PAUSED ? Boolean.TRUE : null);
                assertTrue(Boolean.TRUE.equals(reachedPaused),
                        "Run did not enter PAUSED state; observed=" + observedStates + " current=" + handle.state());

                // 3) Resume paused run -> COMPLETED
                boolean resumed = platform.runs().resumeRun(handle.runId(), "e2e_resume_note");
                assertTrue(resumed, "resumeRun must return true while PAUSED");

                RunResult result = handle.awaitCompletion().get(15, TimeUnit.SECONDS);
                assertTrue(result.finalState() == AgentRunState.COMPLETED,
                        "Expected COMPLETED after resume, got " + result.finalState() + " err=" + result.error());
                assertTrue(observedStates.contains(AgentRunState.PAUSED),
                        "StateChanged event stream must record PAUSED");
                assertTrue(step2RequestBody.get().contains("E2E_STEER_DIRECTIVE"),
                        "Second reasoning step request must include injected STEER directive");
            } finally {
                evSub.cancel();
            }

            // 4) Verify cancelRun transitions active run cleanly to CANCELLED
            CountDownLatch cancelEntered = new CountDownLatch(1);
            server.setChatCompletionsHandler((body, callIdx) -> {
                cancelEntered.countDown();
                return DemoEmbeddedMcpServer.LocalChatResponse.textDelayed("SHOULD_BE_CANCELLED", 8_000L);
            });
            RunHandle cancelHandle = platform.runs().submitRun(RunRequest.ofText(
                    cancelSessionId,
                    YoBotAgentPlugin.AGENT_ID,
                    "Run to be cancelled",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF));
            assertTrue(cancelEntered.await(10, TimeUnit.SECONDS),
                    "Cancel test request never reached local server");
            boolean cancelled = platform.runs().cancelRun(cancelHandle.runId(), "e2e_cancel_check");
            assertTrue(cancelled, "cancelRun must return true for in-flight run");
            RunResult cancelResult = cancelHandle.awaitCompletion().get(10, TimeUnit.SECONDS);
            assertTrue(cancelResult.finalState() == AgentRunState.CANCELLED,
                    "Expected CANCELLED after cancelRun, got " + cancelResult.finalState());
        } finally {
            toolRelease.countDown();
            toolSub.cancel();
            platform.extensions().unregisterToolsByOwner(ownerId);
            platform.conversations().delete(sessionId);
            platform.conversations().delete(cancelSessionId);
        }
    }

    // =========================================================================
    // Engine 2 — Policy Engine (Global Disable block + PolicyAuditRecord + SecretRedactor + HITL Audit)
    // =========================================================================

    private void verifyEngine2Policy(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        String blockedSession = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        String redactAndHitlSession = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        try {
            int auditsBefore = platform.governance().recentPolicyAudits().size();

            // 1) Disable globally -> submitRun must be blocked and record PolicyAuditRecord
            platform.governance().setGlobalEnabled(false);
            assertTrue(!platform.governance().isGlobalEnabled(), "isGlobalEnabled must reflect false");

            RunHandle blockedHandle = platform.runs().submitRun(RunRequest.ofText(
                    blockedSession,
                    YoBotAgentPlugin.AGENT_ID,
                    "Blocked while global disabled",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF));
            RunResult blockedResult = blockedHandle.awaitCompletion().get(10, TimeUnit.SECONDS);
            assertTrue(blockedResult.finalState() == AgentRunState.FAILED,
                    "Run must FAIL when globalEnabled=false, got " + blockedResult.finalState());

            platform.governance().setGlobalEnabled(true);
            assertTrue(platform.governance().isGlobalEnabled(), "isGlobalEnabled must restore to true");

            List<PolicyAuditRecord> afterBlockAudits = platform.governance().recentPolicyAudits();
            assertTrue(afterBlockAudits.size() > auditsBefore,
                    "PolicyEngine must record PolicyAuditRecord on global-disabled block");
            boolean sawBlockAudit = false;
            for (PolicyAuditRecord rec : afterBlockAudits) {
                if ("DENY".equalsIgnoreCase(rec.verdictKind()) || "BLOCK".equalsIgnoreCase(rec.verdictKind())) {
                    sawBlockAudit = true;
                    break;
                }
            }
            assertTrue(sawBlockAudit, "Expected DENY/BLOCK verdict in recentPolicyAudits");

            // 2) Verify HITL approval policy audit + SecretRedactor output sanitization
            String fakeSecret = "sk-proj-DemoE2ESecretLeak1234567890ABCDEF";
            int alertBefore = demoTools.alertCallCount();
            AtomicInteger turnIdx = new AtomicInteger(0);
            server.setChatCompletionsHandler((body, idx) -> {
                if (turnIdx.incrementAndGet() == 1) {
                    return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                            "call_policy_hitl",
                            resolveWireToolName(body, "demo_send_external_alert"),
                            "{\"recipient\":\"policy-audit\",\"message\":\"e2e-hitl\"}",
                            0L);
                }
                return DemoEmbeddedMcpServer.LocalChatResponse.text(
                        "Alert dispatched cleanly. Debug token=" + fakeSecret);
            });

            RunHandle hitlHandle = platform.runs().submitRun(RunRequest.ofText(
                    redactAndHitlSession,
                    YoBotAgentPlugin.AGENT_ID,
                    "Send HITL alert and echo diagnostic token",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF));

            PendingApproval pending = awaitCondition(10_000L, () -> {
                for (PendingApproval p : platform.governance().snapshot().pendingApprovals()) {
                    if (matchesToolName(p.toolName(), "demo_send_external_alert")
                            && hitlHandle.runId().equals(p.runId())) {
                        return p;
                    }
                }
                return null;
            });
            assertTrue(pending != null, "Expected HITL PendingApproval for TIER_2_CONSEQUENTIAL_HITL tool");
            boolean approved = platform.runs().resolveApproval(
                    hitlHandle.runId(), ApprovalResolution.allowOnce(pending.approvalId()));
            assertTrue(approved, "resolveApproval must return true for pending HITL ticket");

            RunResult hitlResult = hitlHandle.awaitCompletion().get(15, TimeUnit.SECONDS);
            assertTrue(hitlResult.finalState() == AgentRunState.COMPLETED,
                    "Expected COMPLETED after HITL approval, got " + hitlResult.finalState());
            assertTrue(demoTools.alertCallCount() == alertBefore + 1,
                    "HITL alert tool must execute once after approval");
            String finalText = hitlResult.finalAssistantMessage() != null
                    ? hitlResult.finalAssistantMessage().plainText() : "";
            assertTrue(!finalText.contains(fakeSecret),
                    "SecretRedactor failed to redact API key from assistant output: " + finalText);
            assertTrue(finalText.contains("REDACTED"),
                    "Expected REDACTED placeholder in sanitized output: " + finalText);

            List<PolicyAuditRecord> finalAudits = platform.governance().recentPolicyAudits();
            boolean sawHitlAudit = false;
            boolean sawRedactAudit = false;
            for (PolicyAuditRecord rec : finalAudits) {
                if ("REQUIRE_APPROVAL".equalsIgnoreCase(rec.verdictKind())
                        || "APPROVAL_RESOLVED".equalsIgnoreCase(rec.verdictKind())
                        || (rec.subject() != null && rec.subject().contains("demo_send_external_alert"))) {
                    sawHitlAudit = true;
                }
                if ("SANITIZE".equalsIgnoreCase(rec.verdictKind())
                        || (rec.ruleId() != null && rec.ruleId().toLowerCase().contains("redact"))) {
                    sawRedactAudit = true;
                }
            }
            assertTrue(sawHitlAudit, "Expected HITL approval audit entry in recentPolicyAudits");
            YoLog.i(E2E_TAG, "[ENGINE_2_POLICY_ENGINE] auditsTotal=" + finalAudits.size()
                    + " hitlAudit=" + sawHitlAudit + " redactAudit=" + sawRedactAudit);
        } finally {
            platform.governance().setGlobalEnabled(true);
            platform.conversations().delete(blockedSession);
            platform.conversations().delete(redactAndHitlSession);
        }
    }

    // =========================================================================
    // Engine 3 — Context Engine (Multi-turn history + rename + persistence + delete)
    // =========================================================================

    private void verifyEngine3Context(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        String turn1Marker = "CTX_TURN1_" + shortId();
        String turn2Marker = "CTX_TURN2_" + shortId();
        String renamedTitle = "E2E Context Session " + shortId();
        AtomicReference<String> turn2CapturedBody = new AtomicReference<>("");
        AtomicInteger callSeq = new AtomicInteger(0);

        server.setChatCompletionsHandler((body, idx) -> {
            int n = callSeq.incrementAndGet();
            if (n == 1) {
                return DemoEmbeddedMcpServer.LocalChatResponse.text("ACK_" + turn1Marker);
            }
            turn2CapturedBody.set(body);
            return DemoEmbeddedMcpServer.LocalChatResponse.text("ACK_" + turn2Marker);
        });

        String sessionId = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        try {
            platform.conversations().rename(sessionId, renamedTitle);

            platform.conversations().sendUserMessage(
                    sessionId,
                    List.of(new ContentPart.Text("Remember context token " + turn1Marker)),
                    DemoModelPool.LOCAL_LOOPBACK_REF);
            AgentSessionSnapshot afterTurn1 = awaitCondition(12_000L, () -> {
                AgentSessionSnapshot s = platform.governance().snapshot().activeTextSession();
                return (s != null && sessionId.equals(s.sessionId()) && countCompletedAssistant(s) >= 1) ? s : null;
            });
            assertTrue(afterTurn1 != null, "Turn 1 did not complete in Context Engine");

            platform.conversations().sendUserMessage(
                    sessionId,
                    List.of(new ContentPart.Text("Follow-up context token " + turn2Marker)),
                    DemoModelPool.LOCAL_LOOPBACK_REF);
            AgentSessionSnapshot afterTurn2 = awaitCondition(12_000L, () -> {
                AgentSessionSnapshot s = platform.governance().snapshot().activeTextSession();
                return (s != null && sessionId.equals(s.sessionId()) && countCompletedAssistant(s) >= 2) ? s : null;
            });
            assertTrue(afterTurn2 != null, "Turn 2 did not complete in Context Engine");
            assertTrue(afterTurn2.messages().size() >= 4,
                    "Expected >= 4 persisted messages across 2 turns, got " + afterTurn2.messages().size());
            assertTrue(turn2CapturedBody.get().contains(turn1Marker),
                    "Turn 2 assembled prompt context must include Turn 1 history marker");

            platform.conversations().refreshHistory();
            AgentSessionSummary renamedSummary = awaitCondition(5_000L, () ->
                    findSessionSummary(platform.governance().snapshot(), sessionId));
            assertTrue(renamedSummary != null && renamedTitle.equals(renamedSummary.title()),
                    "Renamed session title not persisted in sessionHistory: " + renamedSummary);

            // Delete session and verify clean removal
            platform.conversations().delete(sessionId);
            platform.conversations().refreshHistory();
            Boolean removed = awaitCondition(5_000L, () ->
                    findSessionSummary(platform.governance().snapshot(), sessionId) == null ? Boolean.TRUE : null);
            assertTrue(Boolean.TRUE.equals(removed), "Deleted session still present in sessionHistory");
        } finally {
            platform.conversations().delete(sessionId);
        }
    }

    // =========================================================================
    // Engine 4 — Memory Engine (Core blocks + DocumentVault + searchAsOf + forgetByTopic + sleep + export)
    // =========================================================================

    private void verifyEngine4Memory(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        assertTrue(platform.memory().mode() == MemoryBackendMode.DOCUMENT_VAULT,
                "Expected DOCUMENT_VAULT memory mode, got " + platform.memory().mode());
        assertTrue(platform.memory().isEnabled(), "Memory engine must be enabled");

        String suffix = shortId();
        String topic = "e2e_mem_topic_" + suffix;
        String buildingAlpha = "BuildingAlpha_" + suffix;
        String buildingBeta = "BuildingBeta_" + suffix;
        String coreMarker = "CORE_PREF_" + suffix;

        // 1) Core block update + append
        List<CoreMemoryBlock> initialBlocks = platform.memory().listCoreBlocks();
        assertTrue(!initialBlocks.isEmpty(), "Core memory blocks must be initialized");
        String existingUserContent = "";
        for (CoreMemoryBlock b : initialBlocks) {
            if ("USER".equalsIgnoreCase(b.key())) {
                existingUserContent = b.content();
                break;
            }
        }
        try {
            platform.memory().appendCoreBlock("USER", "E2E preference marker: " + coreMarker);
            boolean foundCoreMarker = false;
            for (CoreMemoryBlock b : platform.memory().listCoreBlocks()) {
                if ("USER".equalsIgnoreCase(b.key()) && b.content().contains(coreMarker)) {
                    foundCoreMarker = true;
                    break;
                }
            }
            assertTrue(foundCoreMarker, "appendCoreBlock did not persist marker in USER block");

            // 2) Persist two bi-temporal versions of a structured fact via builtin save_memory tool
            String memSession = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
            long tBetweenVersions;
            try {
                // Save initial version of fact via save_memory
                AtomicInteger step = new AtomicInteger(0);
                server.setChatCompletionsHandler((body, idx) -> {
                    int s = step.incrementAndGet();
                    if (s == 1) {
                        return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                                "call_mem_initial",
                                "save_memory",
                                "{\"title\":\"" + topic + "\",\"content\":\"User desk is in " + buildingAlpha + " for " + topic + "\","
                                        + "\"category\":\"FACT\",\"subject\":\"" + topic + "\","
                                        + "\"predicate\":\"desk_location\",\"object_value\":\"" + buildingAlpha + "\","
                                        + "\"tags\":[\"" + topic + "\"]}",
                                0L);
                    }
                    return DemoEmbeddedMcpServer.LocalChatResponse.text("Saved initial fact");
                });

                RunResult r1 = platform.runs().submitRun(RunRequest.ofText(
                        memSession, YoBotAgentPlugin.AGENT_ID, "Save initial fact", System.currentTimeMillis())
                        .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF))
                        .awaitCompletion().get(12, TimeUnit.SECONDS);
                assertTrue(r1.finalState() == AgentRunState.COMPLETED, "Memory initial save run failed: " + r1.error());

                sleepMs(80L);
                tBetweenVersions = System.currentTimeMillis();
                sleepMs(80L);

                // Save superseding version for same (subject, predicate)
                step.set(0);
                server.setChatCompletionsHandler((body, idx) -> {
                    int s = step.incrementAndGet();
                    if (s == 1) {
                        return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                                "call_mem_updated",
                                "save_memory",
                                "{\"title\":\"" + topic + "\",\"content\":\"User desk moved to " + buildingBeta + " for " + topic + "\","
                                        + "\"category\":\"FACT\",\"subject\":\"" + topic + "\","
                                        + "\"predicate\":\"desk_location\",\"object_value\":\"" + buildingBeta + "\","
                                        + "\"tags\":[\"" + topic + "\"]}",
                                0L);
                    }
                    return DemoEmbeddedMcpServer.LocalChatResponse.text("Saved updated fact");
                });

                RunResult r2 = platform.runs().submitRun(RunRequest.ofText(
                        memSession, YoBotAgentPlugin.AGENT_ID, "Save updated fact", System.currentTimeMillis())
                        .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF))
                        .awaitCompletion().get(12, TimeUnit.SECONDS);
                assertTrue(r2.finalState() == AgentRunState.COMPLETED, "Memory updated save run failed: " + r2.error());
            } finally {
                platform.conversations().delete(memSession);
            }

            // 3) Current search should return buildingBeta; bi-temporal searchAsOf(tBetweenVersions) should return buildingAlpha
            MemoryQuery query = new MemoryQuery(topic, null, Set.of(MemoryScope.GLOBAL), 5, false)
                    .withLiveEmbeddingPolicy(false, null);
            List<MemoryHit> currentHits = platform.memory().search(query);
            assertTrue(!currentHits.isEmpty(), "Current memory search returned 0 hits for " + topic);
            assertTrue(containsFactText(currentHits, buildingBeta),
                    "Current memory search must reflect latest " + buildingBeta + " fact");

            List<MemoryHit> historicalHits = platform.memory().searchAsOf(query, tBetweenVersions);
            assertTrue(containsFactText(historicalHits, buildingAlpha),
                    "Bi-temporal searchAsOf must recover historical " + buildingAlpha + " fact");

            // 4) Trigger sleep consolidation + export Markdown report
            platform.memory().triggerSleepConsolidation();
            String report = platform.memory().exportMarkdownReport();
            assertTrue(report != null && !report.isBlank()
                            && report.contains("# Memory Report")
                            && (report.contains(topic) || report.contains(buildingBeta)),
                    "exportMarkdownReport must produce non-empty report containing active fact for " + topic);

            // 5) Cascade forgetByTopic and verify fact is purged from active search
            int forgotten = platform.memory().forgetByTopic(topic);
            assertTrue(forgotten >= 1, "forgetByTopic must purge facts for " + topic + ", got " + forgotten);
            List<MemoryHit> afterForget = platform.memory().search(query);
            assertTrue(!containsFactText(afterForget, buildingBeta) && !containsFactText(afterForget, topic),
                    "Fact must be absent from active search after forgetByTopic");
        } finally {
            platform.memory().forgetByTopic("e2e_mem_topic_");
            platform.memory().updateCoreBlock("USER", existingUserContent);
        }
    }

    // =========================================================================
    // Engine 5 — Skill Engine (register -> listAvailable -> disable -> enable -> reloadAll -> inspections)
    // =========================================================================

    private void verifyEngine5Skill() {
        String suffix = shortId();
        String ownerId = "demo.e2e.skill." + suffix;
        String skillName = "demo-e2e-skill-" + suffix;
        SkillDescriptor descriptor = new SkillDescriptor(
                "demo.e2e." + suffix,
                skillName,
                "Verify Skill Engine registration, disable/enable toggle, and reloadAll diagnostics.",
                Set.of("demo_device_telemetry"),
                List.of());

        AgentSubscription sub = platform.extensions().registerSkill(
                ownerId,
                descriptor,
                "# Demo E2E Skill\nUse `demo_device_telemetry` to validate skill availability.");
        try {
            platform.skills().reloadAll();
            assertTrue(hasAvailableSkill(skillName), "Newly registered skill must appear in listAvailable()");

            platform.skills().disableSkill(skillName);
            assertTrue(!hasAvailableSkill(skillName), "Disabled skill must disappear from listAvailable()");
            assertTrue(hasInspectionWithState(skillName, SkillLifecycleState.DISABLED),
                    "listAllInspections() must report DISABLED state for " + skillName);

            platform.skills().enableSkill(skillName);
            assertTrue(hasAvailableSkill(skillName), "Re-enabled skill must return to listAvailable()");

            platform.skills().reloadAll();
            List<SkillInspectionRecord> inspections = platform.skills().listAllInspections();
            assertTrue(!inspections.isEmpty() && hasAvailableSkill(skillName),
                    "Skill must remain healthy and discoverable after reloadAll()");
        } finally {
            sub.cancel();
            platform.extensions().unregisterSkillsByOwner(ownerId);
        }
        assertTrue(!hasAvailableSkill(skillName), "Unregistered skill must be removed from listAvailable()");
    }

    // =========================================================================
    // Engine 6 — Tool Engine (DemoTools 4-tier spectrum + registerTool / unregisterToolsByOwner)
    // =========================================================================

    private void verifyEngine6Tool(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        String suffix = shortId();
        String dynOwner = "demo.e2e.tool.owner." + suffix;
        String dynToolName = "demo_e2e_dyn_tool_" + suffix;
        AtomicInteger dynCalls = new AtomicInteger(0);

        ToolExecutor dynTool = createSimpleTool(
                dynToolName,
                ToolRiskTier.TIER_0_READ_ONLY,
                (ctx, args, cb) -> {
                    int n = dynCalls.incrementAndGet();
                    cb.accept(ToolOutcome.Respond.json("{\"dynamic_ok\":true,\"count\":" + n + "}"));
                });

        int telemetryBefore = demoTools.telemetryCallCount();
        int lampBefore = demoTools.lampCallCount();
        int reportBefore = demoTools.reportCallCount();

        AgentSubscription dynSub = platform.extensions().registerTool(dynOwner, dynTool);
        String sessionId = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        try {
            // Invoke telemetry (TIER_0), lamp mutation (TIER_1), async background report, and dynamic tool
            AtomicInteger step = new AtomicInteger(0);
            AtomicReference<String> dynWireNameRef = new AtomicReference<>(dynToolName);
            server.setChatCompletionsHandler((body, idx) -> switch (step.incrementAndGet()) {
                case 1 -> DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                        "call_t1", resolveWireToolName(body, "demo_device_telemetry"), "{}", 0L);
                case 2 -> DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                        "call_t2", resolveWireToolName(body, "demo_set_lamp_state"),
                        "{\"color\":\"emerald\",\"brightness\":75}", 0L);
                case 3 -> DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                        "call_t3", resolveWireToolName(body, "demo_analyze_long_report"),
                        "{\"topic\":\"e2e_tools\"}", 0L);
                case 4 -> {
                    String dynWire = resolveWireToolName(body, dynToolName);
                    dynWireNameRef.set(dynWire);
                    yield DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                            "call_t4", dynWire, "{}", 0L);
                }
                default -> DemoEmbeddedMcpServer.LocalChatResponse.text("TOOL_ENGINE_SPECTRUM_OK");
            });

            RunResult result = platform.runs().submitRun(RunRequest.ofText(
                    sessionId,
                    YoBotAgentPlugin.AGENT_ID,
                    "Execute DemoTools spectrum + dynamic tool",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF))
                    .awaitCompletion().get(20, TimeUnit.SECONDS);

            assertTrue(result.finalState() == AgentRunState.COMPLETED,
                    "Tool spectrum run failed: " + result.finalState() + " err=" + result.error());
            assertTrue(demoTools.telemetryCallCount() == telemetryBefore + 1, "demo_device_telemetry not invoked");
            assertTrue(demoTools.lampCallCount() == lampBefore + 1, "demo_set_lamp_state not invoked");
            assertTrue("emerald@75%".equals(demoTools.currentLampState()),
                    "Lamp state did not mutate to emerald@75%: " + demoTools.currentLampState());
            assertTrue(demoTools.reportCallCount() == reportBefore + 1, "demo_analyze_long_report not invoked");
            assertTrue(dynCalls.get() == 1, "Dynamic registered tool must execute once");

            // Unregister dynamic tool by owner and confirm it is no longer routable
            dynSub.cancel();
            platform.extensions().unregisterToolsByOwner(dynOwner);

            AtomicInteger step2 = new AtomicInteger(0);
            AtomicReference<String> afterUnregBody = new AtomicReference<>("");
            server.setChatCompletionsHandler((body, idx) -> {
                if (step2.incrementAndGet() == 1) {
                    return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                            "call_t5", dynWireNameRef.get(), "{}", 0L);
                }
                afterUnregBody.set(body);
                return DemoEmbeddedMcpServer.LocalChatResponse.text("UNREG_CONFIRMED");
            });

            RunResult unregResult = platform.runs().submitRun(RunRequest.ofText(
                    sessionId,
                    YoBotAgentPlugin.AGENT_ID,
                    "Attempt calling unregistered dynamic tool",
                    System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF))
                    .awaitCompletion().get(15, TimeUnit.SECONDS);
            assertTrue(unregResult.finalState() == AgentRunState.COMPLETED,
                    "Post-unregister run failed: " + unregResult.error());
            assertTrue(dynCalls.get() == 1,
                    "Unregistered dynamic tool must NOT execute again; calls=" + dynCalls.get());
        } finally {
            dynSub.cancel();
            platform.extensions().unregisterToolsByOwner(dynOwner);
            platform.conversations().delete(sessionId);
        }
    }

    // =========================================================================
    // Engine 7 — MCP Adapter (401 silent refresh + READY + Tool/Resource/Prompt + Skill normalization + Last-Event-ID SSE reconnect + cleanup)
    // =========================================================================

    private void verifyEngine7Mcp(@NonNull DemoEmbeddedMcpServer server) throws Exception {
        String serverId = "demo_mcp_" + shortId();
        String staleToken = "demo-stale-tok-" + shortId();
        String freshToken = "demo-fresh-tok-" + shortId();

        mcpAuthProvider.configure(staleToken, freshToken);
        server.setRequiredFreshBearerToken(freshToken);
        server.setCloseFirstSseAfterPriming(true);

        McpServerConfig config = McpServerConfig.builder(
                        serverId,
                        McpTransportType.STREAMABLE_HTTP,
                        server.mcpEndpointUrl())
                .displayName("Demo Embedded Loopback MCP")
                .oauthConfig(new McpOAuthConfig(
                        "https://auth.demo.local",
                        null,
                        server.mcpEndpointUrl(),
                        List.of("mcp:tools", "mcp:resources", "mcp:prompts")))
                .defaultRiskFloor(ToolRiskTier.TIER_0_READ_ONLY)
                .requestTimeoutMs(10_000L)
                .build();

        String mcpRunSession = platform.conversations().create(YoBotAgentPlugin.AGENT_ID);
        try {
            platform.mcp().addServer(config);
            McpServerSnapshot snap = platform.mcp().connect(serverId).get(15, TimeUnit.SECONDS);
            assertTrue(snap.state() == McpServerState.READY,
                    "Expected MCP server READY after 401 refresh, got " + snap.state() + " err=" + snap.lastError());
            assertTrue(DemoEmbeddedMcpServer.SESSION_ID.equals(snap.mcpSessionId()),
                    "Expected negotiated Mcp-Session-Id=" + DemoEmbeddedMcpServer.SESSION_ID
                            + ", got " + snap.mcpSessionId());
            assertTrue(server.unauthorized401Count() >= 1 && mcpAuthProvider.forceRefreshObserved(),
                    "HTTP 401 silent token refresh was not exercised! 401s=" + server.unauthorized401Count()
                            + " forceRefresh=" + mcpAuthProvider.forceRefreshObserved());
            assertTrue(snap.toolCount() >= 1 && snap.resourceCount() >= 1 && snap.promptCount() >= 1,
                    "Expected synced tools/resources/prompts >= 1, snap=" + snap);

            // 1) Verify MCP Prompt (demo_incident_triage) auto-normalized to kebab-case Skill (demo-incident-triage)
            Boolean promptSkillReady = awaitCondition(5_000L, () ->
                    hasAvailableSkill(DemoEmbeddedMcpServer.PROMPT_NORMALIZED_SKILL_NAME) ? Boolean.TRUE : null);
            assertTrue(Boolean.TRUE.equals(promptSkillReady),
                    "MCP prompt '" + DemoEmbeddedMcpServer.PROMPT_RAW_NAME
                            + "' must hot-reload as kebab-case skill '"
                            + DemoEmbeddedMcpServer.PROMPT_NORMALIZED_SKILL_NAME + "'");

            // 2) Verify resources/list + resources/read + prompts/list + prompts/get
            List<McpResourceDefinition> resources = platform.mcp().listResources(serverId);
            assertTrue(!resources.isEmpty(), "Expected discovered MCP resources");
            List<ContentPart> readParts = platform.mcp()
                    .readResource(serverId, DemoEmbeddedMcpServer.RESOURCE_URI)
                    .get(8, TimeUnit.SECONDS);
            assertTrue(!readParts.isEmpty() && readParts.get(0) instanceof ContentPart.Text t
                    && t.text().contains("HEALTHY"),
                    "MCP resources/read did not return expected HEALTHY payload");

            List<McpPromptDefinition> prompts = platform.mcp().listPrompts(serverId);
            assertTrue(!prompts.isEmpty(), "Expected discovered MCP prompts");
            List<McpPromptMessage> promptMsgs = platform.mcp()
                    .getPrompt(serverId, DemoEmbeddedMcpServer.PROMPT_RAW_NAME, Map.of("severity", "P1"))
                    .get(8, TimeUnit.SECONDS);
            assertTrue(!promptMsgs.isEmpty(), "MCP prompts/get returned empty messages");

            // 3) Verify MCP tool (mcp__<serverId>__mcp_demo_calc) actually executes via Tool Engine + JSON-RPC tools/call
            String namespacedTool = "mcp__" + serverId + "__" + DemoEmbeddedMcpServer.TOOL_CALC;
            AtomicInteger step = new AtomicInteger(0);
            AtomicReference<String> toolResultSeenByLlm = new AtomicReference<>("");
            server.setChatCompletionsHandler((body, idx) -> {
                if (step.incrementAndGet() == 1) {
                    return DemoEmbeddedMcpServer.LocalChatResponse.toolCall(
                            "call_mcp_calc", namespacedTool, "{\"a\":19,\"b\":23}", 0L);
                }
                toolResultSeenByLlm.set(body);
                return DemoEmbeddedMcpServer.LocalChatResponse.text("MCP_CALC_RESULT_42");
            });
            RunResult mcpRunResult = platform.runs().submitRun(RunRequest.ofText(
                    mcpRunSession, YoBotAgentPlugin.AGENT_ID, "Calculate 19 + 23 via MCP", System.currentTimeMillis())
                    .withModelOverride(DemoModelPool.LOCAL_LOOPBACK_REF))
                    .awaitCompletion().get(15, TimeUnit.SECONDS);
            assertTrue(mcpRunResult.finalState() == AgentRunState.COMPLETED,
                    "MCP tool run failed: " + mcpRunResult.error());
            assertTrue(server.toolCallCount() >= 1 && toolResultSeenByLlm.get().contains("42"),
                    "MCP tools/call did not return computed sum=42");

            // 4) Verify GET SSE priming + soft reconnect with Last-Event-ID: demo-evt-1
            Boolean sseReconnected = awaitCondition(8_000L, () ->
                    server.observedLastEventIds().contains(DemoEmbeddedMcpServer.PRIMING_EVENT_ID)
                            ? Boolean.TRUE : null);
            assertTrue(Boolean.TRUE.equals(sseReconnected),
                    "Expected SSE soft reconnect carrying Last-Event-ID=" + DemoEmbeddedMcpServer.PRIMING_EVENT_ID
                            + ", observed=" + server.observedLastEventIds() + " gets=" + server.sseGetCount());

            // 5) Disconnect & removeServer -> prompt skill must be atomically removed
            platform.mcp().disconnect(serverId).get(8, TimeUnit.SECONDS);
            platform.mcp().removeServer(serverId);
            Boolean skillCleaned = awaitCondition(5_000L, () ->
                    !hasAvailableSkill(DemoEmbeddedMcpServer.PROMPT_NORMALIZED_SKILL_NAME) ? Boolean.TRUE : null);
            assertTrue(Boolean.TRUE.equals(skillCleaned),
                    "MCP prompt skill must be removed after disconnect/removeServer");
        } finally {
            server.setRequiredFreshBearerToken(null);
            server.setCloseFirstSseAfterPriming(false);
            try {
                platform.mcp().disconnect(serverId).get(3, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            platform.mcp().removeServer(serverId);
            platform.conversations().delete(mcpRunSession);
        }
    }

    // =========================================================================
    // Engine 8 — Workflow Engine (Parallel Fork WAIT_ALL + Pause/Resume + Interrupt/Resume + Time-Travel Fork + Saga Rollback)
    // =========================================================================

    private void verifyEngine8Workflow() throws Exception {
        String suffix = shortId();
        String mainGraphId = "demo.e2e.wf.main." + suffix;
        String sagaGraphId = "demo.e2e.wf.saga." + suffix;

        CountDownLatch branchAEntered = new CountDownLatch(1);
        CountDownLatch branchARelease = new CountDownLatch(1);
        AtomicBoolean pauseGateActive = new AtomicBoolean(true);

        // 1) Main DAG: start -> parallel_fork(branch_a, branch_b, WAIT_ALL) -> join -> approval_gate(interrupt) -> finish
        WorkflowDefinition mainGraph = WorkflowDefinition.builder(mainGraphId)
                .setReducer("trace", StateReducer.listAppend())
                .setReducer("score", StateReducer.numericSum())
                .addNode("start", ctx -> WorkflowNode.StatePatch.builder()
                        .put("trace", List.of("start"))
                        .put("score", 10L)
                        .build())
                .addNode("branch_a", ctx -> {
                    if (pauseGateActive.get()) {
                        branchAEntered.countDown();
                        branchARelease.await(10, TimeUnit.SECONDS);
                    }
                    return WorkflowNode.StatePatch.builder()
                            .put("trace", List.of("branch_a"))
                            .put("score", 20L)
                            .build();
                })
                .addNode("branch_b", ctx -> WorkflowNode.StatePatch.builder()
                        .put("trace", List.of("branch_b"))
                        .put("score", 30L)
                        .build())
                .addNode("join", ctx -> {
                    long currentScore = ((Number) ctx.state().getOrDefault("score", 0L)).longValue();
                    long bonus = ((Number) ctx.state().getOrDefault("override_bonus", 0L)).longValue();
                    return WorkflowNode.StatePatch.builder()
                            .put("trace", List.of("join"))
                            .put("score", bonus)
                            .put("joined_seen", currentScore)
                            .build();
                })
                .addNode("approval_gate", ctx -> {
                    Object answer = ctx.interrupt("Approve workflow continuation?", "{\"type\":\"string\"}");
                    return WorkflowNode.StatePatch.builder()
                            .put("trace", List.of("approval:" + answer))
                            .put("approved_payload", String.valueOf(answer))
                            .build();
                })
                .addNode("finish", ctx -> WorkflowNode.StatePatch.of("trace", List.of("finish")))
                .addParallelFork("fork_ab", List.of("branch_a", "branch_b"), "join", JoinPolicy.WAIT_ALL)
                .addEdge("start", "fork_ab")
                .addEdge("branch_a", "join")
                .addEdge("branch_b", "join")
                .addEdge("join", "approval_gate")
                .addEdge("approval_gate", "finish")
                .addEdge("finish", WorkflowDefinition.END)
                .setEntry("start")
                .build();

        platform.workflows().registerGraph(mainGraph);
        String runId = platform.workflows().startGraph(mainGraphId, Map.of("initiator", "demo_e2e"));

        try {
            assertTrue(branchAEntered.await(10, TimeUnit.SECONDS),
                    "Workflow parallel branch_a did not start within 10s");

            // Pause at next Superstep boundary
            platform.workflows().pause(runId, "e2e_wf_pause");
            branchARelease.countDown();

            WorkflowStateSnapshot pausedSnap = awaitCondition(10_000L, () -> {
                WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(runId);
                return s != null && s.state() == WorkflowRunState.PAUSED ? s : null;
            });
            assertTrue(pausedSnap != null, "Workflow did not enter PAUSED state");
            int pausedSuperstep = pausedSnap.superstep();

            // Resume paused workflow -> advances through join -> hits interrupt() -> SUSPENDED_FOR_INPUT
            platform.workflows().resumePaused(runId);
            WorkflowStateSnapshot suspendedSnap = awaitCondition(10_000L, () -> {
                WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(runId);
                return s != null && s.state() == WorkflowRunState.SUSPENDED_FOR_INPUT ? s : null;
            });
            assertTrue(suspendedSnap != null && suspendedSnap.pendingInterrupt() != null,
                    "Workflow did not enter SUSPENDED_FOR_INPUT with pendingInterrupt");
            WorkflowInterrupt interrupt = suspendedSnap.pendingInterrupt();

            // Resume interrupt() with approval payload -> COMPLETED
            platform.workflows().resumeGraph(runId, new WorkflowCommand.Resume(interrupt.interruptId(), "APPROVED_OK"));
            WorkflowStateSnapshot completedSnap = awaitCondition(10_000L, () -> {
                WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(runId);
                return s != null && s.state() == WorkflowRunState.COMPLETED ? s : null;
            });
            assertTrue(completedSnap != null, "Workflow did not reach COMPLETED state");
            assertTrue("APPROVED_OK".equals(completedSnap.typedState().get("approved_payload")),
                    "Interrupt resume payload missing in final state: " + completedSnap.typedState());
            long finalScore = ((Number) completedSnap.typedState().getOrDefault("score", 0L)).longValue();
            assertTrue(finalScore == 60L, "Expected reduced parallel score=60 (10+20+30), got " + finalScore);

            // 2) Time-travel forkFromSuperstep from pausedSuperstep with state override_bonus=100
            pauseGateActive.set(false);
            String forkedRunId = platform.workflows().forkFromSuperstep(
                    runId, pausedSuperstep, Map.of("override_bonus", 100L));
            WorkflowStateSnapshot forkedSuspended = awaitCondition(10_000L, () -> {
                WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(forkedRunId);
                return s != null && s.state() == WorkflowRunState.SUSPENDED_FOR_INPUT ? s : null;
            });
            assertTrue(forkedSuspended != null && forkedSuspended.pendingInterrupt() != null,
                    "Time-travel forked workflow did not reach SUSPENDED_FOR_INPUT");
            platform.workflows().resumeGraph(
                    forkedRunId,
                    new WorkflowCommand.Resume(forkedSuspended.pendingInterrupt().interruptId(), "FORK_APPROVED"));
            WorkflowStateSnapshot forkedDone = awaitCondition(10_000L, () -> {
                WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(forkedRunId);
                return s != null && s.state() == WorkflowRunState.COMPLETED ? s : null;
            });
            assertTrue(forkedDone != null, "Forked workflow did not reach COMPLETED");
            long forkedScore = ((Number) forkedDone.typedState().getOrDefault("score", 0L)).longValue();
            assertTrue(forkedScore == 160L,
                    "Time-travel fork state override not applied; expected score=160, got " + forkedScore);
        } finally {
            branchARelease.countDown();
        }

        // 3) Failing DAG with Saga Compensation -> verify reverse-order rollback executes cleanly
        List<String> compensationOrder = new CopyOnWriteArrayList<>();
        WorkflowDefinition sagaGraph = WorkflowDefinition.builder(sagaGraphId)
                .enableSagaRollback(true)
                .addNode(
                        "reserve_inventory",
                        ctx -> WorkflowNode.StatePatch.of("inventory_token", "inv-99"),
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> compensationOrder.add("undo_inventory:" + patch.get("inventory_token")))
                .addNode(
                        "charge_wallet",
                        ctx -> WorkflowNode.StatePatch.of("charge_id", "chg-77"),
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> compensationOrder.add("undo_wallet:" + patch.get("charge_id")))
                .addNode(
                        "confirm_shipment",
                        ctx -> {
                            throw new IllegalArgumentException("Simulated non-retryable downstream failure");
                        },
                        NodeRetryPolicy.NO_RETRY)
                .addEdge("reserve_inventory", "charge_wallet")
                .addEdge("charge_wallet", "confirm_shipment")
                .addEdge("confirm_shipment", WorkflowDefinition.END)
                .setEntry("reserve_inventory")
                .build();

        platform.workflows().registerGraph(sagaGraph);
        String sagaRunId = platform.workflows().startGraph(sagaGraphId, Map.of());
        WorkflowStateSnapshot sagaFinal = awaitCondition(10_000L, () -> {
            WorkflowStateSnapshot s = platform.workflows().getGraphSnapshot(sagaRunId);
            return s != null && s.state().isTerminal() ? s : null;
        });
        assertTrue(sagaFinal != null, "Saga workflow did not reach terminal state");
        assertTrue(sagaFinal.state() == WorkflowRunState.COMPENSATED
                        || sagaFinal.state() == WorkflowRunState.FAILED,
                "Expected COMPENSATED/FAILED for Saga rollback, got " + sagaFinal.state());
        assertTrue(compensationOrder.equals(List.of("undo_wallet:chg-77", "undo_inventory:inv-99")),
                "Saga reverse compensation order mismatch: " + compensationOrder);
    }

    // =========================================================================
    // Engine 9 — Model Gateway & :lib_ai (LIVE vs REALTIME isolation, Endpoints, Capabilities Matrix)
    // =========================================================================

    private void verifyEngine9ModelGateway() {
        DemoConfigStore.Config cfg = configStore.load();

        // 1) Strict LIVE vs REALTIME model category isolation
        assertTrue(YoModelInference.categoryOf(cfg.openaiLiveModel()) == YoModelCategory.LIVE,
                "openaiLiveModel must be YoModelCategory.LIVE");
        assertTrue(YoModelInference.categoryOf(cfg.openaiRealtimeModel()) == YoModelCategory.REALTIME,
                "openaiRealtimeModel must be YoModelCategory.REALTIME");
        assertTrue(YoModelInference.categoryOf(cfg.qwenRealtimeModel()) == YoModelCategory.REALTIME,
                "qwenRealtimeModel must be YoModelCategory.REALTIME");

        List<YoModelInfo> catalogSample = List.of(
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiRealtimeModel())).build(),
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiLiveModel())).build(),
                YoModelInfo.builder(YoModelInference.infer(cfg.openaiChatModel())).build());
        assertTrue(YoChatGptRealtime.offeredRealtime(catalogSample).size() == 1,
                "offeredRealtime must strictly exclude LIVE and CHAT models");
        assertTrue(YoChatGptRealtime.offeredLive(catalogSample).size() == 1,
                "offeredLive must strictly include LIVE models only");
        assertTrue(YoModelRequirement.live().fit(YoModelInference.infer(cfg.openaiLiveModel())).accepted(),
                "YoModelRequirement.live() must accept gpt-live");
        assertTrue(!YoModelRequirement.realtime().fit(YoModelInference.infer(cfg.openaiLiveModel())).accepted(),
                "YoModelRequirement.realtime() must reject gpt-live");

        // 2) YoServiceEndpoints routing for OpenAI Live / OpenAI Realtime / Qwen Omni / Gemini Live
        String openaiLiveEp = YoServiceEndpoints.endpoint(
                cfg.openaiBaseUrl(), YoServiceKind.LIVE_SESSIONS, cfg.openaiLiveModel());
        String openaiRtEp = YoServiceEndpoints.endpoint(
                cfg.openaiBaseUrl(), YoServiceKind.REALTIME, cfg.openaiRealtimeModel());
        String qwenRtEp = YoServiceEndpoints.endpoint(
                cfg.qwenRealtimeBaseUrl(), YoServiceKind.REALTIME, cfg.qwenRealtimeModel());
        String geminiLiveEp = YoServiceEndpoints.endpoint(
                "https://generativelanguage.googleapis.com", YoServiceKind.REALTIME, "gemini-2.5-flash-native-audio-preview");

        assertTrue(openaiLiveEp.startsWith("wss://") && openaiLiveEp.contains("/live/sessions"),
                "Unexpected OpenAI Live endpoint: " + openaiLiveEp);
        assertTrue(openaiRtEp.startsWith("wss://") && openaiRtEp.contains("/v1/realtime"),
                "Unexpected OpenAI Realtime endpoint: " + openaiRtEp);
        assertTrue(qwenRtEp.startsWith("wss://") && qwenRtEp.contains("/api-ws/v1/realtime"),
                "Unexpected Qwen Omni endpoint: " + qwenRtEp);
        assertTrue(geminiLiveEp.startsWith("wss://") && geminiLiveEp.contains("BidiGenerateContent"),
                "Unexpected Gemini Live endpoint: " + geminiLiveEp);

        // 3) YoRealtimeCapabilities matrix
        YoRealtimeCapabilities liveCaps = YoRealtimeCapabilities.resolve(cfg.openaiBaseUrl(), cfg.openaiLiveModel());
        YoRealtimeCapabilities rtCaps = YoRealtimeCapabilities.resolve(cfg.openaiBaseUrl(), cfg.openaiRealtimeModel());
        YoRealtimeCapabilities qwenCaps = YoRealtimeCapabilities.resolve(cfg.qwenRealtimeBaseUrl(), cfg.qwenRealtimeModel());
        YoRealtimeCapabilities geminiCaps = YoRealtimeCapabilities.resolve(
                "https://generativelanguage.googleapis.com", "gemini-2.5-flash-native-audio-preview");

        assertTrue(liveCaps.dialect() == YoRealtimeDialect.OPENAI_LIVE
                        && liveCaps.sessionKind() == YoRealtimeSessionKind.FULL_DUPLEX_LIVE
                        && liveCaps.nativeFullDuplex()
                        && liveCaps.delegationSupported()
                        && !liveCaps.toolCalling()
                        && !liveCaps.visionInput(),
                "OpenAI Live capability matrix mismatch: " + liveCaps);
        assertTrue(rtCaps.dialect() == YoRealtimeDialect.OPENAI_GA
                        && rtCaps.sessionKind() == YoRealtimeSessionKind.TURN_BASED_REALTIME
                        && rtCaps.toolCalling()
                        && rtCaps.visionInput(),
                "OpenAI Realtime capability matrix mismatch: " + rtCaps);
        assertTrue(qwenCaps.dialect() == YoRealtimeDialect.QWEN
                        && qwenCaps.visionInput()
                        && qwenCaps.maxImagePayloadBytes() == YoRealtimeCapabilities.QWEN_MAX_IMAGE_BYTES,
                "Qwen Omni capability matrix mismatch: " + qwenCaps);
        assertTrue(geminiCaps.dialect() == YoRealtimeDialect.GEMINI_LIVE
                        && geminiCaps.visionInput()
                        && geminiCaps.toolCalling(),
                "Gemini Live capability matrix mismatch: " + geminiCaps);

        // 4) Live wire config & vision payload budget sanity
        YoRealtimeConfig liveWireCfg = YoRealtimeConfig.builder()
                .baseUrl(cfg.openaiBaseUrl())
                .apiKey("sk-demo-offline")
                .model(cfg.openaiLiveModel())
                .instructions("Offline wire test")
                .liveOptions(YoLiveSessionOptions.clientDelegation())
                .applyDialectDefaults()
                .build();
        assertTrue(liveWireCfg.dialect() == YoRealtimeDialect.OPENAI_LIVE,
                "Expected OPENAI_LIVE dialect");
        YoRealtimeInput.AppendCommentary commentInput =
                new YoRealtimeInput.AppendCommentary("Test commentary", "del_demo");
        assertTrue("del_demo".equals(commentInput.delegationId()), "Expected delegationId");

        byte[] jpeg = DemoAudioPipeline.DemoVisionInput.renderTestCardJpeg("ENGINE_9_CHECK", 1);
        assertTrue(jpeg.length > 1000 && jpeg.length <= YoRealtimeCapabilities.QWEN_MAX_IMAGE_BYTES,
                "Synthetic JPEG exceeds Qwen 180KB payload budget: " + jpeg.length);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }

    @FunctionalInterface
    private interface ToolBody {
        void execute(
                @NonNull ToolInvocationContext ctx,
                @NonNull String argsJson,
                @NonNull Consumer<ToolOutcome> cb);
    }

    @NonNull
    private static ToolExecutor createSimpleTool(
            @NonNull String name,
            @NonNull ToolRiskTier tier,
            @NonNull ToolBody body) {
        ToolSpec spec = new ToolSpec(
                name,
                "Demo E2E verification tool " + name,
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                tier,
                10_000L,
                Set.of());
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
                body.execute(context, argumentsJson, callback);
            }
        };
    }

    private boolean hasAvailableSkill(@NonNull String skillName) {
        for (SkillManifest manifest : platform.skills().listAvailable()) {
            if (skillName.equals(manifest.name())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasInspectionWithState(
            @NonNull String skillName,
            @NonNull SkillLifecycleState expectedState) {
        for (SkillInspectionRecord record : platform.skills().listAllInspections()) {
            if (skillName.equals(record.skillName()) && record.state() == expectedState) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsFactText(@NonNull List<MemoryHit> hits, @NonNull String needle) {
        for (MemoryHit hit : hits) {
            if (hit.fact().content().contains(needle)
                    || (hit.fact().objectValue() != null && hit.fact().objectValue().contains(needle))) {
                return true;
            }
        }
        return false;
    }

    private static int countCompletedAssistant(@NonNull AgentSessionSnapshot snap) {
        int count = 0;
        for (AgentMessage msg : snap.messages()) {
            if (msg.role() == AgentMessage.Role.ASSISTANT && msg.status() == AgentMessage.Status.COMPLETE) {
                count++;
            }
        }
        return count;
    }

    @Nullable
    private static AgentSessionSummary findSessionSummary(
            @NonNull AgentRuntimeSnapshot snapshot,
            @NonNull String sessionId) {
        for (AgentSessionSummary summary : snapshot.sessionHistory()) {
            if (sessionId.equals(summary.sessionId())) {
                return summary;
            }
        }
        return null;
    }

    @NonNull
    private static String resolveWireToolName(@NonNull String requestBodyJson, @NonNull String bareToolName) {
        try {
            JSONObject root = new JSONObject(requestBodyJson);
            JSONArray tools = root.optJSONArray("tools");
            if (tools != null) {
                String suffix = "__" + bareToolName;
                for (int i = 0; i < tools.length(); i++) {
                    JSONObject item = tools.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    JSONObject fn = item.optJSONObject("function");
                    String name = fn != null ? fn.optString("name", "") : item.optString("name", "");
                    if (bareToolName.equals(name) || name.endsWith(suffix)) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return bareToolName;
    }

    private static boolean matchesToolName(@Nullable String actual, @NonNull String bareToolName) {
        return actual != null && (bareToolName.equals(actual) || actual.endsWith("__" + bareToolName));
    }

    @NonNull
    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    @Nullable
    private static <T> T awaitCondition(long timeoutMs, @NonNull Supplier<T> supplier) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            T val = supplier.get();
            if (val != null) {
                return val;
            }
            sleepMs(80L);
        }
        return supplier.get();
    }

    private static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void assertTrue(boolean condition, @NonNull String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
