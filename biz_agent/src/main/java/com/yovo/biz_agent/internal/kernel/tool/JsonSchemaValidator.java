package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolSchemaValidationError;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 纯 Java 21 JSON Schema Draft-7 核心子集校验器（零重型外部依赖，仅基于 {@code org.json}）：
 * <ul>
 *   <li>支持 {@code type}（含 {@code object/array/string/integer/number/boolean/null} 及联合类型数组）；</li>
 *   <li>支持 {@code required}、{@code properties}、{@code additionalProperties}（boolean 或子 Schema）；</li>
 *   <li>支持 {@code enum}、{@code minimum}/{@code maximum}、{@code exclusiveMinimum}/{@code exclusiveMaximum}；</li>
 *   <li>支持 {@code minLength}/{@code maxLength}（按 Unicode 码点计数）、{@code pattern}；</li>
 *   <li>支持 {@code items}（对象子 Schema 或元组数组）、{@code minItems}/{@code maxItems} 及任意深度递归嵌套；</li>
 *   <li>失败时返回字段级 {@link ToolSchemaValidationError} 列表，并可格式化为 LLM 可自纠正的结构化 JSON 错误。</li>
 * </ul>
 */
public final class JsonSchemaValidator {

    private static final Pattern STRICT_JSON_NUMBER =
            Pattern.compile("^-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?$");

    private JsonSchemaValidator() {
    }

    /** 校验结果。 */
    public record ValidationResult(
            boolean valid,
            @Nullable Object parsedValue,
            @NonNull List<ToolSchemaValidationError> errors) {

        public ValidationResult {
            errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
        }

        @NonNull
        public static ValidationResult ok(@Nullable Object parsedValue) {
            return new ValidationResult(true, parsedValue, List.of());
        }

        @NonNull
        public static ValidationResult failed(@NonNull List<ToolSchemaValidationError> errors) {
            return new ValidationResult(false, null, errors);
        }

        /**
         * 格式化为结构化 JSON 错误载荷，供模型定位字段级错误并自纠正重试。
         */
        @NonNull
        public String toSelfCorrectionJson(@NonNull String toolName) {
            Objects.requireNonNull(toolName, "toolName");
            JSONObject root = new JSONObject();
            JSONArray errArray = new JSONArray();
            try {
                for (ToolSchemaValidationError err : errors) {
                    JSONObject item = new JSONObject();
                    item.put("path", err.path());
                    item.put("expected", err.expected());
                    item.put("actual", err.actual());
                    item.put("message", err.message());
                    errArray.put(item);
                }
                root.put("ok", false);
                root.put("error", "SCHEMA_VALIDATION_ERROR");
                root.put("tool", toolName);
                root.put("message", "Arguments for tool '" + toolName
                        + "' failed JSON Schema validation (" + errors.size()
                        + " issue(s)). Fix the fields listed in validationErrors and retry.");
                root.put("validationErrors", errArray);
                return root.toString();
            } catch (JSONException ex) {
                return "{\"ok\":false,\"error\":\"SCHEMA_VALIDATION_ERROR\"}";
            }
        }
    }

    /**
     * 按给定 JSON Schema 校验工具原始参数 JSON。
     */
    @NonNull
    public static ValidationResult validate(
            @NonNull String schemaJson,
            @NonNull String rawArgumentsJson) {
        Objects.requireNonNull(schemaJson, "schemaJson");
        Objects.requireNonNull(rawArgumentsJson, "rawArgumentsJson");

        List<ToolSchemaValidationError> errors = new ArrayList<>();
        JSONObject schema;
        try {
            Object parsedSchema = parseStrictJson(schemaJson);
            if (!(parsedSchema instanceof JSONObject obj)) {
                errors.add(new ToolSchemaValidationError(
                        "$",
                        "JSON Schema object",
                        describeActual(parsedSchema),
                        "Tool schema must be a JSON object"));
                return ValidationResult.failed(errors);
            }
            schema = obj;
        } catch (JSONException ex) {
            errors.add(new ToolSchemaValidationError(
                    "$",
                    "valid JSON Schema object",
                    "malformed schema",
                    "Tool schema is not valid JSON: " + safeMessage(ex)));
            return ValidationResult.failed(errors);
        }

        Object value;
        try {
            value = parseStrictJson(rawArgumentsJson);
        } catch (JSONException ex) {
            errors.add(new ToolSchemaValidationError(
                    "$",
                    "valid JSON value",
                    truncatePreview(rawArgumentsJson),
                    "Invalid JSON syntax: " + safeMessage(ex)));
            return ValidationResult.failed(errors);
        }

        validateNode("$", schema, value, errors);
        return errors.isEmpty()
                ? ValidationResult.ok(value)
                : ValidationResult.failed(errors);
    }

