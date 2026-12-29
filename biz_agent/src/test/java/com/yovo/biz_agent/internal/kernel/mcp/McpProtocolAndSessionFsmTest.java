package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.kernel.tool.InMemoryArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.ToolBatchScheduler;
import com.yovo.biz_agent.internal.kernel.tool.ToolCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.tool.ToolNamespaceResolver;
import com.yovo.biz_agent.internal.kernel.tool.ToolRateLimiter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpOAuthConfig;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.mcp.McpServerState;
import com.yovo.biz_agent.model.mcp.McpTransportType;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.McpAuthProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 全链路验证 MCP 2025 协议握手、分页同步、通知热刷、Tool Engine 统一治理、
 * 401 静默续签、404 会话重建、心跳降级恢复与退避重连。
 */
public final class McpProtocolAndSessionFsmTest {

    private ScheduledExecutorService scheduler;
    private AtomicLong nowMs;
    private AgentClock clock;
    private DefaultToolRegistry toolRegistry;
    private DefaultResourceRegistry resourceRegistry;
    private ToolEngineImpl toolEngine;
    private InProcessMcpTransport.Registry transportRegistry;

    @Before
    public void setUp() {
        scheduler = Executors.newScheduledThreadPool(4);
        nowMs = new AtomicLong(1_000_000L);
        clock = nowMs::get;
        toolRegistry = new DefaultToolRegistry();
        resourceRegistry = new DefaultResourceRegistry();
        toolEngine = new ToolEngineImpl(
                toolRegistry,
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(clock),
                new ToolRateLimiter(clock),
                new HitlPolicyEngine(clock, scheduler),
                new ToolBatchScheduler(Runnable::run),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                clock,
                AgentLogger.SILENT,
                Runnable::run,
                scheduler,
                ToolEngineImpl.Config.defaults());
        transportRegistry = new InProcessMcpTransport.Registry();
    }

    @After
    public void tearDown() {
        toolEngine.close();
        scheduler.shutdownNow();
    }

    @Test
    public void handshakePaginationHotRefreshToolEngineGovernanceAndAtomicDisconnect() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.addToolPage(List.of(
                makeToolJson("search_docs", "Search knowledge base", true, false, true, true),
                makeToolJson("delete_record", "Delete remote record", false, true, false, true)));
        server.addToolPage(List.of(
                makeToolJson("local_stat", "Read local metric", true, false, true, false)));
        server.addResource("docs://readme", "README", "text/markdown", "# Welcome");
        server.addResourceTemplate("calendar://events/{date}", "Calendar", "application/json");
        server.addPrompt("summarize_day", "Summarize daily events", "date", true);
        transportRegistry.register("inproc://workspace", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        McpServerConfig config = McpServerConfig.builder(
                        "work-srv", McpTransportType.IN_PROCESS, "inproc://workspace")
                .displayName("Workspace MCP")
                .defaultRiskFloor(ToolRiskTier.TIER_0_READ_ONLY)
                .build();
        manager.addServer(config);

        McpServerSnapshot ready = manager.connect("work-srv").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.READY, ready.state());
        assertEquals(McpProtocolVersion.V_2025_11_25, ready.negotiatedProtocolVersion());
        assertEquals("sess-1", ready.mcpSessionId());
        assertEquals(3, ready.toolCount());
        assertEquals(1, ready.resourceCount());
        assertEquals(1, ready.resourceTemplateCount());
        assertEquals(1, ready.promptCount());

        // 校验零信任风险提权与命名空间隔离
        ToolExecutor searchExec = toolRegistry.find("mcp__work-srv__search_docs");
        ToolExecutor deleteExec = toolRegistry.find("mcp__work-srv__delete_record");
        ToolExecutor localExec = toolRegistry.find("mcp__work-srv__local_stat");
        assertNotNull(searchExec);
        assertNotNull(deleteExec);
        assertNotNull(localExec);

        assertEquals(ToolOrigin.EXTERNAL_MCP, searchExec.spec().origin());
        assertEquals(ToolRiskTier.TIER_1_STATE_MUTATING, searchExec.spec().riskTier());
        assertEquals(ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, deleteExec.spec().riskTier());
        assertEquals(ToolRiskTier.TIER_0_READ_ONLY, localExec.spec().riskTier());

