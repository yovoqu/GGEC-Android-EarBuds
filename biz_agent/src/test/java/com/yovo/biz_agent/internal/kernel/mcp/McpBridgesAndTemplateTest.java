package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.mcp.McpElicitationRequest;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpSamplingResponse;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpToolDefinition;
import com.yovo.biz_agent.model.mcp.McpTransportType;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 覆盖 RFC 6570 URI 模板匹配/展开、Resource TTL 缓存与订阅失效、Prompt 技能映射、
 * Elicitation URL 安全策略拦截与 Sampling 默认拒绝/闸门限额放行。
 */
public final class McpBridgesAndTemplateTest {

    @Test
    public void rfc6570TemplateMatcherSupportsLevel1AndLevel2() {
        Rfc6570UriTemplateMatcher calendar = Rfc6570UriTemplateMatcher.compile("calendar://events/{date}");
        assertTrue(calendar.matches("calendar://events/2026-12-28"));
        assertFalse(calendar.matches("calendar://events/2026/12/28"));
        Map<String, String> calVars = calendar.match("calendar://events/2026-12-28");
        assertNotNull(calVars);
        assertEquals("2026-12-28", calVars.get("date"));
        assertEquals("calendar://events/2026-12-28", calendar.expand(Map.of("date", "2026-12-28")));

        Rfc6570UriTemplateMatcher reserved = Rfc6570UriTemplateMatcher.compile("docs://{+path}");
        assertTrue(reserved.matches("docs://guides/mcp/2025-11-25.md"));
        Map<String, String> pathVars = reserved.match("docs://guides/mcp/2025-11-25.md");
        assertNotNull(pathVars);
        assertEquals("guides/mcp/2025-11-25.md", pathVars.get("path"));
        assertEquals("docs://guides/mcp/2025-11-25.md",
                reserved.expand(Map.of("path", "guides/mcp/2025-11-25.md")));

        Rfc6570UriTemplateMatcher fragment = Rfc6570UriTemplateMatcher.compile("manual://spec{#section}");
        assertEquals("manual://spec#elicitation", fragment.expand(Map.of("section", "elicitation")));
        Map<String, String> fragVars = fragment.match("manual://spec#elicitation");
        assertNotNull(fragVars);
        assertEquals("elicitation", fragVars.get("section"));
        assertNull(fragment.match("manual://spec"));
    }

    @Test
    public void resourceBridgeMatchesTemplatesCachesWithTtlAndInvalidatesOnUpdateNotification() throws Exception {
        AtomicLong nowMs = new AtomicLong(10_000L);
        McpResourceCache cache = new McpResourceCache(nowMs::get, 16, 5_000L);
        McpResourceBridge bridge = new McpResourceBridge("cal-srv", cache, AgentLogger.SILENT);

        AtomicInteger readCount = new AtomicInteger(0);
        AtomicInteger subscribeCount = new AtomicInteger(0);
        McpResourceBridge.RemoteResourceClient remote = new McpResourceBridge.RemoteResourceClient() {
            @NonNull
            @Override
            public CompletableFuture<List<ContentPart>> readResource(@NonNull String uri) {
                int n = readCount.incrementAndGet();
                return CompletableFuture.completedFuture(List.of(new ContentPart.Text("rev" + n + ":" + uri)));
            }

            @NonNull
            @Override
            public CompletableFuture<Void> subscribeResource(@NonNull String uri) {
                subscribeCount.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }

            @NonNull
            @Override
            public CompletableFuture<Void> unsubscribeResource(@NonNull String uri) {
                return CompletableFuture.completedFuture(null);
            }
        };

        bridge.syncCatalog(
                List.of(new McpResourceDefinition("notes://pinned", "Pinned", "Pinned note", "text/plain", null)),
                List.of(new McpResourceTemplate("calendar://events/{date}", "Events", "Daily events", "application/json")),
                true,
                remote);

        assertTrue(bridge.canHandle("notes://pinned"));
        assertTrue(bridge.canHandle("calendar://events/2026-12-28"));
        assertFalse(bridge.canHandle("unknown://foo"));

        // 首次读取命中模板并触发订阅 + 写入缓存
        List<ContentPart> first = bridge.readAsync("calendar://events/2026-12-28").get(2, TimeUnit.SECONDS);
        assertEquals("rev1:calendar://events/2026-12-28", ((ContentPart.Text) first.get(0)).text());
        assertEquals(1, readCount.get());
        assertEquals(1, subscribeCount.get());

        // TTL 内二次读取命中缓存，不发起远端 RPC
        nowMs.addAndGet(2_000L);
        List<ContentPart> cached = bridge.readAsync("calendar://events/2026-12-28").get(2, TimeUnit.SECONDS);
        assertEquals("rev1:calendar://events/2026-12-28", ((ContentPart.Text) cached.get(0)).text());
        assertEquals(1, readCount.get());

        // 收到 notifications/resources/updated -> 立即失效缓存，再次读取拉取最新版本
        bridge.onResourceUpdated("calendar://events/2026-12-28");
        List<ContentPart> updated = bridge.readAsync("calendar://events/2026-12-28").get(2, TimeUnit.SECONDS);
        assertEquals("rev2:calendar://events/2026-12-28", ((ContentPart.Text) updated.get(0)).text());
        assertEquals(2, readCount.get());

        // TTL 过期后自动重新拉取
        nowMs.addAndGet(6_000L);
        List<ContentPart> expired = bridge.readAsync("calendar://events/2026-12-28").get(2, TimeUnit.SECONDS);
        assertEquals("rev3:calendar://events/2026-12-28", ((ContentPart.Text) expired.get(0)).text());
        assertEquals(3, readCount.get());
    }

