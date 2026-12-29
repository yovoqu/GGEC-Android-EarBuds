package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolSchemaValidationError;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 纯 Java 21 JSON Schema Draft-7 核心子集校验器（内置严格 RFC 8259 递归下降解析器，仅依赖 {@code org.json} 数据容器）：
 * <ul>
 *   <li>严格拒绝非标 JSON（无引号键名、单引号字符串、尾随逗号、注释、十六进制/前导零数字、控制字符、超深嵌套）；</li>
 *   <li>支持 {@code type}（含 {@code object/array/string/integer/number/boolean/null} 及联合类型数组，未知类型严格判定失败）；</li>
 *   <li>支持 {@code required}（严格忽略非字符串条目）、{@code properties}、{@code additionalProperties}（boolean 或子 Schema）；</li>
 *   <li>支持 {@code const}、{@code enum}、{@code allOf}、{@code anyOf}、{@code oneOf}；</li>
 *   <li>支持 {@code minimum}/{@code maximum}、{@code exclusiveMinimum}/{@code exclusiveMaximum}；</li>
 *   <li>支持 {@code minLength}/{@code maxLength}（按 Unicode 码点计数）、{@code pattern}（有界 LRU 正则缓存 + 长度与灾难回溯防护）；</li>
 *   <li>支持 {@code items}（对象子 Schema 或元组数组）、{@code minItems}/{@code maxItems} 及任意深度递归嵌套；</li>
 *   <li>失败时返回字段级 {@link ToolSchemaValidationError} 列表，并可格式化为 LLM 可自纠正的结构化 JSON 错误。</li>
 * </ul>
 */
public final class JsonSchemaValidator {

    private static final int MAX_JSON_DEPTH = 128;
    private static final int MAX_PATTERN_LENGTH = 256;
    private static final int MAX_PATTERN_INPUT_CHARS = 8_192;
    private static final int MAX_PATTERN_CACHE_ENTRIES = 128;

    private static final Set<String> KNOWN_TYPES = Set.of(
            "null", "boolean", "string", "object", "array", "number", "integer");

    private static final Pattern NESTED_QUANTIFIER_GUARD =
            Pattern.compile("\\((?:[^()\\\\]|\\\\.)*[+*](?:[^()\\\\]|\\\\.)*\\)[+*?{]");