    private static void validateNode(
            @NonNull String path,
            @NonNull JSONObject schema,
            @Nullable Object value,
            @NonNull List<ToolSchemaValidationError> errors) {
        boolean typeMatched = true;
        if (schema.has("type") && !schema.isNull("type")) {
            Object typeSpec = schema.opt("type");
            List<String> expectedTypes = extractExpectedTypes(typeSpec);
            if (!expectedTypes.isEmpty()) {
                typeMatched = matchesAnyType(value, expectedTypes);
                if (!typeMatched) {
                    String expectedStr = expectedTypes.size() == 1
                            ? expectedTypes.get(0)
                            : "one of " + expectedTypes;
                    errors.add(new ToolSchemaValidationError(
                            path,
                            expectedStr,
                            describeActual(value),
                            "Expected type " + expectedStr + " at " + path + ", got " + describeActual(value)));
                }
            }
        }

        if (!typeMatched) {
            return;
        }

        if (schema.has("enum") && !schema.isNull("enum")) {
            JSONArray enumValues = schema.optJSONArray("enum");
            if (enumValues != null && !matchesEnum(value, enumValues)) {
                String expectedEnum = "enum" + enumValues;
                errors.add(new ToolSchemaValidationError(
                        path,
                        expectedEnum,
                        describeActual(value),
                        "Value at " + path + " must be one of " + enumValues));
            }
        }

        if (value instanceof JSONObject obj) {
            validateObject(path, schema, obj, errors);
        } else if (value instanceof JSONArray arr) {
            validateArray(path, schema, arr, errors);
        } else if (value instanceof String str) {
            validateString(path, schema, str, errors);
        } else if (value instanceof Number num) {
            validateNumber(path, schema, num, errors);
        }
    }

    private static void validateObject(
            @NonNull String path,
            @NonNull JSONObject schema,
            @NonNull JSONObject obj,
            @NonNull List<ToolSchemaValidationError> errors) {
        JSONArray required = schema.optJSONArray("required");
        if (required != null) {
            for (int i = 0; i < required.length(); i++) {
                String reqKey = required.optString(i, null);
                if (reqKey != null && !obj.has(reqKey)) {
                    String fieldPath = path + "." + reqKey;
                    errors.add(new ToolSchemaValidationError(
                            fieldPath,
                            "required property",
                            "missing",
                            "Missing required property '" + reqKey + "' at " + path));
                }
            }
        }

        JSONObject properties = schema.optJSONObject("properties");
        Object additionalProperties = schema.has("additionalProperties")
                ? schema.opt("additionalProperties")
                : null;

        Iterator<String> objKeys = obj.keys();
        while (objKeys.hasNext()) {
            String key = objKeys.next();
            Object propVal = obj.opt(key);
            String fieldPath = path + "." + key;
            if (properties != null && properties.has(key)) {
                JSONObject propSchema = properties.optJSONObject(key);
                if (propSchema != null) {
                    validateNode(fieldPath, propSchema, propVal, errors);
                }
            } else if (Boolean.FALSE.equals(additionalProperties)) {
                errors.add(new ToolSchemaValidationError(
                        fieldPath,
                        "no additional properties allowed",
                        "unexpected property '" + key + "'",
                        "Additional property '" + key + "' is not allowed at " + path));
            } else if (additionalProperties instanceof JSONObject addSchema) {
                validateNode(fieldPath, addSchema, propVal, errors);
            }
        }
    }

