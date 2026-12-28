package com.yovo.lib_ai.messages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.internal.messages.MessagesCodec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

/**
 * 验证 Anthropic 多块 System Prompt（{@link YoSystemBlock}）与工具级 {@code cache_control} 编码，
 * 以及用量对象的 {@code cacheReadInputTokens} / {@code cacheCreationInputTokens} 访问器。
 */
public final class MessagesPromptCacheTest {

    @Test
    public void encodesMultiBlockSystemWithIndependentCacheBreakpointsAndToolCacheControl() throws Exception {
        JSONObject ephemeral = new JSONObject().put("type", "ephemeral");
        YoMessageTool weather = YoMessageTool.function(
                "get_weather", "Lookup weather", new JSONObject().put("type", "object"));
        YoMessageTool calendar = YoMessageTool.function(
                "list_events", "List events", new JSONObject().put("type", "object"))
                .withCacheControl(ephemeral);

        YoMessageRequest request = YoMessageRequest.builder()
                .model("claude-sonnet-4-20250514")
                .maxTokens(256)
                .systemBlocks(List.of(
                        YoSystemBlock.ephemeral("Zone A static instructions"),
                        YoSystemBlock.ephemeral("Zone B stable memory checkpoint"),
                        YoSystemBlock.of("Zone C dynamic current time")))
                .addUserMessage("Hi")
                .addTool(weather)
                .addTool(calendar)
                .build();

        JSONObject encoded = MessagesCodec.encode(request, false);
        JSONArray system = encoded.getJSONArray("system");
        assertEquals(3, system.length());

        assertEquals("text", system.getJSONObject(0).getString("type"));
        assertEquals("Zone A static instructions", system.getJSONObject(0).getString("text"));
        assertEquals("ephemeral", system.getJSONObject(0).getJSONObject("cache_control").getString("type"));

        assertEquals("Zone B stable memory checkpoint", system.getJSONObject(1).getString("text"));
        assertEquals("ephemeral", system.getJSONObject(1).getJSONObject("cache_control").getString("type"));

        assertEquals("Zone C dynamic current time", system.getJSONObject(2).getString("text"));
        assertFalse("Dynamic zone C must not carry cache_control", system.getJSONObject(2).has("cache_control"));

        JSONArray tools = encoded.getJSONArray("tools");
        assertEquals(2, tools.length());
        assertFalse(tools.getJSONObject(0).has("cache_control"));
        assertTrue(tools.getJSONObject(1).has("cache_control"));
        assertEquals("ephemeral", tools.getJSONObject(1).getJSONObject("cache_control").getString("type"));
    }

    @Test
    public void preservesLegacyStringSystemEncodingWhenSystemBlocksEmpty() throws Exception {
        YoMessageRequest plain = YoMessageRequest.builder()
                .model("claude-sonnet-4-20250514")
                .maxTokens(64)
                .system("Plain system")
                .addUserMessage("Hello")
                .build();
        JSONObject encoded = MessagesCodec.encode(plain, false);
        assertEquals("Plain system", encoded.getString("system"));
    }

    @Test
    public void decodesCacheReadAndCacheCreationInputTokens() {
        String raw = """
                {
                  "id": "msg_cache_1",
                  "type": "message",
                  "role": "assistant",
                  "model": "claude-sonnet-4-20250514",
                  "stop_reason": "end_turn",
                  "content": [{"type": "text", "text": "ok"}],
                  "usage": {
                    "input_tokens": 100,
                    "output_tokens": 20,
                    "cache_read_input_tokens": 800,
                    "cache_creation_input_tokens": 300
                  }
                }
                """;
        YoMessage decoded = MessagesCodec.decode(raw);
        assertEquals(Integer.valueOf(800), decoded.usage().cachedInputTokens());
        assertEquals(Integer.valueOf(800), decoded.usage().cacheReadInputTokens());
        assertEquals(Integer.valueOf(300), decoded.usage().cacheCreationInputTokens());
    }
}
