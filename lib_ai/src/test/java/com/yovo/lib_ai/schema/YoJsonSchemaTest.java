package com.yovo.lib_ai.schema;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.chat.YoChatTool;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponseSchema;
import com.yovo.lib_ai.gemini.YoGeminiTool;
import com.yovo.lib_ai.gemini.YoGeminiTurn;
import com.yovo.lib_ai.internal.chat.ChatCodec;
import com.yovo.lib_ai.internal.gemini.GeminiCodec;
import com.yovo.lib_ai.internal.messages.MessagesCodec;
import com.yovo.lib_ai.internal.responses.ResponsesCodec;
import com.yovo.lib_ai.internal.retrieval.TokenCodec;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageTool;
import com.yovo.lib_ai.messages.YoMessageTurn;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeTool;
import com.yovo.lib_ai.responses.YoResponseInput;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseTool;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

/**
 * 跨厂商 JSON Schema 方言编译器（{@link YoJsonSchema}）及全部线缆编解码器端到端契约测试。
 */
public final class YoJsonSchemaTest {

    private static final String LEGACY_FORGET_SCHEMA_WITH_TOP_ANYOF = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"fact_id\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Exact fact ID\"},"
            + "\"topic\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Topic keyword\"}"
            + "},"
            + "\"anyOf\":[{\"required\":[\"fact_id\"]},{\"required\":[\"topic\"]}],"
            + "\"additionalProperties\":false"
            + "}";

    @Test
    public void openAiFunctionStripsTopLevelAnyOfAndPreservesFieldsAndConstraintHint() throws Exception {
        JSONObject raw = new JSONObject(LEGACY_FORGET_SCHEMA_WITH_TOP_ANYOF);
        String originalSnapshot = raw.toString();

        JSONObject compiled = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.OPENAI_FUNCTION, false);