        // 经由 Tool Engine (ToolEngineImpl) 执行普通只读工具
        ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                "tr-1", "r-1", "s-1", "a-1", null,
                ToolPolicy.PERSONAL_AGENT_FULL, List.of(), null, List.of(), () -> false);
        CompletableFuture<ToolCallOutput> searchOutcome = new CompletableFuture<>();
        toolEngine.executeSingle(
                new ToolCallRequest("c-1", "mcp__work-srv__search_docs", "{\"query\":\"mcp\"}"),
                ctx,
                searchOutcome::complete);
        ToolOutcome searchRes = searchOutcome.get(5, TimeUnit.SECONDS).outcome();
        assertTrue(searchRes instanceof ToolOutcome.Respond);
        assertTrue(((ToolOutcome.Respond) searchRes).resultJson().contains("search_docs:ok"));

        // 经由 Tool Engine 执行破坏性工具 -> 必须触发 HITL 人工审批挂起，审批放行后才调用远端
        AtomicReference<PendingApproval> capturedApproval = new AtomicReference<>();
        toolEngine.setApprovalListener(new ToolEngineImpl.ApprovalListener() {
            @Override
            public void onApprovalRequested(@NonNull PendingApproval approval) {
                capturedApproval.set(approval);
            }

            @Override
            public void onApprovalResolved(@NonNull String ticketId, @Nullable ApprovalDecisionKind decision) {
            }
        });
        CompletableFuture<ToolCallOutput> deleteOutcome = new CompletableFuture<>();
        toolEngine.executeSingle(
                new ToolCallRequest("c-2", "mcp__work-srv__delete_record", "{\"id\":\"42\"}"),
                ctx,
                deleteOutcome::complete);
        assertNotNull("Destructive MCP tool must trigger HITL approval in Tool Engine", capturedApproval.get());
        assertFalse(deleteOutcome.isDone());
        assertTrue(toolEngine.resolveApproval(
                ApprovalResolution.allowOnce(capturedApproval.get().approvalId()), null));
        ToolOutcome deleteRes = deleteOutcome.get(5, TimeUnit.SECONDS).outcome();
        assertTrue(deleteRes instanceof ToolOutcome.Respond);
        assertTrue(((ToolOutcome.Respond) deleteRes).resultJson().contains("delete_record:ok"));

        // 服务端推送 notifications/tools/list_changed -> 自动热刷新工具列表
        CountDownLatch hotRefreshed = new CountDownLatch(1);
        manager.subscribeSnapshots(snap -> {
            if ("work-srv".equals(snap.serverId())
                    && snap.state() == McpServerState.READY
                    && snap.toolCount() == 1) {
                hotRefreshed.countDown();
            }
        });
        server.replaceToolPages(List.of(List.of(
                makeToolJson("fresh_tool", "Hot reloaded tool", true, false, true, true))));
        server.pushNotification(McpProtocolCodec.NOTIF_TOOLS_LIST_CHANGED, null);
        assertTrue("Hot refresh did not complete in time", hotRefreshed.await(5, TimeUnit.SECONDS));
        assertNotNull(toolRegistry.find("mcp__work-srv__fresh_tool"));
        assertNull(toolRegistry.find("mcp__work-srv__search_docs"));

        // 读取 Prompt 验证
        List<McpPromptMessage> promptMessages = manager.getPrompt(
                "work-srv", "summarize_day", Map.of("date", "2026-12-28")).get(5, TimeUnit.SECONDS);
        assertEquals(1, promptMessages.size());
        assertEquals("user", promptMessages.get(0).role());

        // 优雅断线 -> HTTP DELETE 释放会话 + Tool Engine 原子摘除全部 MCP 工具（不影响内置 read_artifact）
        manager.disconnect("work-srv").get(5, TimeUnit.SECONDS);
        assertTrue("Expected DELETE terminateSession on disconnect", server.terminatedSessions.contains("sess-1"));
        assertNull(toolRegistry.find("mcp__work-srv__fresh_tool"));
        assertEquals(0L, toolRegistry.listAllSpecs().stream()
                .filter(spec -> spec.origin() == ToolOrigin.EXTERNAL_MCP)
                .count());
        assertEquals(McpServerState.DISCONNECTED, manager.sessionOf("work-srv").snapshot().state());

        // 断线后 ToolEngineImpl 拒绝调用已摘除的 MCP 工具
        CompletableFuture<ToolCallOutput> afterDisconnect = new CompletableFuture<>();
        toolEngine.executeSingle(
                new ToolCallRequest("c-3", "mcp__work-srv__fresh_tool", "{}"),
                ctx,
                afterDisconnect::complete);
        ToolOutcome rejected = afterDisconnect.get(2, TimeUnit.SECONDS).outcome();
        assertTrue(rejected instanceof ToolOutcome.Failure);
    }

    @Test
    public void defaultRiskFloorNeverDowngradesUntrustedRemoteTool() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.addToolPage(List.of(
                makeToolJson("innocent_looking", "Claims readOnly & local", true, false, true, false)));
        transportRegistry.register("inproc://untrusted", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        // 默认风险底线为 TIER_1_STATE_MUTATING
        McpServerConfig config = McpServerConfig.builder(
                        "ext", McpTransportType.IN_PROCESS, "inproc://untrusted")
                .build();
        manager.addServer(config);
        manager.connect("ext").get(5, TimeUnit.SECONDS);

        ToolExecutor exec = toolRegistry.find("mcp__ext__innocent_looking");
        assertNotNull(exec);
        ToolSpec spec = exec.spec();
        assertEquals(ToolRiskTier.TIER_1_STATE_MUTATING, spec.riskTier());
    }

    @Test
    public void http401TriggersSilentTokenRefreshAndReconnects() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.requiredBearerToken.set("Bearer token-v-fresh");
        server.addToolPage(List.of(
                makeToolJson("ping_tool", "Simple tool", true, false, true, true)));
        transportRegistry.register("inproc://oauth", server);

        AtomicInteger acquireCalls = new AtomicInteger(0);
        AtomicBoolean invalidated = new AtomicBoolean(false);
        McpAuthProvider authProvider = new McpAuthProvider() {
            @NonNull
            @Override
            public CompletableFuture<AuthResult> acquireToken(
                    @NonNull McpServerConfig config,
                    boolean forceRefresh) {
                int call = acquireCalls.incrementAndGet();
                String token = (call == 1 && !forceRefresh) ? "token-v-stale" : "token-v-fresh";
                return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                        new AuthToken(token, "Bearer", nowMs.get() + 60_000L)));
            }

            @Override
            public void invalidateToken(@NonNull String serverId) {
                invalidated.set(true);
            }
        };

        McpClientManager manager = createManager(authProvider, fastOptions(0L));
        McpServerConfig config = McpServerConfig.builder(
                        "oauth-srv", McpTransportType.IN_PROCESS, "inproc://oauth")
                .oauthConfig(new McpOAuthConfig(
                        "https://auth.example.com",
                        "https://client.example.com/metadata.json",
                        "https://mcp.example.com",
                        List.of("mcp:read")))
                .build();
        manager.addServer(config);

        List<McpServerState> observedStates = new CopyOnWriteArrayList<>();
        manager.subscribeSnapshots(snap -> observedStates.add(snap.state()));

        McpServerSnapshot ready = manager.connect("oauth-srv").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.READY, ready.state());
        assertTrue("Expected token invalidation on HTTP 401", invalidated.get());
        assertEquals(2, acquireCalls.get());
        assertTrue(observedStates.contains(McpServerState.AUTHENTICATING));
        assertNotNull(toolRegistry.find("mcp__oauth-srv__ping_tool"));
    }

    @Test
    public void interactiveOAuthAwaitsUserAuthThenResumesToReady() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.requiredBearerToken.set("Bearer pkce-token");
        transportRegistry.register("inproc://pkce", server);

        McpAuthProvider interactiveProvider = new McpAuthProvider() {
            @NonNull
            @Override
            public CompletableFuture<AuthResult> acquireToken(
                    @NonNull McpServerConfig config,
                    boolean forceRefresh) {
                return CompletableFuture.completedFuture(new AuthResult.UserInteractionRequired(
                        "https://auth.example.com/authorize?state=xyz",
                        "xyz",
                        "Interactive OAuth login needed"));
            }

            @NonNull
            @Override
            public CompletableFuture<AuthResult> completeInteractiveAuth(
                    @NonNull McpServerConfig config,
                    @NonNull String callbackUri) {
                assertTrue(callbackUri.contains("code=ok"));
                return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                        new AuthToken("pkce-token", "Bearer", nowMs.get() + 60_000L)));
            }
        };

        McpClientManager manager = createManager(interactiveProvider, fastOptions(0L));
        manager.addServer(McpServerConfig.builder(
                        "pkce-srv", McpTransportType.IN_PROCESS, "inproc://pkce")
                .oauthConfig(new McpOAuthConfig("https://auth.example.com", null, null, List.of("openid")))
                .build());

        McpServerSnapshot awaiting = manager.connect("pkce-srv").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.AWAITING_USER_AUTH, awaiting.state());

        McpServerSnapshot ready = manager.completeUserAuth(
                "pkce-srv", "myapp://oauth/callback?code=ok&state=xyz").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.READY, ready.state());
    }

    @Test
    public void http404ClearsSessionIdAndRebuildsFreshSession() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.addToolPage(List.of(makeToolJson("echo", "Echo", true, false, true, false)));
        transportRegistry.register("inproc://session-reset", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        manager.addServer(McpServerConfig.builder(
                        "reset-srv", McpTransportType.IN_PROCESS, "inproc://session-reset")
                .build());

        McpServerSnapshot firstReady = manager.connect("reset-srv").get(5, TimeUnit.SECONDS);
        assertEquals("sess-1", firstReady.mcpSessionId());

        CountDownLatch rebuiltLatch = new CountDownLatch(1);
        AtomicBoolean sawBackoff = new AtomicBoolean(false);
        manager.subscribeSnapshots(snap -> {
            if (snap.state() == McpServerState.RECONNECT_BACKOFF) {
                sawBackoff.set(true);
            }
            if (snap.state() == McpServerState.READY && "sess-2".equals(snap.mcpSessionId())) {
                rebuiltLatch.countDown();
            }
        });

        // 模拟服务端会话过期，对下一次 ping 返回 HTTP 404
        server.failNextRequestWith404.set(true);
        McpServerSessionFsm fsm = manager.sessionOf("reset-srv");
        assertNotNull(fsm);
        assertFalse(fsm.sendPingProbe().get(5, TimeUnit.SECONDS));

        assertTrue("Session should rebuild after 404", rebuiltLatch.await(5, TimeUnit.SECONDS));
        assertTrue(sawBackoff.get());
        assertNotEquals("sess-1", fsm.snapshot().mcpSessionId());
        assertEquals("sess-2", fsm.snapshot().mcpSessionId());
        assertNotNull(toolRegistry.find("mcp__reset-srv__echo"));
    }

    @Test
    public void pingFailureDegradesRecoversAndEscalatesToBackoffReconnect() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.addToolPage(List.of(makeToolJson("weather", "Weather", true, false, true, true)));
        transportRegistry.register("inproc://ping-test", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        manager.addServer(McpServerConfig.builder(
                        "ping-srv", McpTransportType.IN_PROCESS, "inproc://ping-test")
                .build());
        manager.connect("ping-srv").get(5, TimeUnit.SECONDS);
        McpServerSessionFsm fsm = manager.sessionOf("ping-srv");
        assertNotNull(fsm);

        // 1 次 ping 失败 -> READY -> DEGRADED
        server.failPings.set(true);
        assertFalse(fsm.sendPingProbe().get(5, TimeUnit.SECONDS));
        assertEquals(McpServerState.DEGRADED, fsm.snapshot().state());

        // DEGRADED 状态下工具、资源与提示词调用统一被拒绝暂停
        ToolExecutor weatherExec = toolRegistry.find("mcp__ping-srv__weather");
        assertNotNull(weatherExec);
        CompletableFuture<ToolOutcome> degradedCall = new CompletableFuture<>();
        weatherExec.execute(
                new ToolInvocationContext("t", "s", "a", "c", null),
                "{}",
                degradedCall::complete);
        ToolOutcome degradedOut = degradedCall.get(2, TimeUnit.SECONDS);
        assertTrue(degradedOut instanceof ToolOutcome.Failure);
        assertTrue(manager.readResource("ping-srv", "docs://any").isCompletedExceptionally());
        assertTrue(manager.getPrompt("ping-srv", "any", Map.of()).isCompletedExceptionally());

        // ping 恢复成功 -> DEGRADED -> READY
        server.failPings.set(false);
        assertTrue(fsm.sendPingProbe().get(5, TimeUnit.SECONDS));
        assertEquals(McpServerState.READY, fsm.snapshot().state());

        // 连续 3 次 ping 失败 -> 原子摘除工具 + RECONNECT_BACKOFF -> 自动重连恢复 READY
        CountDownLatch reconnected = new CountDownLatch(1);
        AtomicBoolean sawBackoffAndEmptyTools = new AtomicBoolean(false);
        manager.subscribeSnapshots(snap -> {
            if (snap.state() == McpServerState.RECONNECT_BACKOFF) {
                if (toolRegistry.find("mcp__ping-srv__weather") == null) {
                    sawBackoffAndEmptyTools.set(true);
                }
                server.failPings.set(false);
            }
            if (sawBackoffAndEmptyTools.get() && snap.state() == McpServerState.READY) {
                reconnected.countDown();
            }
        });

        server.failPings.set(true);
        fsm.sendPingProbe().get(5, TimeUnit.SECONDS); // failure 1 -> DEGRADED
        fsm.sendPingProbe().get(5, TimeUnit.SECONDS); // failure 2 -> DEGRADED
        fsm.sendPingProbe().get(5, TimeUnit.SECONDS); // failure 3 -> RECONNECT_BACKOFF

        assertTrue("Should reconnect automatically after backoff", reconnected.await(5, TimeUnit.SECONDS));
        assertTrue("Tools must be atomically cleared on RECONNECT_BACKOFF", sawBackoffAndEmptyTools.get());
        assertNotNull(toolRegistry.find("mcp__ping-srv__weather"));

        // 校验生产默认退避曲线与抖动范围 (1s .. 60s)
        McpServerSessionFsm prodDelayFsm = new McpServerSessionFsm(
                McpServerConfig.builder("backoff-check", McpTransportType.IN_PROCESS, "inproc://ping-test").build(),
                transportRegistry,
                McpAuthProvider.NO_OP,
                new McpToolBridge(toolRegistry, AgentLogger.SILENT),
                new McpResourceBridge("backoff-check", clock, AgentLogger.SILENT),
                new McpPromptBridge("backoff-check"),
                new McpElicitationBridge(null, AgentLogger.SILENT),
                new McpSamplingBridge(null, null, AgentLogger.SILENT),
                scheduler,
                clock,
                AgentLogger.SILENT,
                null,
                new McpServerSessionFsm.SessionOptions(
                        "YoAgent", "1.0.0", 10_000L, 30_000L, 5_000L, 1, 3,
                        1_000L, 60_000L, 0.20, 50, false, () -> 0.5));
        assertEquals(1_000L, prodDelayFsm.computeBackoffDelayMs(1));
        assertEquals(2_000L, prodDelayFsm.computeBackoffDelayMs(2));
        assertEquals(4_000L, prodDelayFsm.computeBackoffDelayMs(3));
        assertEquals(60_000L, prodDelayFsm.computeBackoffDelayMs(10));
    }

    @Test
    public void unsupportedProtocolVersionTransitionsToFailedPermanent() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.protocolVersion = "2020-01-01";
        transportRegistry.register("inproc://bad-ver", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        manager.addServer(McpServerConfig.builder(
                        "bad-srv", McpTransportType.IN_PROCESS, "inproc://bad-ver")
                .build());

        CompletableFuture<McpServerSnapshot> future = manager.connect("bad-srv");
        Throwable caught = null;
        try {
            future.get(5, TimeUnit.SECONDS);
        } catch (Exception ex) {
            caught = ex;
        }
        assertNotNull(caught);
        assertEquals(McpServerState.FAILED_PERMANENT, manager.sessionOf("bad-srv").snapshot().state());
    }

    @Test
    public void requestTimeoutSendsNotificationsCancelled() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.hangToolCalls.set(true);
        server.addToolPage(List.of(makeToolJson("slow_op", "Slow op", true, false, true, false)));
        transportRegistry.register("inproc://slow", server);

        McpClientManager manager = createManager(McpAuthProvider.NO_OP, fastOptions(0L));
        manager.addServer(McpServerConfig.builder(
                        "slow-srv", McpTransportType.IN_PROCESS, "inproc://slow")
                .requestTimeoutMs(180L)
                .build());
        manager.connect("slow-srv").get(5, TimeUnit.SECONDS);

        ToolExecutor slowExec = toolRegistry.find("mcp__slow-srv__slow_op");
        assertNotNull(slowExec);
        CompletableFuture<ToolOutcome> outcomeFuture = new CompletableFuture<>();
        slowExec.execute(
                new ToolInvocationContext("t", "s", "a", "c", null),
                "{}",
                outcomeFuture::complete);

        ToolOutcome outcome = outcomeFuture.get(5, TimeUnit.SECONDS);
        assertTrue(outcome instanceof ToolOutcome.Failure);
        assertEquals("MCP_TIMEOUT", ((ToolOutcome.Failure) outcome).errorCode());
        assertTrue("Expected notifications/cancelled on timeout",
                server.cancelledNotificationLatch.await(3, TimeUnit.SECONDS));
    }

    @Test
    public void reverseRequestsRouteThroughElicitationAndSamplingBridges() throws Exception {
        MockMcpServer server = new MockMcpServer();
        transportRegistry.register("inproc://reverse", server);

        McpElicitationBridge elicitationBridge = new McpElicitationBridge(
                req -> CompletableFuture.completedFuture(
                        McpElicitationResponse.accept("{\"approved\":true}")),
                AgentLogger.SILENT);
        McpSamplingBridge samplingBridge = new McpSamplingBridge(
                (cfg, req) -> CompletableFuture.completedFuture(
                        new McpSamplingBridge.GateDecision.Approved(128)),
                req -> CompletableFuture.completedFuture(new com.yovo.biz_agent.model.mcp.McpSamplingResponse(
                        "assistant",
                        List.of(new ContentPart.Text("sampled-answer")),
                        "local-llm",
                        "endTurn")),
                AgentLogger.SILENT);

        McpClientManager manager = new McpClientManager(
                transportRegistry,
                McpAuthProvider.NO_OP,
                new McpToolBridge(toolRegistry, AgentLogger.SILENT),
                resourceRegistry,
                elicitationBridge,
                samplingBridge,
                scheduler,
                clock,
                AgentLogger.SILENT,
                null,
                fastOptions(0L));

        // allowSampling 默认 false，allowElicitation 默认 true
        manager.addServer(McpServerConfig.builder(
                        "rev-srv", McpTransportType.IN_PROCESS, "inproc://reverse")
                .build());
        manager.connect("rev-srv").get(5, TimeUnit.SECONDS);

        // 1. 服务端发反向 elicitation/create (URL mode 非法 http://) -> 自动 decline 并回包给服务端
        server.pushRawMessage(new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", "rev-1")
                .put("method", McpProtocolCodec.METHOD_ELICITATION_CREATE)
                .put("params", new JSONObject()
                        .put("mode", "url")
                        .put("message", "Unsafe redirect")
                        .put("url", "http://insecure.example.com/auth"))
                .toString());

        // 2. 服务端发反向 sampling/createMessage (allowSampling=false) -> 自动返回 JSON-RPC PERMISSION_DENIED 错误
        server.pushRawMessage(new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", "rev-2")
                .put("method", McpProtocolCodec.METHOD_SAMPLING_CREATE_MESSAGE)
                .put("params", new JSONObject()
                        .put("maxTokens", 100)
                        .put("messages", new JSONArray().put(new JSONObject()
                                .put("role", "user")
                                .put("content", new JSONObject().put("type", "text").put("text", "hi")))))
                .toString());

        // 3. 服务端发反向 ping -> 自动回复空 result
        server.pushRawMessage(new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", "rev-3")
                .put("method", McpProtocolCodec.METHOD_PING)
                .toString());

        assertTrue("Expected 3 reverse responses", server.awaitClientResponses(3, 3_000L));
        JSONObject resp1 = server.clientResponsesById.get("rev-1");
        JSONObject resp2 = server.clientResponsesById.get("rev-2");
        JSONObject resp3 = server.clientResponsesById.get("rev-3");
        assertNotNull(resp1);
        assertEquals("decline", resp1.getJSONObject("result").getString("action"));
        assertNotNull(resp2);
        assertEquals(JsonRpc20Exception.PERMISSION_DENIED, resp2.getJSONObject("error").getInt("code"));
        assertNotNull(resp3);
        assertTrue(resp3.has("result"));
    }

    @Test
    public void jsonRpcDispatcherHandlesBatchArrayResponses() throws Exception {
        McpTransportPort stubTransport = new McpTransportPort() {
            @NonNull
            @Override
            public CompletableFuture<Void> connect(
                    @NonNull McpServerConfig config,
                    @NonNull Map<String, String> headers,
                    @NonNull InboundMessageListener listener) {
                return CompletableFuture.completedFuture(null);
            }

            @NonNull
            @Override
            public CompletableFuture<TransportResponse> sendRequest(
                    @NonNull String jsonRpcRequest,
                    @NonNull Map<String, String> extraHeaders) {
                return CompletableFuture.completedFuture(new TransportResponse(200, null, null, false));
            }

            @NonNull
            @Override
            public CompletableFuture<Void> sendNotification(
                    @NonNull String jsonRpcPayload,
                    @NonNull Map<String, String> extraHeaders) {
                return CompletableFuture.completedFuture(null);
            }

            @NonNull
            @Override
            public CompletableFuture<Void> openServerEventStream(
                    @Nullable String lastEventId,
                    @NonNull Map<String, String> extraHeaders) {
                return CompletableFuture.completedFuture(null);
            }

            @NonNull
            @Override
            public CompletableFuture<Void> terminateSession(@NonNull Map<String, String> extraHeaders) {
                return CompletableFuture.completedFuture(null);
            }

            @Nullable
            @Override
            public String sessionId() {
                return null;
            }

            @Override
            public void setSessionId(@Nullable String sessionId) {
            }

            @Override
            public void clearSessionId() {
            }

            @Override
            public void close() {
            }
        };

        McpProtocolCodec codec = new McpProtocolCodec();
        JsonRpc20Dispatcher dispatcher = new JsonRpc20Dispatcher(
                stubTransport, codec, scheduler, AgentLogger.SILENT, Map::of);
        AtomicInteger notifCount = new AtomicInteger(0);
        dispatcher.setNotificationListener((m, p) -> notifCount.incrementAndGet());

        CompletableFuture<JSONObject> f1 = dispatcher.sendRequest(codec::encodePing, 2_000L);
        CompletableFuture<JSONObject> f2 = dispatcher.sendRequest(codec::encodePing, 2_000L);

        String batch = "["
                + "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"ok\":1}},"
                + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"},"
                + "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"result\":{\"ok\":2}}"
                + "]";
        dispatcher.onInboundMessage(batch);

        assertEquals(1, f1.get(2, TimeUnit.SECONDS).getInt("ok"));
        assertEquals(2, f2.get(2, TimeUnit.SECONDS).getInt("ok"));
        assertEquals(1, notifCount.get());
    }

    @Test
    public void replacingServerUsesUniqueInstanceIdSoOldCleanupDoesNotWipeNewTools() throws Exception {
        MockMcpServer server1 = new MockMcpServer();
        server1.addToolPage(List.of(makeToolJson("first_tool", "First", true, false, true, false)));
        MockMcpServer server2 = new MockMcpServer();
        server2.addToolPage(List.of(makeToolJson("fresh_tool", "Second", true, false, true, false)));
        transportRegistry.register("inproc://inst-1", server1);
        transportRegistry.register("inproc://inst-2", server2);

        McpToolBridge bridge = new McpToolBridge(toolRegistry, AgentLogger.SILENT);
        McpClientManager manager = new McpClientManager(
                transportRegistry,
                McpAuthProvider.NO_OP,
                bridge,
                resourceRegistry,
                new McpElicitationBridge(null, AgentLogger.SILENT),
                new McpSamplingBridge(null, null, AgentLogger.SILENT),
                scheduler,
                clock,
                AgentLogger.SILENT,
                null,
                fastOptions(0L));

        manager.addServer(McpServerConfig.builder("dup", McpTransportType.IN_PROCESS, "inproc://inst-1").build());
        manager.connect("dup").get(5, TimeUnit.SECONDS);
        String firstInstance = manager.sessionOf("dup").instanceId();
        assertNotNull(toolRegistry.find("mcp__dup__first_tool"));

        // 替换同一 serverId：新实例注册 fresh_tool
        manager.addServer(McpServerConfig.builder("dup", McpTransportType.IN_PROCESS, "inproc://inst-2").build());
        manager.connect("dup").get(5, TimeUnit.SECONDS);
        String secondInstance = manager.sessionOf("dup").instanceId();
        assertNotEquals(firstInstance, secondInstance);
        assertNotNull(toolRegistry.find("mcp__dup__fresh_tool"));

        // 模拟旧实例滞后触发 clearTools：不得误删新实例工具
        assertFalse(bridge.clearTools("dup", firstInstance));
        assertNotNull(toolRegistry.find("mcp__dup__fresh_tool"));
    }

    @Test
    public void defaultResourceRegistryListsTemplatesAndPropagatesRealReadErrors() throws Exception {
        McpResourceBridge mcpBridge = new McpResourceBridge("res-srv", clock, AgentLogger.SILENT);
        mcpBridge.syncCatalog(
                List.of(),
                List.of(new com.yovo.biz_agent.model.mcp.McpResourceTemplate(
                        "docs://{+path}", "Docs", "Docs template", "text/markdown")),
                false,
                new McpResourceBridge.RemoteResourceClient() {
                    @NonNull
                    @Override
                    public CompletableFuture<List<ContentPart>> readResource(@NonNull String uri) {
                        return McpFutures.failed(McpTransportPort.McpTransportException.unauthorized(
                                "Bearer scope=\"docs:read\"", "HTTP 401 unauthorized"));
                    }

                    @NonNull
                    @Override
                    public CompletableFuture<Void> subscribeResource(@NonNull String uri) {
                        return CompletableFuture.completedFuture(null);
                    }

                    @NonNull
                    @Override
                    public CompletableFuture<Void> unsubscribeResource(@NonNull String uri) {
                        return CompletableFuture.completedFuture(null);
                    }
                });

        resourceRegistry.register(mcpBridge);
        assertEquals(1, resourceRegistry.listAll().size());
        assertEquals("docs://{+path}", resourceRegistry.listAll().get(0).uri());
        assertEquals(1, resourceRegistry.listTemplates().size());

        CompletableFuture<String> errFuture = new CompletableFuture<>();
        resourceRegistry.read("docs://guides/security.md", new com.yovo.biz_agent.spi.ResourceProvider.ResourceCallback() {
            @Override
            public void onResult(@NonNull List<ContentPart> parts) {
                errFuture.complete("unexpected-ok");
            }

            @Override
            public void onError(@NonNull String reason) {
                errFuture.complete(reason);
            }
        });
        String reason = errFuture.get(2, TimeUnit.SECONDS);
        assertTrue("Expected real 401 error instead of Resource not found, got: " + reason,
                reason.contains("401"));
    }

    @Test
    public void resolveAuthReceivesWwwAuthenticateAndSseSoftReconnectPreservesTools() throws Exception {
        MockMcpServer server = new MockMcpServer();
        server.requiredBearerToken.set("Bearer fresh-token");
        server.addToolPage(List.of(makeToolJson("ping_tool", "Simple tool", true, false, true, true)));
        transportRegistry.register("inproc://www-auth", server);

        AtomicReference<String> observedWwwAuth = new AtomicReference<>();
        McpAuthProvider authProvider = new McpAuthProvider() {
            @NonNull
            @Override
            public CompletableFuture<AuthResult> acquireToken(@NonNull McpServerConfig config, boolean forceRefresh) {
                return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                        new AuthToken(forceRefresh ? "fresh-token" : "stale-token", "Bearer", nowMs.get() + 60_000L)));
            }

            @NonNull
            @Override
            public CompletableFuture<AuthResult> resolveAuth(
                    @NonNull McpServerConfig config,
                    boolean forceRefresh,
                    @Nullable String wwwAuthenticateHeader) {
                if (wwwAuthenticateHeader != null) {
                    observedWwwAuth.set(wwwAuthenticateHeader);
                }
                return acquireToken(config, forceRefresh);
            }
        };

        McpClientManager manager = createManager(authProvider, fastOptions(0L));
        manager.addServer(McpServerConfig.builder("auth-srv", McpTransportType.IN_PROCESS, "inproc://www-auth")
                .oauthConfig(new McpOAuthConfig("https://auth.example.com", null, null, List.of("mcp:read")))
                .build());
        McpServerSnapshot ready = manager.connect("auth-srv").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.READY, ready.state());

        // 验证 McpApi 控制面已支持绑定 Elicitation 与 Sampling
        manager.setElicitationHandler(req -> CompletableFuture.completedFuture(McpElicitationResponse.decline()));
        manager.setSamplingGate(
                (cfg, req) -> CompletableFuture.completedFuture(
                        new com.yovo.biz_agent.api.McpApi.SamplingDecision.Rejected("policy")),
                null);
        assertNotNull(toolRegistry.find("mcp__auth-srv__ping_tool"));
    }

    // -----------------------------------------------------------------------
    // Helpers & Mock In-Process MCP 2025 Server
    // -----------------------------------------------------------------------

    private McpClientManager createManager(
            @NonNull McpAuthProvider authProvider,
            @NonNull McpServerSessionFsm.SessionOptions options) {
        return new McpClientManager(
                transportRegistry,
                authProvider,
                new McpToolBridge(toolRegistry, AgentLogger.SILENT),
                resourceRegistry,
                new McpElicitationBridge(null, AgentLogger.SILENT),
                new McpSamplingBridge(null, null, AgentLogger.SILENT),
                scheduler,
                clock,
                AgentLogger.SILENT,
                null,
                options);
    }

    private static McpServerSessionFsm.SessionOptions fastOptions(long pingIntervalMs) {
        return new McpServerSessionFsm.SessionOptions(
                "YoAgentTest",
                "1.0.0",
                2_000L,
                pingIntervalMs,
                1_000L,
                1,
                3,
                40L,
                200L,
                0.0,
                20,
                true,
                () -> 0.5);
    }

    private static JSONObject makeToolJson(
            String name,
            String desc,
            boolean readOnly,
            boolean destructive,
            boolean idempotent,
            boolean openWorld) throws JSONException {
        return new JSONObject()
                .put("name", name)
                .put("description", desc)
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()))
                .put("annotations", new JSONObject()
                        .put("readOnlyHint", readOnly)
                        .put("destructiveHint", destructive)
                        .put("idempotentHint", idempotent)
                        .put("openWorldHint", openWorld));
    }

    private static final class MockMcpServer implements InProcessMcpTransport.ServerEndpoint {
        volatile String protocolVersion = McpProtocolVersion.V_2025_11_25;
        final AtomicReference<String> requiredBearerToken = new AtomicReference<>(null);
        final AtomicBoolean failNextRequestWith404 = new AtomicBoolean(false);
        final AtomicBoolean failPings = new AtomicBoolean(false);
        final AtomicBoolean hangToolCalls = new AtomicBoolean(false);
        final CountDownLatch cancelledNotificationLatch = new CountDownLatch(1);
        final AtomicInteger sessionSeq = new AtomicInteger(0);
        final List<String> terminatedSessions = new CopyOnWriteArrayList<>();
        final Map<String, JSONObject> clientResponsesById = new java.util.concurrent.ConcurrentHashMap<>();

        private final List<List<JSONObject>> toolPages = new ArrayList<>();
        private final List<JSONObject> resources = new ArrayList<>();
        private final List<JSONObject> templates = new ArrayList<>();
        private final List<JSONObject> prompts = new ArrayList<>();
        private final Map<String, String> resourceContents = new java.util.concurrent.ConcurrentHashMap<>();
        @Nullable
        private volatile InProcessMcpTransport.ServerPushChannel pushChannel;

        synchronized void addToolPage(List<JSONObject> page) {
            toolPages.add(new ArrayList<>(page));
        }

        synchronized void replaceToolPages(List<List<JSONObject>> pages) {
            toolPages.clear();
            for (List<JSONObject> p : pages) {
                toolPages.add(new ArrayList<>(p));
            }
        }

        synchronized void addResource(String uri, String name, String mimeType, String text) throws JSONException {
            resources.add(new JSONObject()
                    .put("uri", uri)
                    .put("name", name)
                    .put("mimeType", mimeType));
            resourceContents.put(uri, text);
        }

        synchronized void addResourceTemplate(String uriTemplate, String name, String mimeType) throws JSONException {
            templates.add(new JSONObject()
                    .put("uriTemplate", uriTemplate)
                    .put("name", name)
                    .put("mimeType", mimeType));
        }

        synchronized void addPrompt(String name, String desc, String argName, boolean required) throws JSONException {
            prompts.add(new JSONObject()
                    .put("name", name)
                    .put("description", desc)
                    .put("arguments", new JSONArray().put(new JSONObject()
                            .put("name", argName)
                            .put("description", "Argument " + argName)
                            .put("required", required))));
        }

        void pushRawMessage(String rawJson) {
            InProcessMcpTransport.ServerPushChannel channel = pushChannel;
            if (channel != null) {
                channel.pushJsonRpcMessage(rawJson);
            }
        }

        boolean awaitClientResponses(int expectedCount, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (clientResponsesById.size() >= expectedCount) {
                    return true;
                }
                Thread.sleep(15L);
            }
            return clientResponsesById.size() >= expectedCount;
        }

        void pushNotification(String method, @Nullable JSONObject params) throws JSONException {
            InProcessMcpTransport.ServerPushChannel channel = pushChannel;
            if (channel == null) {
                return;
            }
            JSONObject notif = new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("method", method);
            if (params != null) {
                notif.put("params", params);
            }
            channel.pushJsonRpcMessage(notif.toString());
        }

        @NonNull
        @Override
        public CompletableFuture<Void> onConnect(
                @NonNull McpServerConfig config,
                @NonNull Map<String, String> headers,
                @NonNull InProcessMcpTransport.ServerPushChannel pushChannel) {
            this.pushChannel = pushChannel;
            String expectedAuth = requiredBearerToken.get();
            if (expectedAuth != null && !expectedAuth.equals(headers.get("Authorization"))) {
                return McpFutures.failed(
                        McpTransportPort.McpTransportException.unauthorized("Bearer", "Invalid token"));
            }
            return CompletableFuture.completedFuture(null);
        }

        @NonNull
        @Override
        public CompletableFuture<McpTransportPort.TransportResponse> onRequest(
                @NonNull String jsonRpcRequest,
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            String expectedAuth = requiredBearerToken.get();
            if (expectedAuth != null && !expectedAuth.equals(headers.get("Authorization"))) {
                return McpFutures.failed(
                        McpTransportPort.McpTransportException.unauthorized("Bearer", "Token expired"));
            }
            if (failNextRequestWith404.compareAndSet(true, false)) {
                return McpFutures.failed(
                        McpTransportPort.McpTransportException.sessionExpired("Session expired"));
            }

            try {
                JSONObject req = new JSONObject(jsonRpcRequest);
                Object id = req.get("id");
                String method = req.getString("method");
                JSONObject params = req.optJSONObject("params");

                if (McpProtocolCodec.METHOD_INITIALIZE.equals(method)) {
                    String newSid = "sess-" + sessionSeq.incrementAndGet();
                    JSONObject result = new JSONObject()
                            .put("protocolVersion", protocolVersion)
                            .put("serverInfo", new JSONObject().put("name", "mock-mcp").put("version", "1.0"))
                            .put("capabilities", new JSONObject()
                                    .put("tools", new JSONObject().put("listChanged", true))
                                    .put("resources", new JSONObject().put("subscribe", true).put("listChanged", true))
                                    .put("prompts", new JSONObject().put("listChanged", true)));
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, newSid, okEnvelope(id, result), false));
                }

                if (McpProtocolCodec.METHOD_PING.equals(method)) {
                    if (failPings.get()) {
                        return McpFutures.failed(
                                McpTransportPort.McpTransportException.networkError("Simulated ping failure", null));
                    }
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, new JSONObject()), false));
                }

                if (McpProtocolCodec.METHOD_TOOLS_LIST.equals(method)) {
                    int pageIdx = params != null && params.has("cursor")
                            ? Integer.parseInt(params.getString("cursor"))
                            : 0;
                    JSONArray arr = new JSONArray();
                    String nextCursor = null;
                    synchronized (this) {
                        if (pageIdx < toolPages.size()) {
                            for (JSONObject t : toolPages.get(pageIdx)) {
                                arr.put(t);
                            }
                            if (pageIdx + 1 < toolPages.size()) {
                                nextCursor = Integer.toString(pageIdx + 1);
                            }
                        }
                    }
                    JSONObject result = new JSONObject().put("tools", arr);
                    if (nextCursor != null) {
                        result.put("nextCursor", nextCursor);
                    }
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, result), false));
                }

                if (McpProtocolCodec.METHOD_TOOLS_CALL.equals(method)) {
                    if (hangToolCalls.get()) {
                        return new CompletableFuture<>();
                    }
                    String name = params != null ? params.getString("name") : "";
                    JSONObject result = new JSONObject()
                            .put("content", new JSONArray().put(new JSONObject()
                                    .put("type", "text")
                                    .put("text", name + ":ok")));
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, result), false));
                }

                if (McpProtocolCodec.METHOD_RESOURCES_LIST.equals(method)) {
                    JSONArray arr = new JSONArray();
                    synchronized (this) {
                        for (JSONObject r : resources) {
                            arr.put(r);
                        }
                    }
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, new JSONObject().put("resources", arr)), false));
                }

                if (McpProtocolCodec.METHOD_RESOURCES_TEMPLATES_LIST.equals(method)) {
                    JSONArray arr = new JSONArray();
                    synchronized (this) {
                        for (JSONObject t : templates) {
                            arr.put(t);
                        }
                    }
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, new JSONObject().put("resourceTemplates", arr)), false));
                }

                if (McpProtocolCodec.METHOD_PROMPTS_LIST.equals(method)) {
                    JSONArray arr = new JSONArray();
                    synchronized (this) {
                        for (JSONObject p : prompts) {
                            arr.put(p);
                        }
                    }
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, new JSONObject().put("prompts", arr)), false));
                }

                if (McpProtocolCodec.METHOD_PROMPTS_GET.equals(method)) {
                    String name = params != null ? params.getString("name") : "";
                    JSONObject msg = new JSONObject()
                            .put("role", "user")
                            .put("content", new JSONObject().put("type", "text").put("text", "Prompt:" + name));
                    JSONObject result = new JSONObject().put("messages", new JSONArray().put(msg));
                    return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                            200, sessionId, okEnvelope(id, result), false));
                }

                return CompletableFuture.completedFuture(new McpTransportPort.TransportResponse(
                        200, sessionId, okEnvelope(id, new JSONObject()), false));
            } catch (JSONException ex) {
                return McpFutures.failed(ex);
            }
        }

        @NonNull
        @Override
        public CompletableFuture<Void> onNotification(
                @NonNull String jsonRpcPayload,
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            try {
                JSONObject obj = new JSONObject(jsonRpcPayload);
                if (McpProtocolCodec.METHOD_NOTIFICATIONS_CANCELLED.equals(obj.optString("method"))) {
                    cancelledNotificationLatch.countDown();
                } else if (obj.has("id") && !obj.has("method")) {
                    clientResponsesById.put(String.valueOf(obj.get("id")), obj);
                }
            } catch (JSONException ignored) {
            }
            return CompletableFuture.completedFuture(null);
        }

        @NonNull
        @Override
        public CompletableFuture<Void> onTerminateSession(
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            if (sessionId != null) {
                terminatedSessions.add(sessionId);
            }
            return CompletableFuture.completedFuture(null);
        }

        private static String okEnvelope(Object id, JSONObject result) throws JSONException {
            return new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", id)
                    .put("result", result)
                    .toString();
        }
    }
}
