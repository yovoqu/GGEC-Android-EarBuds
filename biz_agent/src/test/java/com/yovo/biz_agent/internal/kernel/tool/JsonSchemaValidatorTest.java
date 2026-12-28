package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.tool.ToolSchemaValidationError;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

/**
 * 验证纯 Java Draft-7 JSON Schema 校验器的全场景约束与 LLM 自纠正 JSON 生成。
 */
public final class JsonSchemaValidatorTest {

    private static final String COMPLEX_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"required\":[\"action\",\"limit\",\"filter\"],"
            + "\"additionalProperties\":false,"
            + "\"properties\":{"
            + "  \"action\":{\"type\":\"string\",\"enum\":[\"list\",\"search\",\"archive\"]},"
            + "  \"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100},"
            + "  \"score\":{\"type\":\"number\",\"minimum\":0.0,\"maximum\":1.0},"
            + "  \"note\":{\"type\":[\"string\",\"null\"],\"minLength\":2,\"maxLength\":10},"
            + "  \"dryRun\":{\"type\":\"boolean\"},"
            + "  \"filter\":{"
            + "    \"type\":\"object\","
            + "    \"required\":[\"tags\"],"
            + "    \"additionalProperties\":false,"
            + "    \"properties\":{"
            + "      \"tags\":{"
            + "        \"type\":\"array\","
            + "        \"minItems\":1,"
            + "        \"maxItems\":3,"
            + "        \"items\":{\"type\":\"string\",\"minLength\":1}"
            + "      }"
            + "    }"
            + "  }"
            + "}"
            + "}";

    @Test
    public void acceptsValidComplexNestedPayloadIncludingUnionNullAndIntegralFloat() {
        String validArgs = "{"
                + "\"action\":\"search\","
                + "\"limit\":25,"
                + "\"score\":0.75,"
                + "\"note\":null,"
                + "\"dryRun\":true,"
                + "\"filter\":{\"tags\":[\"work\",\"urgent\"]}"
                + "}";

        JsonSchemaValidator.ValidationResult result =
                JsonSchemaValidator.validate(COMPLEX_SCHEMA, validArgs);

        assertTrue(result.valid());
        assertTrue(result.errors().isEmpty());

        String integralFloatLimit = "{"
                + "\"action\":\"list\","
                + "\"limit\":10.0,"
                + "\"note\":\"ok\","
                + "\"filter\":{\"tags\":[\"a\"]}"
                + "}";
        assertTrue(JsonSchemaValidator.validate(COMPLEX_SCHEMA, integralFloatLimit).valid());
    }

    @Test
    public void rejectsTypeMismatchesAndNonIntegralNumberForInteger() {
        String badTypes = "{"
                + "\"action\":\"search\","
                + "\"limit\":12.5,"
                + "\"score\":\"high\","
                + "\"note\":123,"
                + "\"dryRun\":\"yes\","
                + "\"filter\":{\"tags\":[\"ok\"]}"
                + "}";

        JsonSchemaValidator.ValidationResult result =
                JsonSchemaValidator.validate(COMPLEX_SCHEMA, badTypes);

        assertFalse(result.valid());
        assertTrue(hasErrorAt(result.errors(), "$.limit"));
        assertTrue(hasErrorAt(result.errors(), "$.score"));
        assertTrue(hasErrorAt(result.errors(), "$.note"));
        assertTrue(hasErrorAt(result.errors(), "$.dryRun"));
    }

    @Test
    public void rejectsMissingRequiredEnumOutOfRangeAndLengthViolations() throws Exception {
        String badArgs = "{"
                + "\"action\":\"delete_all\","
                + "\"limit\":200,"
                + "\"note\":\"a\","
                + "\"filter\":{\"tags\":[]}"
                + "}";

        JsonSchemaValidator.ValidationResult result =
                JsonSchemaValidator.validate(COMPLEX_SCHEMA, badArgs);

        assertFalse(result.valid());
        assertTrue(hasErrorAt(result.errors(), "$.action"));
        assertTrue(hasErrorAt(result.errors(), "$.limit"));
        assertTrue(hasErrorAt(result.errors(), "$.note"));
        assertTrue(hasErrorAt(result.errors(), "$.filter.tags"));

        // 缺少必填字段 filter 与 action
        JsonSchemaValidator.ValidationResult missingReq =
                JsonSchemaValidator.validate(COMPLEX_SCHEMA, "{\"limit\":5}");
        assertFalse(missingReq.valid());
        assertTrue(hasErrorAt(missingReq.errors(), "$.action"));
        assertTrue(hasErrorAt(missingReq.errors(), "$.filter"));

        // 验证自纠正 JSON 结构
        String selfFixJson = missingReq.toSelfCorrectionJson("query_notes");
        JSONObject parsed = new JSONObject(selfFixJson);
        assertFalse(parsed.getBoolean("ok"));
        assertEquals("SCHEMA_VALIDATION_ERROR", parsed.getString("error"));
        assertEquals("query_notes", parsed.getString("tool"));
        JSONArray errs = parsed.getJSONArray("validationErrors");
        assertTrue(errs.length() >= 2);
    }

    @Test
    public void rejectsAdditionalPropertiesFalseAndNestedArrayItemErrors() {
        String argsWithExtrasAndBadNestedItem = "{"
                + "\"action\":\"archive\","
                + "\"limit\":10,"
                + "\"unexpectedField\":true,"
                + "\"filter\":{\"tags\":[\"good\",\"\",42],\"extraNested\":1}"
                + "}";

        JsonSchemaValidator.ValidationResult result =
                JsonSchemaValidator.validate(COMPLEX_SCHEMA, argsWithExtrasAndBadNestedItem);

        assertFalse(result.valid());
        assertTrue(hasErrorAt(result.errors(), "$.unexpectedField"));
        assertTrue(hasErrorAt(result.errors(), "$.filter.extraNested"));
        assertTrue(hasErrorAt(result.errors(), "$.filter.tags[1]"));
        assertTrue(hasErrorAt(result.errors(), "$.filter.tags[2]"));
    }

    @Test
    public void supportsAdditionalPropertiesSubSchemaAndRejectsMalformedJson() {
        String mapSchema = "{"
                + "\"type\":\"object\","
                + "\"additionalProperties\":{\"type\":\"integer\",\"minimum\":0}"
                + "}";

        assertTrue(JsonSchemaValidator.validate(mapSchema, "{\"a\":1,\"b\":2}").valid());
        JsonSchemaValidator.ValidationResult badMap =
                JsonSchemaValidator.validate(mapSchema, "{\"a\":-3,\"b\":\"text\"}");
        assertFalse(badMap.valid());
        assertTrue(hasErrorAt(badMap.errors(), "$.a"));
        assertTrue(hasErrorAt(badMap.errors(), "$.b"));

        // 非法语法 / 空串 / 尾随垃圾字符
        assertFalse(JsonSchemaValidator.validate(mapSchema, "").valid());
        assertFalse(JsonSchemaValidator.validate(mapSchema, "{broken").valid());
        assertFalse(JsonSchemaValidator.validate(mapSchema, "{\"a\":1} trailing").valid());
    }

    private static boolean hasErrorAt(List<ToolSchemaValidationError> errors, String path) {
        for (ToolSchemaValidationError err : errors) {
            if (path.equals(err.path())) {
                return true;
            }
        }
        return false;
    }
}