    @Test
    public void promptBridgeExposesSkillDescriptorsAndValidatesRequiredArgs() throws Exception {
        McpPromptBridge promptBridge = new McpPromptBridge("kb");
        promptBridge.syncPrompts(
                List.of(new McpPromptDefinition(
                        "triage_bug",
                        "Analyze and triage an issue report",
                        List.of(new McpPromptDefinition.PromptArgument("issueId", "Issue ID", true)))),
                (name, args) -> CompletableFuture.completedFuture(List.of(
                        new McpPromptMessage("user", List.of(new ContentPart.Text(name + ":" + args.get("issueId")))))));

        List<SkillDescriptor> skills = promptBridge.toSkillDescriptors();
        assertEquals(1, skills.size());
        assertEquals("mcp_prompt__kb__triage_bug", skills.get(0).id());

        // 缺少必填参数被拦截
        CompletableFuture<List<McpPromptMessage>> missing = promptBridge.getPrompt("triage_bug", Map.of());
        assertTrue(missing.isCompletedExceptionally());

        // 传全参数成功返回
        List<McpPromptMessage> ok = promptBridge.getPrompt("triage_bug", Map.of("issueId", "BUG-7"))
                .get(2, TimeUnit.SECONDS);
        assertEquals("triage_bug:BUG-7", ((ContentPart.Text) ok.get(0).content().get(0)).text());
    }

    @Test
    public void elicitationBridgeBlocksNonHttpsUrlsAndAllowsSafeHttpsAndForm() throws Exception {
        AtomicBoolean uiInvoked = new AtomicBoolean(false);
        McpElicitationBridge bridge = new McpElicitationBridge(
                req -> {
                    uiInvoked.set(true);
                    if (req.mode() == McpElicitationRequest.Mode.FORM) {
                        return CompletableFuture.completedFuture(
                                McpElicitationResponse.accept("{\"confirmed\":true}"));
                    }
                    return CompletableFuture.completedFuture(McpElicitationResponse.acceptUrlCompleted());
                },
                McpElicitationBridge.UrlPolicy.httpsHostAllowlist(Set.of("trusted.example.com")),
                AgentLogger.SILENT);

        McpServerConfig config = McpServerConfig.builder(
                        "srv", McpTransportType.STREAMABLE_HTTP, "https://mcp.trusted.example.com")
                .allowElicitation(true)
                .build();

        // 拦截所有非 https://、内嵌凭据、非法主机跳转，且绝不触达 UI 回调
        List<String> unsafeUrls = List.of(
                "http://trusted.example.com/login",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "data:text/html,<h1>phish</h1>",
                "https://user:secret@trusted.example.com/oauth",
                "https://evil.attacker.org/steal");
        for (String badUrl : unsafeUrls) {
            uiInvoked.set(false);
            McpElicitationRequest req = McpElicitationRequest.url("r1", "srv", "Open link", badUrl, "e1");
            McpElicitationResponse resp = bridge.handleElicitation(config, req).get(2, TimeUnit.SECONDS);
            assertEquals("Must decline unsafe URL: " + badUrl, McpElicitationResponse.Action.DECLINE, resp.action());
            assertFalse("UI handler must never be called for unsafe URL: " + badUrl, uiInvoked.get());
        }

        // 合法 https + 命中白名单域名放行
        uiInvoked.set(false);
        McpElicitationRequest goodUrl = McpElicitationRequest.url(
                "r2", "srv", "Complete consent", "https://auth.trusted.example.com/consent", "e2");
        McpElicitationResponse urlResp = bridge.handleElicitation(config, goodUrl).get(2, TimeUnit.SECONDS);
        assertEquals(McpElicitationResponse.Action.ACCEPT, urlResp.action());
        assertTrue(uiInvoked.get());

        // FORM 模式正常放行
        uiInvoked.set(false);
        McpElicitationRequest formReq = McpElicitationRequest.form(
                "r3", "srv", "Confirm action", "{\"type\":\"object\",\"properties\":{\"confirmed\":{\"type\":\"boolean\"}}}");
        McpElicitationResponse formResp = bridge.handleElicitation(config, formReq).get(2, TimeUnit.SECONDS);
        assertEquals(McpElicitationResponse.Action.ACCEPT, formResp.action());
        assertEquals("{\"confirmed\":true}", formResp.contentJson());
        assertTrue(uiInvoked.get());
    }