    private static void validateArray(
            @NonNull String path,
            @NonNull JSONObject schema,
            @NonNull JSONArray arr,
            @NonNull List<ToolSchemaValidationError> errors) {
        int len = arr.length();
        if (schema.has("minItems") && !schema.isNull("minItems")) {
            BigDecimal minItems = toBigDecimalOrNull(schema.opt("minItems"));
            if (minItems != null && BigDecimal.valueOf(len).compareTo(minItems) < 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "array with at least " + minItems.toPlainString() + " item(s)",
                        "array(length=" + len + ")",
                        "Array at " + path + " has " + len + " item(s), minimum is " + minItems.toPlainString()));
            }
        }
        if (schema.has("maxItems") && !schema.isNull("maxItems")) {
            BigDecimal maxItems = toBigDecimalOrNull(schema.opt("maxItems"));
            if (maxItems != null && BigDecimal.valueOf(len).compareTo(maxItems) > 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "array with at most " + maxItems.toPlainString() + " item(s)",
                        "array(length=" + len + ")",
                        "Array at " + path + " has " + len + " item(s), maximum is " + maxItems.toPlainString()));
            }
        }

        if (schema.has("items") && !schema.isNull("items")) {
            Object itemsSpec = schema.opt("items");
            if (itemsSpec instanceof JSONObject itemSchema) {
                for (int i = 0; i < len; i++) {
                    validateNode(path + "[" + i + "]", itemSchema, arr.opt(i), errors);
                }
            } else if (itemsSpec instanceof JSONArray tupleSchemas) {
                int limit = Math.min(len, tupleSchemas.length());
                for (int i = 0; i < limit; i++) {
                    JSONObject itemSchema = tupleSchemas.optJSONObject(i);
                    if (itemSchema != null) {
                        validateNode(path + "[" + i + "]", itemSchema, arr.opt(i), errors);
                    }
                }
            }
        }
    }

    private static void validateString(
            @NonNull String path,
            @NonNull JSONObject schema,
            @NonNull String str,
            @NonNull List<ToolSchemaValidationError> errors) {
        int codePoints = str.codePointCount(0, str.length());
        if (schema.has("minLength") && !schema.isNull("minLength")) {
            BigDecimal minLen = toBigDecimalOrNull(schema.opt("minLength"));
            if (minLen != null && BigDecimal.valueOf(codePoints).compareTo(minLen) < 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "string with length >= " + minLen.toPlainString(),
                        "string(length=" + codePoints + ")",
                        "String at " + path + " is too short (length " + codePoints + " < " + minLen.toPlainString() + ")"));
            }
        }
        if (schema.has("maxLength") && !schema.isNull("maxLength")) {
            BigDecimal maxLen = toBigDecimalOrNull(schema.opt("maxLength"));
            if (maxLen != null && BigDecimal.valueOf(codePoints).compareTo(maxLen) > 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "string with length <= " + maxLen.toPlainString(),
                        "string(length=" + codePoints + ")",
                        "String at " + path + " is too long (length " + codePoints + " > " + maxLen.toPlainString() + ")"));
            }
        }
        if (schema.has("pattern") && !schema.isNull("pattern")) {
            Object patObj = schema.opt("pattern");
            if (patObj instanceof String patStr) {
                try {
                    if (!Pattern.compile(patStr).matcher(str).find()) {
                        errors.add(new ToolSchemaValidationError(
                                path,
                                "string matching /" + patStr + "/",
                                describeActual(str),
                                "String at " + path + " does not match pattern /" + patStr + "/"));
                    }
                } catch (PatternSyntaxException ignored) {
                    // 忽略非法正则 schema，避免误杀
                }
            }
        }
    }

    private static void validateNumber(
            @NonNull String path,
            @NonNull JSONObject schema,
            @NonNull Number num,
            @NonNull List<ToolSchemaValidationError> errors) {
        BigDecimal actual = toBigDecimalOrNull(num);
        if (actual == null) {
            errors.add(new ToolSchemaValidationError(
                    path,
                    "finite number",
                    String.valueOf(num),
                    "Number at " + path + " must be finite"));
            return;
        }
        if (schema.has("minimum") && !schema.isNull("minimum")) {
            BigDecimal min = toBigDecimalOrNull(schema.opt("minimum"));
            if (min != null && actual.compareTo(min) < 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "number >= " + min.toPlainString(),
                        actual.toPlainString(),
                        "Value " + actual.toPlainString() + " at " + path + " is less than minimum " + min.toPlainString()));
            }
        }
        if (schema.has("maximum") && !schema.isNull("maximum")) {
            BigDecimal max = toBigDecimalOrNull(schema.opt("maximum"));
            if (max != null && actual.compareTo(max) > 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "number <= " + max.toPlainString(),
                        actual.toPlainString(),
                        "Value " + actual.toPlainString() + " at " + path + " exceeds maximum " + max.toPlainString()));
            }
        }
        if (schema.has("exclusiveMinimum") && !schema.isNull("exclusiveMinimum")) {
            BigDecimal exMin = toBigDecimalOrNull(schema.opt("exclusiveMinimum"));
            if (exMin != null && actual.compareTo(exMin) <= 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "number > " + exMin.toPlainString(),
                        actual.toPlainString(),
                        "Value " + actual.toPlainString() + " at " + path + " must be > " + exMin.toPlainString()));
            }
        }
        if (schema.has("exclusiveMaximum") && !schema.isNull("exclusiveMaximum")) {
            BigDecimal exMax = toBigDecimalOrNull(schema.opt("exclusiveMaximum"));
            if (exMax != null && actual.compareTo(exMax) >= 0) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "number < " + exMax.toPlainString(),
                        actual.toPlainString(),
                        "Value " + actual.toPlainString() + " at " + path + " must be < " + exMax.toPlainString()));
            }
        }
    }

    @NonNull
    private static List<String> extractExpectedTypes(@Nullable Object typeSpec) {
        List<String> out = new ArrayList<>();
        if (typeSpec instanceof String single) {
            out.add(single);
        } else if (typeSpec instanceof JSONArray arr) {
            for (int i = 0; i < arr.length(); i++) {
                Object elem = arr.opt(i);
                if (elem instanceof String s) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static boolean matchesAnyType(@Nullable Object value, @NonNull List<String> expectedTypes) {
        for (String expected : expectedTypes) {
            if (matchesSingleType(value, expected)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesSingleType(@Nullable Object value, @NonNull String expected) {
        return switch (expected) {
            case "null" -> value == null || value == JSONObject.NULL;
            case "boolean" -> value instanceof Boolean;
            case "string" -> value instanceof String;
            case "object" -> value instanceof JSONObject;
            case "array" -> value instanceof JSONArray;
            case "number" -> value instanceof Number num && toBigDecimalOrNull(num) != null;
            case "integer" -> {
                if (!(value instanceof Number num)) {
                    yield false;
                }
                BigDecimal bd = toBigDecimalOrNull(num);
                yield bd != null && bd.stripTrailingZeros().scale() <= 0;
            }
            default -> true;
        };
    }

    private static boolean matchesEnum(@Nullable Object value, @NonNull JSONArray enumValues) {
        for (int i = 0; i < enumValues.length(); i++) {
            if (jsonEquals(value, enumValues.opt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean jsonEquals(@Nullable Object a, @Nullable Object b) {
        boolean aNull = a == null || a == JSONObject.NULL;
        boolean bNull = b == null || b == JSONObject.NULL;
        if (aNull || bNull) {
            return aNull && bNull;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            BigDecimal bda = toBigDecimalOrNull(na);
            BigDecimal bdb = toBigDecimalOrNull(nb);
            return bda != null && bdb != null && bda.compareTo(bdb) == 0;
        }
        if (a instanceof JSONObject oa && b instanceof JSONObject ob) {
            if (oa.length() != ob.length()) {
                return false;
            }
            Iterator<String> it = oa.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!ob.has(k) || !jsonEquals(oa.opt(k), ob.opt(k))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof JSONArray aa && b instanceof JSONArray ab) {
            if (aa.length() != ab.length()) {
                return false;
            }
            for (int i = 0; i < aa.length(); i++) {
                if (!jsonEquals(aa.opt(i), ab.opt(i))) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    @Nullable
    private static BigDecimal toBigDecimalOrNull(@Nullable Object obj) {
        if (!(obj instanceof Number num)) {
            return null;
        }
        if (num instanceof BigDecimal bd) {
            return bd;
        }
        if (num instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (num instanceof Byte || num instanceof Short || num instanceof Integer || num instanceof Long) {
            return BigDecimal.valueOf(num.longValue());
        }
        double d = num.doubleValue();
        if (!Double.isFinite(d)) {
            return null;
        }
        return BigDecimal.valueOf(d);
    }

    @Nullable
    private static Object parseStrictJson(@NonNull String raw) throws JSONException {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new JSONException("Empty JSON input");
        }
        char first = trimmed.charAt(0);
        if (first == '{') {
            JSONTokener tokener = new JSONTokener(trimmed);
            Object val = tokener.nextValue();
            if (!(val instanceof JSONObject)) {
                throw new JSONException("Expected JSON object");
            }
            if (tokener.nextClean() != 0) {
                throw new JSONException("Unexpected trailing characters after JSON object");
            }
            return val;
        }
        if (first == '[') {
            JSONTokener tokener = new JSONTokener(trimmed);
            Object val = tokener.nextValue();
            if (!(val instanceof JSONArray)) {
                throw new JSONException("Expected JSON array");
            }
            if (tokener.nextClean() != 0) {
                throw new JSONException("Unexpected trailing characters after JSON array");
            }
            return val;
        }
        if (first == '"') {
            JSONTokener tokener = new JSONTokener(trimmed);
            Object val = tokener.nextValue();
            if (!(val instanceof String)) {
                throw new JSONException("Expected JSON string");
            }
            if (tokener.nextClean() != 0) {
                throw new JSONException("Unexpected trailing characters after JSON string");
            }
            return val;
        }
        if ("true".equals(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equals(trimmed)) {
            return Boolean.FALSE;
        }
        if ("null".equals(trimmed)) {
            return JSONObject.NULL;
        }
        if (first == '-' || (first >= '0' && first <= '9')) {
            if (!STRICT_JSON_NUMBER.matcher(trimmed).matches()) {
                throw new JSONException("Malformed JSON number: " + truncatePreview(trimmed));
            }
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException ex) {
                throw new JSONException("Malformed JSON number: " + ex.getMessage());
            }
        }
        throw new JSONException("Unexpected token starting with '" + first + "'");
    }

    @NonNull
    private static String describeActual(@Nullable Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "null";
        }
        if (value instanceof Boolean) {
            return "boolean(" + value + ")";
        }
        if (value instanceof String s) {
            return "string(\"" + truncatePreview(s) + "\")";
        }
        if (value instanceof Number n) {
            BigDecimal bd = toBigDecimalOrNull(n);
            if (bd != null && bd.stripTrailingZeros().scale() <= 0) {
                return "integer(" + bd.toPlainString() + ")";
            }
            return "number(" + (bd != null ? bd.toPlainString() : n) + ")";
        }
        if (value instanceof JSONObject) {
            return "object";
        }
        if (value instanceof JSONArray arr) {
            return "array(length=" + arr.length() + ")";
        }
        return value.getClass().getSimpleName();
    }

    @NonNull
    private static String truncatePreview(@NonNull String text) {
        return text.length() <= 48 ? text : text.substring(0, 48) + "...";
    }

    @NonNull
    private static String safeMessage(@NonNull Throwable ex) {
        return ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
    }
}