    private static final Map<String, Pattern> PATTERN_CACHE =
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Pattern> eldest) {
                    return size() > MAX_PATTERN_CACHE_ENTRIES;
                }
            };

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
        if (schema.has("type") && !schema.isNull("type")) {
            Object typeSpec = schema.opt("type");
            List<String> expectedTypes = extractExpectedTypes(typeSpec);
            if (expectedTypes.isEmpty()) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "valid JSON Schema type",
                        describeActual(typeSpec),
                        "Invalid 'type' declaration in schema at " + path));
                return;
            }
            for (String t : expectedTypes) {
                if (!KNOWN_TYPES.contains(t)) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "known JSON Schema type " + KNOWN_TYPES,
                            "unknown type '" + t + "'",
                            "Unknown JSON Schema type '" + t + "' at " + path));
                    return;
                }
            }
            if (!matchesAnyType(value, expectedTypes)) {
                String expectedStr = expectedTypes.size() == 1
                        ? expectedTypes.get(0)
                        : "one of " + expectedTypes;
                errors.add(new ToolSchemaValidationError(
                        path,
                        expectedStr,
                        describeActual(value),
                        "Expected type " + expectedStr + " at " + path + ", got " + describeActual(value)));
                return;
            }
        }

        if (schema.has("const")) {
            Object expectedConst = schema.opt("const");
            if (!jsonEquals(value, expectedConst)) {
                errors.add(new ToolSchemaValidationError(
                        path,
                        "const " + describeActual(expectedConst),
                        describeActual(value),
                        "Value at " + path + " must equal constant " + describeActual(expectedConst)));
            }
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

        if (schema.has("allOf") && !schema.isNull("allOf")) {
            JSONArray allOf = schema.optJSONArray("allOf");
            if (allOf != null) {
                for (int i = 0; i < allOf.length(); i++) {
                    JSONObject sub = allOf.optJSONObject(i);
                    if (sub != null) {
                        validateNode(path, sub, value, errors);
                    }
                }
            }
        }

        if (schema.has("anyOf") && !schema.isNull("anyOf")) {
            JSONArray anyOf = schema.optJSONArray("anyOf");
            if (anyOf != null) {
                int matches = countMatchingSubschemas(value, anyOf, path);
                if (matches == 0) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "at least one matching anyOf schema",
                            describeActual(value),
                            "Value at " + path + " did not match any schema in anyOf"));
                }
            }
        }

        if (schema.has("oneOf") && !schema.isNull("oneOf")) {
            JSONArray oneOf = schema.optJSONArray("oneOf");
            if (oneOf != null) {
                int matches = countMatchingSubschemas(value, oneOf, path);
                if (matches != 1) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "exactly one matching oneOf schema",
                            "matched " + matches + " schema(s)",
                            "Value at " + path + " must match exactly one schema in oneOf (matched " + matches + ")"));
                }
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

    private static int countMatchingSubschemas(
            @Nullable Object value,
            @NonNull JSONArray subschemas,
            @NonNull String path) {
        int matches = 0;
        for (int i = 0; i < subschemas.length(); i++) {
            JSONObject sub = subschemas.optJSONObject(i);
            if (sub == null) {
                continue;
            }
            List<ToolSchemaValidationError> probeErrors = new ArrayList<>();
            validateNode(path, sub, value, probeErrors);
            if (probeErrors.isEmpty()) {
                matches++;
            }
        }
        return matches;
    }

    private static void validateObject(
            @NonNull String path,
            @NonNull JSONObject schema,
            @NonNull JSONObject obj,
            @NonNull List<ToolSchemaValidationError> errors) {
        JSONArray required = schema.optJSONArray("required");
        if (required != null) {
            for (int i = 0; i < required.length(); i++) {
                Object elem = required.opt(i);
                if (!(elem instanceof String reqKey)) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "string entries in required",
                            describeActual(elem),
                            "Invalid non-string entry in 'required' at " + path));
                    continue;
                }
                if (!obj.has(reqKey)) {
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
                if (patStr.length() > MAX_PATTERN_LENGTH) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "safe regex pattern (length <= " + MAX_PATTERN_LENGTH + ")",
                            "pattern(length=" + patStr.length() + ")",
                            "Schema pattern at " + path + " exceeds maximum allowed length"));
                    return;
                }
                if (NESTED_QUANTIFIER_GUARD.matcher(patStr).find()) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "non-backtracking regex pattern",
                            "unsafe nested quantifier",
                            "Schema pattern at " + path + " rejected due to catastrophic backtracking risk"));
                    return;
                }
                if (str.length() > MAX_PATTERN_INPUT_CHARS) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "string with length <= " + MAX_PATTERN_INPUT_CHARS + " for regex matching",
                            "string(length=" + str.length() + ")",
                            "String at " + path + " exceeds safe length for regex validation"));
                    return;
                }
                Pattern compiled = getOrCompilePattern(patStr);
                if (compiled == null) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "valid regex pattern",
                            "invalid pattern",
                            "Schema pattern at " + path + " is not a valid regular expression"));
                    return;
                }
                if (!compiled.matcher(str).find()) {
                    errors.add(new ToolSchemaValidationError(
                            path,
                            "string matching /" + patStr + "/",
                            describeActual(str),
                            "String at " + path + " does not match pattern /" + patStr + "/"));
                }
            }
        }
    }

    @Nullable
    private static Pattern getOrCompilePattern(@NonNull String patternStr) {
        synchronized (PATTERN_CACHE) {
            Pattern cached = PATTERN_CACHE.get(patternStr);
            if (cached != null) {
                return cached;
            }
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(patternStr);
        } catch (PatternSyntaxException ex) {
            return null;
        }
        synchronized (PATTERN_CACHE) {
            PATTERN_CACHE.put(patternStr, compiled);
        }
        return compiled;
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
                } else {
                    return List.of();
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
            default -> false;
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

    @NonNull
    private static Object parseStrictJson(@NonNull String raw) throws JSONException {
        return new StrictJsonParser(raw).parse();
    }

    /**
     * 严格 RFC 8259 递归下降 JSON 解析器：零宽松容错。
     */
    private static final class StrictJsonParser {
        private final String src;
        private final int len;
        private int pos;

        StrictJsonParser(@NonNull String src) {
            this.src = src;
            this.len = src.length();
        }

        @NonNull
        Object parse() throws JSONException {
            skipWhitespace();
            if (pos >= len) {
                throw error("Empty JSON input");
            }
            Object value = parseValue(0);
            skipWhitespace();
            if (pos != len) {
                throw error("Unexpected trailing character '" + src.charAt(pos) + "' at index " + pos);
            }
            return value;
        }

        @NonNull
        private Object parseValue(int depth) throws JSONException {
            if (depth > MAX_JSON_DEPTH) {
                throw error("JSON nesting depth exceeds limit of " + MAX_JSON_DEPTH);
            }
            skipWhitespace();
            if (pos >= len) {
                throw error("Unexpected end of JSON input");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", JSONObject.NULL);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw error("Unexpected character '" + c + "' at index " + pos);
                }
            };
        }

        @NonNull
        private JSONObject parseObject(int depth) throws JSONException {
            expect('{');
            JSONObject obj = new JSONObject();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return obj;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw error("Expected double-quoted object key at index " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                obj.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    skipWhitespace();
                    if (peek('}')) {
                        throw error("Trailing comma in JSON object at index " + pos);
                    }
                } else if (peek('}')) {
                    pos++;
                    return obj;
                } else {
                    throw error("Expected ',' or '}' in JSON object at index " + pos);
                }
            }
        }

        @NonNull
        private JSONArray parseArray(int depth) throws JSONException {
            expect('[');
            JSONArray arr = new JSONArray();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return arr;
            }
            while (true) {
                Object value = parseValue(depth);
                arr.put(value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    skipWhitespace();
                    if (peek(']')) {
                        throw error("Trailing comma in JSON array at index " + pos);
                    }
                } else if (peek(']')) {
                    pos++;
                    return arr;
                } else {
                    throw error("Expected ',' or ']' in JSON array at index " + pos);
                }
            }
        }

        @NonNull
        private String parseString() throws JSONException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw error("Unescaped control character in JSON string at index " + (pos - 1));
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw error("Unterminated escape sequence in JSON string");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> sb.append(parseUnicodeEscape());
                        default -> throw error("Invalid escape sequence '\\" + esc + "' at index " + (pos - 1));
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error("Unterminated JSON string");
        }

        private char parseUnicodeEscape() throws JSONException {
            if (pos + 4 > len) {
                throw error("Incomplete unicode escape at index " + pos);
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int d = Character.digit(src.charAt(pos++), 16);
                if (d < 0) {
                    throw error("Invalid hex digit in unicode escape at index " + (pos - 1));
                }
                code = (code << 4) | d;
            }
            return (char) code;
        }

        @NonNull
        private BigDecimal parseNumber() throws JSONException {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= len) {
                throw error("Incomplete JSON number at index " + start);
            }
            char firstDigit = src.charAt(pos);
            if (firstDigit == '0') {
                pos++;
                if (pos < len) {
                    char next = src.charAt(pos);
                    if ((next >= '0' && next <= '9') || next == 'x' || next == 'X') {
                        throw error("Leading zero or hex literal not allowed in JSON number at index " + start);
                    }
                }
            } else if (firstDigit >= '1' && firstDigit <= '9') {
                pos++;
                while (pos < len && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            } else {
                throw error("Invalid JSON number at index " + start);
            }

            if (peek('.')) {
                pos++;
                if (pos >= len || !isAsciiDigit(src.charAt(pos))) {
                    throw error("Expected digit after decimal point at index " + pos);
                }
                while (pos < len && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }

            if (peek('e') || peek('E')) {
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= len || !isAsciiDigit(src.charAt(pos))) {
                    throw error("Expected digit in exponent at index " + pos);
                }
                while (pos < len && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }

            String token = src.substring(start, pos);
            try {
                return new BigDecimal(token);
            } catch (NumberFormatException ex) {
                throw error("Malformed JSON number '" + token + "': " + ex.getMessage());
            }
        }

        @NonNull
        private Object parseLiteral(@NonNull String literal, @NonNull Object value) throws JSONException {
            if (src.startsWith(literal, pos)) {
                pos += literal.length();
                return value;
            }
            throw error("Invalid literal at index " + pos);
        }

        private void skipWhitespace() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < len && src.charAt(pos) == expected;
        }

        private void expect(char expected) throws JSONException {
            if (pos >= len || src.charAt(pos) != expected) {
                throw error("Expected '" + expected + "' at index " + pos);
            }
            pos++;
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        @NonNull
        private JSONException error(@NonNull String message) {
            return new JSONException(message);
        }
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