    @Test
    public void samplingBridgeDeniesByDefaultAndEnforcesGateBudgetWhenEnabled() throws Exception {
        AtomicBoolean gateCalled = new AtomicBoolean(false);
        AtomicReference<McpSamplingRequest> invokedReq = new AtomicReference<>();

        McpSamplingBridge bridge = new McpSamplingBridge(
                (cfg, req) -> {
                    gateCalled.set(true);
                    if (req.messages().isEmpty()) {
                        return CompletableFuture.completedFuture(
                                new McpSamplingBridge.GateDecision.Rejected("Empty messages"));
                    }
                    return CompletableFuture.completedFuture(
                            new McpSamplingBridge.GateDecision.Approved(256));
                },
                approvedReq -> {
                    invokedReq.set(approvedReq);
                    return CompletableFuture.completedFuture(new McpSamplingResponse(
                            "assistant",
                            List.of(new ContentPart.Text("summary")),
                            "test-model",
                            "endTurn"));
                },
                AgentLogger.SILENT);

        McpSamplingRequest request = new McpSamplingRequest(
                "srv",
                List.of(new McpSamplingRequest.SamplingMessage("user", List.of(new ContentPart.Text("hi")))),
                "Be brief",
                List.of(new McpToolDefinition("lookup", "Lookup", "{\"type\":\"object\"}",
                        ToolAnnotations.READ_ONLY_LOCAL)),
                "auto",
                4096,
                0.2,
                List.of());

        // 默认 allowSampling=false -> 立即拒绝，绝不调用闸门或模型
        McpServerConfig deniedCfg = McpServerConfig.builder(
                        "srv", McpTransportType.IN_PROCESS, "inproc://srv")
                .build();
        assertFalse(deniedCfg.allowSampling());
        CompletableFuture<McpSamplingResponse> deniedFuture = bridge.handleSampling(deniedCfg, request);
        assertTrue(deniedFuture.isCompletedExceptionally());
        assertFalse(gateCalled.get());
        assertNull(invokedReq.get());

        // 开启 allowSampling=true -> 经由闸门审批并将 maxTokens 从 4096 裁剪至 256
        McpServerConfig allowedCfg = McpServerConfig.builder(
                        "srv", McpTransportType.IN_PROCESS, "inproc://srv")
                .allowSampling(true)
                .build();
        McpSamplingResponse resp = bridge.handleSampling(allowedCfg, request).get(2, TimeUnit.SECONDS);
        assertTrue(gateCalled.get());
        assertNotNull(invokedReq.get());
        assertEquals(256, invokedReq.get().maxTokens());
        assertEquals(1, invokedReq.get().tools().size());
        assertEquals("auto", invokedReq.get().toolChoice());
        assertEquals("summary", ((ContentPart.Text) resp.content().get(0)).text());
    }
}
