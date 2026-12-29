package com.yovo.biz_agent.internal.android.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.catalog.ProviderEndpointSpec;
import com.yovo.biz_agent.model.catalog.ProviderTemplate;
import com.yovo.biz_agent.model.catalog.RealtimeModelProfile;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.chat.YoChatResponseFormat;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.gemini.YoGeminiPart;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiThinkingConfig;
import com.yovo.lib_ai.gemini.YoGeminiTurn;
import com.yovo.lib_ai.internal.gemini.GeminiCodec;
import com.yovo.lib_ai.internal.messages.MessagesCodec;
import com.yovo.lib_ai.internal.responses.ResponsesCodec;
import com.yovo.lib_ai.messages.YoMessageContent;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageTool;
import com.yovo.lib_ai.messages.YoSystemBlock;
import com.yovo.lib_ai.messages.YoThinkingConfig;
import com.yovo.lib_ai.platform.deepseek.DeepSeekPlatform;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;
import com.yovo.lib_ai.platform.qwen.QwenPlatform;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeOutput;
import com.yovo.lib_ai.realtime.YoRealtimeUsage;
import com.yovo.lib_ai.responses.YoResponseInput;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseTextFormat;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Wave 2A 模型网关桥接层全量单测：覆盖 429 Retry-After 错误映射、Anthropic / Responses / Gemini / Chat 编码、
 * Realtime 续传句柄与 GoAway 分发、Gemini 目录路由、以及 Embedding / TokenCounter 适配器。
 */
public final class LibAiModelGatewayBridgeTest {

    // ---------------------------------------------------------------- LibAiErrorMapper (HTTP 429)

    @Test
    public void errorMapperPreservesRetryAfterMsAndRedactsSecretsOnHttp429() {
        String secret = "sk-live-secret-token-123456";
        YoAiHttpException http429 = new YoAiHttpException(
                "Rate limit exceeded for key " + secret,
                429,
                "req_429",
                "rate_limit_error",
                "{}",
                45_000L);

        AgentError error = LibAiErrorMapper.toAgentError(http429, secret);

        assertEquals(AgentError.Kind.RATE_LIMITED, error.kind());
        assertTrue(error.retryable());
        assertEquals(45_000L, error.retryAfterMs());
        assertNotNull(error.detail());
        assertFalse(error.detail().contains(secret));
        assertTrue(error.detail().contains("***"));
    }

    @Test
    public void errorMapperUnwrapsNestedHttp429AndHandlesMissingRetryAfter() {
        YoAiHttpException cause = new YoAiHttpException(
                "Too many requests with AIzaSyDummySecretKey12345678",
                429,
                null,
                null,
                null,
                12_500L);
        RuntimeException wrapped = new RuntimeException("upstream failed", cause);

        AgentError wrappedError = LibAiErrorMapper.toAgentError(wrapped, null);
        assertEquals(AgentError.Kind.RATE_LIMITED, wrappedError.kind());
        assertEquals(12_500L, wrappedError.retryAfterMs());

        YoAiHttpException noHeader = new YoAiHttpException("429 no header", 429, null, null, null);
        AgentError noHeaderError = LibAiErrorMapper.toAgentError(noHeader, null);
        assertEquals(AgentError.Kind.RATE_LIMITED, noHeaderError.kind());
        assertEquals(-1L, noHeaderError.retryAfterMs());

        AgentError geminiRedacted = LibAiErrorMapper.toAgentError(cause, null);
        assertNotNull(geminiRedacted.detail());
        assertFalse(geminiRedacted.detail().contains("AIzaSyDummySecretKey12345678"));
    }

    // ---------------------------------------------------------------- Anthropic Messages