        // 纯函数保证：绝不篡改调用方入参
        assertEquals(originalSnapshot, raw.toString());
        assertEquals("object", compiled.getString("type"));
        assertFalse("Top-level anyOf must be eliminated", compiled.has("anyOf"));
        assertFalse(compiled.has("oneOf"));
        assertFalse(compiled.has("allOf"));
        assertFalse(compiled.has("enum"));
        assertFalse(compiled.has("const"));
        assertFalse(compiled.has("not"));
        assertTrue(compiled.getJSONObject("properties").has("fact_id"));
        assertTrue(compiled.getJSONObject("properties").has("topic"));
        assertFalse(compiled.getBoolean("additionalProperties"));
        assertTrue("Branch required hint should be preserved in description",
                compiled.optString("description", "").contains("fact_id")
                        && compiled.optString("description", "").contains("topic"));
        assertTrue(YoJsonSchema.findCanonicalToolViolations(compiled).isEmpty());
    }

    @Test
    public void openAiFunctionMergesTopLevelOneOfAndAllOfBranches() throws Exception {
        JSONObject raw = new JSONObject("""
                {
                  "oneOf": [
                    {
                      "type": "object",
                      "properties": {
                        "model": {"type": "string"},
                        "setting": {"type": "string", "enum": ["anc", "eq"]}
                      },
                      "required": ["model", "setting"]
                    },
                    {
                      "type": "object",
                      "properties": {
                        "model": {"type": "string"},
                        "all": {"type": "boolean"}
                      },
                      "required": ["model", "all"]
                    }
                  ],
                  "enum": ["bad"],
                  "const": "bad",
                  "not": {"type": "null"}
                }
                """);

        JSONObject compiled = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.OPENAI_FUNCTION, false);
        assertEquals("object", compiled.getString("type"));
        assertFalse(compiled.has("oneOf"));
        assertFalse(compiled.has("enum"));
        assertFalse(compiled.has("const"));
        assertFalse(compiled.has("not"));
        JSONObject props = compiled.getJSONObject("properties");
        assertTrue(props.has("model"));
        assertTrue(props.has("setting"));
        assertTrue(props.has("all"));
        // 公共 required 交集为 ["model"]
        JSONArray required = compiled.getJSONArray("required");
        assertEquals(1, required.length());
        assertEquals("model", required.getString(0));
    }

    @Test
    public void openAiStrictClosureMakesOptionalFieldsNullableAndClosesNestedObjects() throws Exception {
        JSONObject raw = new JSONObject("""
                {
                  "type": "object",
                  "properties": {
                    "query": {"type": "string"},
                    "limit": {"type": "integer"},
                    "filter": {
                      "type": "object",
                      "properties": {
                        "tag": {"type": "string"}
                      }
                    }
                  },
                  "required": ["query"]
                }
                """);

        JSONObject compiled = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.OPENAI_FUNCTION, true);
        assertFalse(compiled.getBoolean("additionalProperties"));
        JSONArray req = compiled.getJSONArray("required");
        assertEquals(3, req.length());
        JSONObject limitSchema = compiled.getJSONObject("properties").getJSONObject("limit");
        JSONArray limitType = limitSchema.getJSONArray("type");
        assertEquals("integer", limitType.getString(0));
        assertEquals("null", limitType.getString(1));

        JSONObject filterSchema = compiled.getJSONObject("properties").getJSONObject("filter");
        assertFalse(filterSchema.getBoolean("additionalProperties"));
        assertEquals("tag", filterSchema.getJSONArray("required").getString(0));
    }

    @Test
    public void resolvesLocalRefsStripsMetaKeywordsAndGuardsCircularRefs() throws Exception {
        JSONObject raw = new JSONObject("""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "$id": "https://example.com/tool.json",
                  "$defs": {
                    "Tag": {
                      "type": "string",
                      "minLength": 1
                    },
                    "Node": {
                      "type": "object",
                      "properties": {
                        "name": {"type": "string"},
                        "child": {"$ref": "#/$defs/Node"}
                      }
                    }
                  },
                  "type": "object",
                  "properties": {
                    "tag": {"$ref": "#/$defs/Tag", "description": "Primary tag"},
                    "tree": {"$ref": "#/$defs/Node"},
                    "broken_enum": {"type": "string", "enum": []}
                  },
                  "required": ["tag", "ghost_field"]
                }
                """);

        JSONObject compiled = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.OPENAI_FUNCTION, false);
        assertFalse(compiled.has("$schema"));
        assertFalse(compiled.has("$id"));
        assertFalse(compiled.has("$defs"));

        JSONObject tag = compiled.getJSONObject("properties").getJSONObject("tag");
        assertEquals("string", tag.getString("type"));
        assertEquals("Primary tag", tag.getString("description"));
        assertFalse(tag.has("$ref"));

        // 循环引用安全降级，无 StackOverflowError
        JSONObject tree = compiled.getJSONObject("properties").getJSONObject("tree");
        assertEquals("object", tree.getString("type"));
        assertFalse(tree.getJSONObject("properties").getJSONObject("child").has("$ref"));

        // 空 enum 已剥离
        assertFalse(compiled.getJSONObject("properties").getJSONObject("broken_enum").has("enum"));

        // 幽灵 required 字段已剔除
        JSONArray required = compiled.getJSONArray("required");
        assertEquals(1, required.length());
        assertEquals("tag", required.getString(0));
    }

    @Test
    public void geminiDialectTranslatesTypesNullableConstAndStripsForbiddenFields() throws Exception {
        JSONObject raw = new JSONObject("""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "type": "object",
                  "properties": {
                    "deviceType": {"type": "string", "const": "hs_earbuds"},
                    "enabled": {"type": ["boolean", "null"], "description": "Switch state"},
                    "mode": {"type": "string", "enum": ["anc", "normal"], "format": "uri"},
                    "tags": {"type": "array", "items": {"type": "string"}}
                  },
                  "required": ["deviceType"],
                  "additionalProperties": false
                }
                """);

        JSONObject compiled = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.GEMINI_SCHEMA, false);
        assertEquals("OBJECT", compiled.getString("type"));
        assertFalse("Gemini proto rejects additionalProperties", compiled.has("additionalProperties"));
        assertFalse(compiled.has("$schema"));

        JSONObject props = compiled.getJSONObject("properties");
        JSONObject deviceType = props.getJSONObject("deviceType");
        assertEquals("STRING", deviceType.getString("type"));
        assertFalse("Gemini proto rejects const", deviceType.has("const"));
        assertEquals("hs_earbuds", deviceType.getJSONArray("enum").getString(0));

        JSONObject enabled = props.getJSONObject("enabled");
        assertEquals("BOOLEAN", enabled.getString("type"));
        assertTrue(enabled.getBoolean("nullable"));

        JSONObject mode = props.getJSONObject("mode");
        assertEquals("STRING", mode.getString("type"));
        assertFalse("Unsupported Gemini string format 'uri' must be stripped", mode.has("format"));

        JSONObject tags = props.getJSONObject("tags");
        assertEquals("ARRAY", tags.getString("type"));
        assertEquals("STRING", tags.getJSONObject("items").getString("type"));

        // 零参数工具对 Gemini 返回空对象，让编解码器省略 parameters
        JSONObject emptyTool = new JSONObject(
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");
        assertEquals(0, YoJsonSchema.compileToolParameters(emptyTool, YoSchemaDialect.GEMINI_SCHEMA, false).length());
    }

    @Test
    public void allWireCodecsCompileMcpStyleNonCanonicalSchemasSafely() throws Exception {
        JSONObject trickyMcpSchema = new JSONObject(LEGACY_FORGET_SCHEMA_WITH_TOP_ANYOF);

        // 1. OpenAI Chat Completions
        JSONObject chatBody = ChatCodec.encode(
                YoChatCompletionRequest.builder()
                        .model("gpt-4o")
                        .addUserMessage("hi")
                        .addTool(YoChatTool.function("forget_memory", "forget", trickyMcpSchema))
                        .build(),
                false);
        JSONObject chatParams = chatBody.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("function").getJSONObject("parameters");
        assertEquals("object", chatParams.getString("type"));
        assertFalse(chatParams.has("anyOf"));

        // 2. OpenAI Responses API
        JSONObject respBody = ResponsesCodec.encodeHttp(
                YoResponseRequest.builder()
                        .model("gpt-4.1")
                        .inputItems(List.of(YoResponseInput.message("user", "hi")))
                        .addTool(YoResponseTool.function("forget_memory", "forget", trickyMcpSchema))
                        .build(),
                false);
        JSONObject respParams = respBody.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("parameters");
        assertEquals("object", respParams.getString("type"));
        assertFalse(respParams.has("anyOf"));

        // 3. Anthropic Messages API
        JSONObject msgBody = MessagesCodec.encode(
                YoMessageRequest.builder()
                        .model("claude-sonnet-4-5")
                        .maxTokens(256)
                        .addMessage(YoMessageTurn.user("hi"))
                        .addTool(YoMessageTool.function("forget_memory", "forget", trickyMcpSchema))
                        .build(),
                false);
        JSONObject msgParams = msgBody.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("input_schema");
        assertEquals("object", msgParams.getString("type"));
        assertFalse(msgParams.has("anyOf"));

        // 4. Gemini GenerateContent + responseSchema
        JSONObject gemBody = GeminiCodec.encodeGenerateRequest(
                YoGeminiRequest.builder()
                        .model("gemini-2.5-pro")
                        .addContent(YoGeminiTurn.user("hi"))
                        .addTool(YoGeminiTool.function("forget_memory", "forget", trickyMcpSchema))
                        .responseSchema(YoGeminiResponseSchema.jsonSchema(new JSONObject(
                                "{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}},\"additionalProperties\":false}")))
                        .build());
        JSONObject gemParams = gemBody.getJSONArray("tools").getJSONObject(0)
                .getJSONArray("functionDeclarations").getJSONObject(0)
                .getJSONObject("parameters");
        assertEquals("OBJECT", gemParams.getString("type"));
        assertFalse(gemParams.has("additionalProperties"));
        assertFalse(gemParams.has("anyOf"));
        JSONObject gemRespSchema = gemBody.getJSONObject("generationConfig").getJSONObject("responseSchema");
        assertEquals("OBJECT", gemRespSchema.getString("type"));
        assertFalse(gemRespSchema.has("additionalProperties"));

        // 5. OpenAI TokenCount
        JSONObject tokenBody = TokenCodec.encodeOpenAi(
                YoTokenCountRequest.builder()
                        .model("gpt-4.1")
                        .inputText("hi")
                        .addTool(new JSONObject()
                                .put("type", "function")
                                .put("name", "forget_memory")
                                .put("parameters", trickyMcpSchema))
                        .build());
        JSONObject tokenParams = tokenBody.getJSONArray("tools").getJSONObject(0)
                .getJSONObject("parameters");
        assertEquals("object", tokenParams.getString("type"));
        assertFalse(tokenParams.has("anyOf"));

        // 6. Realtime Config Sanity (compile verified via realtime package tests as well)
        YoRealtimeConfig rtCfg = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .tools(List.of(YoRealtimeTool.function("forget_memory", "forget", trickyMcpSchema)))
                .build();
        assertEquals(1, rtCfg.tools().size());
    }
}