    @Test
    public void anthropicRequestEncodesMultiBlockCacheBreakpointsToolCacheThinkingAndOutputConfig()
            throws Exception {
        List<PromptBlock> systemBlocks = List.of(
                new PromptBlock("zone.a", PromptZone.ZONE_A_STATIC, true, "Static persona rules"),
                new PromptBlock("zone.b", PromptZone.ZONE_B_SESSION_WARM, true, "Session memory digest"),
                new PromptBlock("zone.c", PromptZone.ZONE_C_DYNAMIC, false, "Current time: 12:00"));

        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                systemBlocks,
                List.of(userMessage("Summarize today's notes")),
                List.of(sampleTool("search_notes"), sampleTool("save_note")),
                0.4,
                2048,
                ModelGatewayPort.ReasoningConfig.ofBudget(ModelGatewayPort.ReasoningEffort.HIGH, 4096),
                new ModelGatewayPort.StructuredOutputSchema(
                        "summary_schema",
                        "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"}}}",
                        true),
                "cache-key-ignored-by-anthropic");

        YoMessageRequest built = LibAiModelGateway.buildAnthropicRequest("claude-sonnet-4-5", chatRequest);

        // maxTokens 必须大于 thinking.budget_tokens
        assertTrue(built.maxTokens() > 4096);
        // Extended Thinking 启用时省略 temperature 避免 Anthropic 400
        assertNull(built.temperature());

        List<YoSystemBlock> mappedBlocks = built.systemBlocks();
        assertEquals(3, mappedBlocks.size());
        assertNotNull(mappedBlocks.get(0).cacheControl());
        assertEquals("ephemeral", mappedBlocks.get(0).cacheControl().getString("type"));
        assertNotNull(mappedBlocks.get(1).cacheControl());
        assertEquals("ephemeral", mappedBlocks.get(1).cacheControl().getString("type"));
        assertNull(mappedBlocks.get(2).cacheControl());

        List<YoMessageTool> mappedTools = built.tools();
        assertEquals(2, mappedTools.size());
        assertNull(mappedTools.get(0).cacheControl());
        assertNotNull(mappedTools.get(1).cacheControl());
        assertEquals("ephemeral", mappedTools.get(1).cacheControl().getString("type"));

        assertNotNull(built.thinking());
        assertEquals(YoThinkingConfig.Type.ENABLED, built.thinking().type());
        assertEquals(Integer.valueOf(4096), built.thinking().budgetTokens());

        assertNotNull(built.outputConfig());
        JSONObject wire = MessagesCodec.encode(built, true);
        assertEquals(3, wire.getJSONArray("system").length());
        assertEquals("ephemeral", wire.getJSONArray("system").getJSONObject(0)
                .getJSONObject("cache_control").getString("type"));
        assertFalse(wire.getJSONArray("system").getJSONObject(2).has("cache_control"));
        assertEquals("ephemeral", wire.getJSONArray("tools").getJSONObject(1)
                .getJSONObject("cache_control").getString("type"));
        assertEquals("json_schema", wire.getJSONObject("output_config")
                .getJSONObject("format").getString("type"));
    }

    @Test
    public void anthropicRequestUsesAdaptiveThinkingWhenNoBudgetSpecified() {
        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "System")),
                List.of(userMessage("Reason carefully")),
                List.of(),
                0.2,
                1024,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.MEDIUM),
                null,
                null);

        YoMessageRequest built = LibAiModelGateway.buildAnthropicRequest("claude-opus-4-6", chatRequest);
        assertNotNull(built.thinking());
        assertEquals(YoThinkingConfig.Type.ADAPTIVE, built.thinking().type());
        assertEquals(YoThinkingConfig.Display.SUMMARIZED, built.thinking().display());
    }

    // ---------------------------------------------------------------- OpenAI Responses

    @Test
    public void responsesRequestEncodesImagesToolCallsToolsReasoningSchemaAndPromptCacheKey()
            throws Exception {
        byte[] fakePng = "png-bytes".getBytes(StandardCharsets.UTF_8);
        AgentMessage userWithImage = new AgentMessage(
                "m1",
                AgentMessage.Role.USER,
                List.of(
                        new ContentPart.Text("What is in this photo?"),
                        new ContentPart.Image(fakePng, "image/png", 100L)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                100L,
                100L);
        AgentMessage assistantToolCall = new AgentMessage(
                "m2",
                AgentMessage.Role.ASSISTANT,
                List.of(
                        new ContentPart.Text("Let me inspect."),
                        new ContentPart.ToolInvocation("call_1", "lookup_item", "{\"id\":\"42\"}")),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.TOOL_CALLS,
                110L,
                110L);
        AgentMessage toolResult = new AgentMessage(
                "m3",
                AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput("call_1", "lookup_item", "{\"name\":\"widget\"}", false)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                120L,
                120L);

        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "You are precise.")),
                List.of(userWithImage, assistantToolCall, toolResult),
                List.of(sampleTool("lookup_item")),
                null,
                2048,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.HIGH),
                new ModelGatewayPort.StructuredOutputSchema(
                        "item_answer",
                        "{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},\"required\":[\"label\"]}",
                        true),
                "session-prefix-key-7");

        YoResponseRequest built = LibAiModelGateway.buildResponsesRequest("gpt-5", chatRequest);

        assertEquals("gpt-5", built.model());
        assertEquals("You are precise.", built.instructions());
        assertEquals(4, built.inputItems().size());
        assertEquals(YoResponseInput.Type.MESSAGE, built.inputItems().get(0).type());
        assertEquals(2, built.inputItems().get(0).parts().size());
        assertEquals(YoResponseInput.Type.MESSAGE, built.inputItems().get(1).type());
        assertEquals(YoResponseInput.Type.FUNCTION_CALL, built.inputItems().get(2).type());
        assertEquals(YoResponseInput.Type.FUNCTION_CALL_OUTPUT, built.inputItems().get(3).type());

        assertEquals(1, built.tools().size());
        assertEquals("lookup_item", built.tools().get(0).name());
        assertNotNull(built.reasoning());
        assertEquals("high", built.reasoning().getString("effort"));
        assertNotNull(built.textFormat());
        assertEquals(YoResponseTextFormat.Kind.JSON_SCHEMA, built.textFormat().kind());
        assertEquals("item_answer", built.textFormat().name());
        assertTrue(built.textFormat().strict());
        assertEquals("session-prefix-key-7", built.promptCacheKey());

        JSONObject wire = ResponsesCodec.encodeHttp(built, true);
        assertTrue(wire.getBoolean("stream"));
        assertEquals("session-prefix-key-7", wire.getString("prompt_cache_key"));
        assertEquals("high", wire.getJSONObject("reasoning").getString("effort"));
        assertEquals("json_schema", wire.getJSONObject("text").getJSONObject("format").getString("type"));
        assertEquals(1, wire.getJSONArray("tools").length());
    }

    // ---------------------------------------------------------------- Google Gemini

    @Test
    public void geminiRequestEncodesMultimodalHistoryToolsThinkingSchemaAndCachedContent()
            throws Exception {
        byte[] fakeJpeg = "jpeg-bytes".getBytes(StandardCharsets.UTF_8);
        AgentMessage userMsg = new AgentMessage(
                "g1",
                AgentMessage.Role.USER,
                List.of(
                        new ContentPart.Text("Check this image"),
                        new ContentPart.Image(fakeJpeg, "image/jpg", 1L)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                1L,
                1L);
        AgentMessage assistantMsg = new AgentMessage(
                "g2",
                AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.ToolInvocation("fc_1", "get_weather", "{\"city\":\"Tokyo\"}")),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.TOOL_CALLS,
                2L,
                2L);
        AgentMessage toolMsg = new AgentMessage(
                "g3",
                AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput("fc_1", "get_weather", "{\"tempC\":22}", false)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                3L,
                3L);

        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "Be concise.")),
                List.of(userMsg, assistantMsg, toolMsg),
                List.of(sampleTool("get_weather")),
                0.3,
                1024,
                ModelGatewayPort.ReasoningConfig.ofBudget(ModelGatewayPort.ReasoningEffort.MEDIUM, 2048),
                new ModelGatewayPort.StructuredOutputSchema(
                        "weather_out",
                        "{\"type\":\"OBJECT\",\"properties\":{\"summary\":{\"type\":\"STRING\"}}}",
                        true),
                "cachedContents/abc123");

        YoGeminiRequest built = LibAiModelGateway.buildGeminiRequest(
                "gemini-2.5-pro", chatRequest, Map.of("fc_1", "sig_gemini_fc1"));

        assertEquals("gemini-2.5-pro", built.model());
        assertEquals("cachedContents/abc123", built.cachedContent());
        // cachedContent 生效时不得重复下发 systemInstruction 与 tools
        assertNull(built.systemInstruction());
        assertTrue(built.tools().isEmpty());
        assertEquals(3, built.contents().size());

        YoGeminiTurn firstTurn = built.contents().get(0);
        assertEquals("user", firstTurn.role());
        assertEquals(2, firstTurn.parts().size());
        assertEquals(YoGeminiPart.Type.INLINE_DATA, firstTurn.parts().get(1).type());
        assertEquals("image/jpeg", firstTurn.parts().get(1).mimeType());

        YoGeminiTurn secondTurn = built.contents().get(1);
        assertEquals("model", secondTurn.role());
        assertEquals(YoGeminiPart.Type.FUNCTION_CALL, secondTurn.parts().get(0).type());
        assertEquals("sig_gemini_fc1", secondTurn.parts().get(0).thoughtSignature());

        YoGeminiTurn thirdTurn = built.contents().get(2);
        assertEquals("user", thirdTurn.role());
        assertEquals(YoGeminiPart.Type.FUNCTION_RESPONSE, thirdTurn.parts().get(0).type());

        // thinkingBudget 与 thinkingLevel 严格互斥
        assertNotNull(built.thinkingConfig());
        assertNull(built.thinkingConfig().thinkingLevel());
        assertEquals(Integer.valueOf(2048), built.thinkingConfig().thinkingBudget());
        assertEquals(Boolean.TRUE, built.thinkingConfig().includeThoughts());

        assertNotNull(built.responseSchema());
        assertEquals("application/json", built.responseSchema().mimeType());
        assertNotNull(built.responseSchema().schema());

        JSONObject wire = GeminiCodec.encodeGenerateRequest(built);
        assertFalse(wire.has("systemInstruction"));
        assertFalse(wire.has("tools"));
        JSONObject genConfig = wire.getJSONObject("generationConfig");
        assertFalse(genConfig.getJSONObject("thinkingConfig").has("thinkingLevel"));
        assertEquals(2048, genConfig.getJSONObject("thinkingConfig").getInt("thinkingBudget"));
        assertEquals("application/json", genConfig.getString("responseMimeType"));

        // 无 budget 时改用 thinkingLevel 且不包含 thinkingBudget
        ModelGatewayPort.ChatRequest levelReq = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "Be concise.")),
                List.of(userMsg),
                List.of(sampleTool("get_weather")),
                0.3,
                1024,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.HIGH),
                null,
                null);
        YoGeminiRequest levelBuilt = LibAiModelGateway.buildGeminiRequest("gemini-2.5-flash", levelReq);
        assertEquals("Be concise.", levelBuilt.systemInstruction());
        assertEquals(1, levelBuilt.tools().size());
        assertEquals(YoGeminiThinkingConfig.ThinkingLevel.HIGH, levelBuilt.thinkingConfig().thinkingLevel());
        assertNull(levelBuilt.thinkingConfig().thinkingBudget());
    }

    // ---------------------------------------------------------------- OpenAI Chat Completions

    @Test
    public void anthropicMergesAdjacentToolResultsPropagatesIsErrorCapsCacheBreakpointsAndReplaysThinking() {
        List<PromptBlock> fiveCachedBlocks = List.of(
                new PromptBlock("b1", PromptZone.ZONE_A_STATIC, true, "block 1"),
                new PromptBlock("b2", PromptZone.ZONE_A_STATIC, true, "block 2"),
                new PromptBlock("b3", PromptZone.ZONE_B_SESSION_WARM, true, "block 3"),
                new PromptBlock("b4", PromptZone.ZONE_B_SESSION_WARM, true, "block 4"),
                new PromptBlock("b5", PromptZone.ZONE_B_SESSION_WARM, true, "block 5"));

        AgentMessage assistantMsg = new AgentMessage(
                "a1",
                AgentMessage.Role.ASSISTANT,
                List.of(
                        new ContentPart.Reasoning("step-by-step analysis"),
                        new ContentPart.ToolInvocation("c1", "tool_a", "{}"),
                        new ContentPart.ToolInvocation("c2", "tool_b", "{}")),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, AgentMessage.FinishReason.TOOL_CALLS, 1L, 1L);
        AgentMessage tool1 = new AgentMessage(
                "t1",
                AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput("c1", "tool_a", "{\"ok\":true}", false)),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, null, 2L, 2L);
        AgentMessage tool2 = new AgentMessage(
                "t2",
                AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput("c2", "tool_b", "boom", true)),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, null, 3L, 3L);

        ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                fiveCachedBlocks,
                List.of(userMessage("Run tools"), assistantMsg, tool1, tool2),
                List.of(sampleTool("tool_a"), sampleTool("tool_b")),
                null, 2048,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.MEDIUM),
                null, null);

        YoMessageRequest built = LibAiModelGateway.buildAnthropicRequest(
                "claude-sonnet-4-5",
                req,
                Map.of("step-by-step analysis", "sig_ant_1"),
                Map.of("call:c1", List.of("redacted_opaque_payload")));

        // 1. cache_control 总数严格 <= 4
        int totalBreakpoints = 0;
        for (YoSystemBlock sb : built.systemBlocks()) {
            if (sb.cacheControl() != null) {
                totalBreakpoints++;
            }
        }
        for (YoMessageTool t : built.tools()) {
            if (t.cacheControl() != null) {
                totalBreakpoints++;
            }
        }
        assertEquals(4, totalBreakpoints);
        assertNull(built.tools().get(1).cacheControl());

        // 2. 相邻 ROLE.TOOL 必须合并成单个 role="user" turn，且错误工具输出携带 is_error=true
        assertEquals(3, built.messages().size());
        assertEquals("user", built.messages().get(0).role());
        assertEquals("assistant", built.messages().get(1).role());
        assertEquals("user", built.messages().get(2).role());
        List<YoMessageContent> mergedResults = built.messages().get(2).blocks();
        assertEquals(2, mergedResults.size());
        assertFalse(mergedResults.get(0).isError());
        assertTrue(mergedResults.get(1).isError());

        // 3. THINKING (with signature) 与 REDACTED_THINKING 正确回放
        List<YoMessageContent> assistantBlocks = built.messages().get(1).blocks();
        assertEquals(YoMessageContent.Type.THINKING, assistantBlocks.get(0).type());
        assertEquals("sig_ant_1", assistantBlocks.get(0).signature());
        assertEquals(YoMessageContent.Type.REDACTED_THINKING, assistantBlocks.get(1).type());
        assertEquals("redacted_opaque_payload", assistantBlocks.get(1).payload());
    }

    @Test
    public void chatRequestExpandsAllToolOutputsPreservesReasoningContentAndEnablesDeepSeekQwenThinking()
            throws Exception {
        AgentMessage assistantCall = new AgentMessage(
                "a1",
                AgentMessage.Role.ASSISTANT,
                List.of(
                        new ContentPart.Reasoning("thinking trace"),
                        new ContentPart.ToolInvocation("c1", "first", "{}"),
                        new ContentPart.ToolInvocation("c2", "second", "{}")),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, AgentMessage.FinishReason.TOOL_CALLS, 1L, 1L);
        AgentMessage multiToolOutputs = new AgentMessage(
                "t_multi",
                AgentMessage.Role.TOOL,
                List.of(
                        new ContentPart.ToolOutput("c1", "first", "{\"a\":1}", false),
                        new ContentPart.ToolOutput("c2", "second", "{\"b\":2}", false)),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, null, 2L, 2L);

        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "System instructions")),
                List.of(userMessage("Compute answer"), assistantCall, multiToolOutputs),
                List.of(sampleTool("first"), sampleTool("second")),
                null,
                1024,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.LOW),
                new ModelGatewayPort.StructuredOutputSchema(
                        "calc_result",
                        "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\"}}}",
                        true),
                "chat-cache-key");

        YoChatCompletionRequest deepSeek = LibAiModelGateway.buildChatRequest(
                "deepseek-reasoner", DeepSeekPlatform.ID, chatRequest);
        assertEquals("low", deepSeek.reasoningEffort());
        assertNull(deepSeek.temperature());
        assertNotNull(deepSeek.responseFormat());
        assertEquals(YoChatResponseFormat.Kind.JSON_SCHEMA, deepSeek.responseFormat().kind());
        assertEquals("calc_result", deepSeek.responseFormat().schemaName());
        assertNotNull(deepSeek.options());
        assertEquals("chat-cache-key", deepSeek.options().promptCacheKey());
        assertNotNull(deepSeek.options().thinking());
        assertEquals("enabled", deepSeek.options().thinking().getString("type"));

        // assistant reasoning_content 必须保留，且单条 AgentMessage 中两个 ToolOutput 都必须展开
        assertEquals(5, deepSeek.messages().size()); // system + user + assistant + tool(c1) + tool(c2)
        assertEquals("thinking trace", deepSeek.messages().get(2).reasoningContent());
        assertEquals("tool", deepSeek.messages().get(3).role());
        assertEquals("c1", deepSeek.messages().get(3).toolCallId());
        assertEquals("tool", deepSeek.messages().get(4).role());
        assertEquals("c2", deepSeek.messages().get(4).toolCallId());

        YoChatCompletionRequest qwen = LibAiModelGateway.buildChatRequest(
                "qwen-max", QwenPlatform.ID, chatRequest);
        assertNotNull(qwen.options());
        assertNotNull(qwen.options().thinking());
        assertEquals("enabled", qwen.options().thinking().getString("type"));
    }

    @Test
    public void chatRequestEncodesReasoningEffortResponseFormatAndPromptCacheKey() {
        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "System instructions")),
                List.of(userMessage("Compute answer")),
                List.of(),
                null,
                1024,
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.LOW),
                new ModelGatewayPort.StructuredOutputSchema(
                        "calc_result",
                        "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"number\"}}}",
                        true),
                "chat-cache-key");

        YoChatCompletionRequest built = LibAiModelGateway.buildChatRequest("o3-mini", chatRequest);

        assertEquals("low", built.reasoningEffort());
        assertNull(built.temperature());
        assertNotNull(built.responseFormat());
        assertEquals(YoChatResponseFormat.Kind.JSON_SCHEMA, built.responseFormat().kind());
        assertEquals("calc_result", built.responseFormat().schemaName());
        assertNotNull(built.options());
        assertEquals("chat-cache-key", built.options().promptCacheKey());
    }

    // ---------------------------------------------------------------- Protocol Routing & Realtime & Catalog

    @Test
    public void protocolRoutingAndRealtimeResumptionAndGoAwayWorkForGeminiLive() {
        ResolvedModelEndpoint geminiEndpoint = endpoint(
                "gemini",
                "gemini-2.5-flash-native-audio-preview",
                GeminiPlatform.DEFAULT_BASE_URL,
                "gemini|gemini_generate_content",
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.AUDIO_BIDI));

        assertEquals(YoProtocol.GEMINI_GENERATE_CONTENT, LibAiModelGateway.resolveProtocol(geminiEndpoint));
        assertEquals(
                GeminiPlatform.ID,
                LibAiModelGateway.resolveTemplateId(geminiEndpoint, YoProtocol.GEMINI_GENERATE_CONTENT));

        ModelGatewayPort.RealtimeOpenRequest openReq = new ModelGatewayPort.RealtimeOpenRequest(
                "Help the user concisely",
                List.of(sampleTool("check_calendar")),
                RealtimeBehaviorHook.TurnDetectionPreference.SEMANTIC_VAD_BARGE_IN,
                "Puck",
                "resume-handle-xyz");

        YoRealtimeConfig realtimeConfig = LibAiModelGateway.buildRealtimeConfig(geminiEndpoint, openReq);
        assertEquals(YoRealtimeDialect.GEMINI_LIVE, realtimeConfig.dialect());
        assertEquals("resume-handle-xyz", realtimeConfig.resumptionHandle());
        assertEquals("Puck", realtimeConfig.voice());
        assertEquals(1, realtimeConfig.tools().size());

        AtomicReference<String> receivedHandle = new AtomicReference<>();
        AtomicLong receivedGoAwayMs = new AtomicLong(-1L);
        AtomicReference<AgentUsage> receivedUsage = new AtomicReference<>();

        AtomicReference<AgentError> receivedError = new AtomicReference<>();
        ModelGatewayPort.RealtimeListener listener = new StubRealtimeListener() {
            @Override
            public void onResumptionHandleUpdated(@NonNull String handle) {
                receivedHandle.set(handle);
            }

            @Override
            public void onGoAway(long timeLeftMs) {
                receivedGoAwayMs.set(timeLeftMs);
            }

            @Override
            public void onResponseDone(@NonNull AgentUsage usage) {
                receivedUsage.set(usage);
            }

            @Override
            public void onError(@NonNull AgentError error) {
                receivedError.set(error);
            }
        };

        StringBuilder buf = new StringBuilder();
        LibAiModelGateway.dispatchRealtimeOutput(
                new YoRealtimeOutput.ResumptionHandleUpdated("new-handle-99", true),
                "gemini-2.5-flash-native-audio-preview",
                "gemini-2.5-flash-native-audio-preview",
                "AIza-test-key",
                buf,
                listener);
        LibAiModelGateway.dispatchRealtimeOutput(
                new YoRealtimeOutput.GoAway(30_000L, "session_limit"),
                "gemini-2.5-flash-native-audio-preview",
                "gemini-2.5-flash-native-audio-preview",
                "AIza-test-key",
                buf,
                listener);
        LibAiModelGateway.dispatchRealtimeOutput(
                new YoRealtimeOutput.ResponseDone("completed", new YoRealtimeUsage(100, 40, 140, 60, null)),
                "gemini-2.5-flash-native-audio-preview",
                "gemini-2.5-flash-native-audio-preview",
                "AIza-test-key",
                buf,
                listener);
        LibAiModelGateway.dispatchRealtimeOutput(
                new YoRealtimeOutput.Failed(YoAiErrorKind.RATE_LIMITED, "429 slow down", 18_500L),
                "gemini-2.5-flash-native-audio-preview",
                "gemini-2.5-flash-native-audio-preview",
                "AIza-test-key",
                buf,
                listener);

        assertEquals("new-handle-99", receivedHandle.get());
        assertEquals(30_000L, receivedGoAwayMs.get());
        assertNotNull(receivedUsage.get());
        assertEquals(60, receivedUsage.get().cacheReadInputTokens());
        assertNotNull(receivedError.get());
        assertEquals(AgentError.Kind.RATE_LIMITED, receivedError.get().kind());
        assertEquals(18_500L, receivedError.get().retryAfterMs());

        // Verify LibAiProviderCatalogAdapter exposes Gemini template, protocol resolution, and Gemini Live profile
        try (LibAiClientPool pool = new LibAiClientPool(Runnable::run)) {
            LibAiProviderCatalogAdapter catalog = new LibAiProviderCatalogAdapter(pool);
            ProviderTemplate geminiTemplate = null;
            for (ProviderTemplate t : catalog.templates()) {
                if (GeminiPlatform.ID.equals(t.templateId())) {
                    geminiTemplate = t;
                    break;
                }
            }
            assertNotNull(geminiTemplate);
            assertTrue(geminiTemplate.protocolIds().contains(YoProtocol.GEMINI_GENERATE_CONTENT.id()));

            RealtimeModelProfile profile = catalog.describeRealtimeModel(
                    GeminiPlatform.DEFAULT_BASE_URL,
                    "gemini-2.5-flash-native-audio-preview");
            assertTrue(profile.audioBidi());
            assertTrue(profile.visionInput());
            assertTrue(profile.toolCalling());

            ProviderEndpointSpec spec = new ProviderEndpointSpec(
                    "gemini",
                    GeminiPlatform.ID,
                    GeminiPlatform.DEFAULT_BASE_URL,
                    "gemini|gemini_generate_content",
                    "AIza-test-key");
            assertEquals(YoProtocol.GEMINI_GENERATE_CONTENT, LibAiProviderCatalogAdapter.resolveProbeProtocol(spec));
        }
    }

    @Test
    public void tokenCountRequestBuildsProtocolSpecificShapes() {
        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "System prompt")),
                List.of(userMessage("Count my tokens")),
                List.of(sampleTool("ping")),
                null,
                256,
                ModelGatewayPort.ReasoningConfig.DISABLED,
                null,
                null);

        YoTokenCountRequest anthropic = LibAiModelGateway.buildTokenCountRequest(
                "claude-sonnet-4-5", YoProtocol.MESSAGES, chatRequest);
        assertEquals("System prompt", anthropic.system());
        assertEquals(1, anthropic.messages().size());
        assertEquals(1, anthropic.tools().size());

        YoTokenCountRequest gemini = LibAiModelGateway.buildTokenCountRequest(
                "gemini-2.5-pro", YoProtocol.GEMINI_GENERATE_CONTENT, chatRequest);
        assertEquals("System prompt", gemini.system());
        assertEquals(1, gemini.messages().size());
        assertTrue(gemini.messages().get(0).has("parts"));
        assertEquals(1, gemini.tools().size());

        YoTokenCountRequest openai = LibAiModelGateway.buildTokenCountRequest(
                "gpt-4.1", YoProtocol.RESPONSES, chatRequest);
        assertEquals(2, openai.inputItems().size());
    }

    // ---------------------------------------------------------------- ModelPoolEmbeddingAdapter & GatewayTokenCounterAdapter

    @Test
    public void embeddingAdapterEmbedsBatchCachesModelAndDimensionsAndDegradesWhenUnconfigured()
            throws Exception {
        ResolvedModelEndpoint embedEndpoint = endpoint(
                "openai",
                "text-embedding-3-small",
                "https://api.openai.com",
                "openai|chat_completions",
                Set.of(ModelCapability.EMBEDDING));

        FakeModelPool configuredPool = new FakeModelPool(
                List.of(embedEndpoint.descriptor()),
                Map.of(ModelCapabilitySlot.DEFAULT_EMBEDDING, embedEndpoint.descriptor().ref()),
                Map.of(embedEndpoint.descriptor().ref(), embedEndpoint));

        FakeModelGateway fakeGateway = new FakeModelGateway();
        fakeGateway.vectorsToReturn = List.of(
                new float[]{0.1f, 0.2f, 0.3f},
                new float[]{0.4f, 0.5f, 0.6f});

        ModelRouter router = new ModelRouter(configuredPool, new EndpointCircuitBreaker(() -> 1_000L));
        ModelPoolEmbeddingAdapter adapter = new ModelPoolEmbeddingAdapter(router, fakeGateway);

        assertTrue(adapter.isAvailable());
        assertEquals("text-embedding-3-small", adapter.activeModelId());
        assertEquals(0, adapter.dimensions());

        List<float[]> vectors = adapter.embedBatch(List.of("hello", "world")).get();
        assertEquals(2, vectors.size());
        assertEquals(3, adapter.dimensions());
        assertEquals("text-embedding-3-small", adapter.activeModelId());
        assertEquals(List.of("hello", "world"), fakeGateway.lastEmbedTexts);

        // 空批量直接返回空列表
        assertTrue(adapter.embedBatch(List.of()).get().isEmpty());

        // 未配置 Embedding 模型时 isAvailable() == false 且 embedBatch 返回失败 Future
        FakeModelPool emptyPool = new FakeModelPool(List.of(), Map.of(), Map.of());
        ModelRouter emptyRouter = new ModelRouter(emptyPool, new EndpointCircuitBreaker(() -> 1_000L));
        ModelPoolEmbeddingAdapter unavailable = new ModelPoolEmbeddingAdapter(emptyRouter, fakeGateway);

        assertFalse(unavailable.isAvailable());
        assertNull(unavailable.activeModelId());
        assertEquals(0, unavailable.dimensions());
        try {
            unavailable.embedBatch(List.of("hello")).get();
            fail("Expected ExecutionException when no embedding model is configured");
        } catch (ExecutionException expected) {
            assertTrue(expected.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    public void tokenCounterAdapterDelegatesToGatewayAndPropagatesErrors() throws Exception {
        ResolvedModelEndpoint ep = endpoint(
                "anthropic",
                "claude-sonnet-4-5",
                "https://api.anthropic.com",
                "anthropic|messages",
                Set.of(ModelCapability.TEXT_STREAM));
        ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                "sys", List.of(userMessage("hi")), List.of(), null, 128, false);

        FakeModelGateway gateway = new FakeModelGateway();
        gateway.tokenCountToReturn = 321;

        GatewayTokenCounterAdapter counter = new GatewayTokenCounterAdapter(gateway);
        assertEquals(Integer.valueOf(321), counter.countTokens(ep, req).get());

        gateway.tokenCountError = AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, "not supported");
        CompletableFuture<Integer> failed = counter.countTokens(ep, req);
        assertTrue(failed.isCompletedExceptionally());
    }

    // ---------------------------------------------------------------- Fixtures

    @NonNull
    private static AgentMessage userMessage(@NonNull String text) {
        return new AgentMessage(
                "u1",
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                1L,
                1L);
    }

    @NonNull
    private static ToolSpec sampleTool(@NonNull String name) {
        return new ToolSpec(
                name,
                "Sample tool " + name,
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}",
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_OPEN_WORLD,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                10_000L,
                Set.of(ModelCapability.TOOL_CALLING));
    }

    @NonNull
    private static ResolvedModelEndpoint endpoint(
            @NonNull String providerId,
            @NonNull String modelId,
            @NonNull String baseUrl,
            @NonNull String protocolId,
            @NonNull Set<ModelCapability> capabilities) {
        ModelDescriptor descriptor = new ModelDescriptor(
                new ModelRef(providerId, modelId),
                modelId,
                null,
                ModelTransportKind.HTTP_CHAT,
                ModelTier.FAST,
                capabilities,
                128_000,
                4096,
                true);
        return new ResolvedModelEndpoint(descriptor, baseUrl, "test-api-key-12345678", protocolId, null);
    }

    private static final class FakeModelPool implements ModelPoolPort {
        private final List<ModelDescriptor> models;
        private final Map<ModelCapabilitySlot, ModelRef> defaults;
        private final Map<ModelRef, ResolvedModelEndpoint> endpoints;

        FakeModelPool(
                List<ModelDescriptor> models,
                Map<ModelCapabilitySlot, ModelRef> defaults,
                Map<ModelRef, ResolvedModelEndpoint> endpoints) {
            this.models = models;
            this.defaults = defaults;
            this.endpoints = endpoints;
        }

        @NonNull
        @Override
        public List<ModelDescriptor> listModels() {
            return models;
        }

        @NonNull
        @Override
        public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
            return defaults;
        }

        @NonNull
        @Override
        public Map<String, ModelRef> perAgentBindings() {
            return Map.of();
        }

        @Nullable
        @Override
        public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
            return endpoints.get(ref);
        }

        @Nullable
        @Override
        public String userCustomInstructions() {
            return null;
        }

        @Override
        public boolean isMemoryEnabled() {
            return true;
        }
    }

    private static final class FakeModelGateway implements ModelGatewayPort {
        List<float[]> vectorsToReturn = List.of();
        List<String> lastEmbedTexts = List.of();
        int tokenCountToReturn;
        @Nullable
        AgentError tokenCountError;

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            return () -> {
            };
        }

        @NonNull
        @Override
        public RealtimeChannel openRealtime(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull RealtimeOpenRequest request,
                @NonNull RealtimeListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void embed(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull List<String> texts,
                @NonNull Consumer<List<float[]>> onVectors,
                @NonNull Consumer<AgentError> onError) {
            lastEmbedTexts = List.copyOf(texts);
            onVectors.accept(vectorsToReturn);
        }

        @Override
        public void countTokens(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull Consumer<Integer> onTokenCount,
                @NonNull Consumer<AgentError> onError) {
            if (tokenCountError != null) {
                onError.accept(tokenCountError);
            } else {
                onTokenCount.accept(tokenCountToReturn);
            }
        }
    }

    private abstract static class StubRealtimeListener implements ModelGatewayPort.RealtimeListener {
        @Override
        public void onOpened(int inputSampleRateHz, int outputSampleRateHz, boolean nativeFullDuplex) {
        }

        @Override
        public void onSpeechStarted() {
        }

        @Override
        public void onSpeechStopped() {
        }

        @Override
        public void onResponseCreated() {
        }

        @Override
        public void onAudioDelta(@NonNull String itemId, int contentIndex, @NonNull byte[] pcm16) {
        }

        @Override
        public void onAssistantTranscriptDelta(@NonNull String delta) {
        }

        @Override
        public void onAssistantTranscriptDone(@NonNull String fullText) {
        }

        @Override
        public void onUserTranscriptDone(@NonNull String fullText) {
        }

        @Override
        public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
        }

        @Override
        public void onResponseDone(@NonNull AgentUsage usage) {
        }

        @Override
        public void onError(@NonNull AgentError error) {
        }

        @Override
        public void onClosed(boolean normal, @Nullable String reason) {
        }
    }
}
