package com.yovo.lib_ai.schema;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 跨厂商协议统一的 JSON Schema 线缆编译器（纯函数、无副作用、带循环引用与递归深度防护）。
 *
 * <p>核心编译管线：
 * <ol>
 *   <li>局部 {@code $ref}（{@code #/$defs/...} / {@code #/definitions/...}）内联展开与元关键字剥离；</li>
 *   <li>通用节点规范化（剔除空 {@code enum}、过滤无效 {@code required} 条目）；</li>
 *   <li>顶层 {@code object} 契约归约（将顶层 {@code allOf}/{@code anyOf}/{@code oneOf} 结构保真合并并把
 *       分支约束降级至 {@code description}，消除顶层 {@code enum}/{@code const}/{@code not}）；</li>
 *   <li>方言编译：OpenAI strict 闭环变换、Anthropic 最小兼容变换、Gemini Proto 白名单与类型大写变换。</li>
 * </ol></p>
 */
public final class YoJsonSchema {

    private static final int MAX_DEPTH = 32;

    /** 顶层严格禁止出现在 OpenAI / Anthropic 工具函数 Schema 中的关键字。 */
    private static final Set<String> FORBIDDEN_TOP_LEVEL_KEYS = Set.of(
            "oneOf", "anyOf", "allOf", "enum", "const", "not");

    /** 仅用于文档/元信息的 JSON Schema 关键字，所有模型线缆协议均无需发送。 */
    private static final Set<String> META_KEYWORDS = Set.of(
            "$schema", "$id", "id", "$defs", "definitions", "$comment",
            "$vocabulary", "$dynamicRef", "$dynamicAnchor", "$anchor");

    /** Google Gemini v1beta Protobuf {@code Schema} 白名单字段。 */
    private static final Set<String> GEMINI_ALLOWED_KEYS = Set.of(
            "type", "format", "title", "description", "nullable", "enum",
            "maxItems", "minItems", "properties", "required",
            "minProperties", "maxProperties", "minimum", "maximum",
            "minLength", "maxLength", "pattern", "example",
            "anyOf", "propertyOrdering", "default", "items");

    private static final Set<String> GEMINI_STRING_FORMATS = Set.of("enum", "date-time");
    private static final Set<String> GEMINI_NUMBER_FORMATS = Set.of("float", "double");
    private static final Set<String> GEMINI_INTEGER_FORMATS = Set.of("int32", "int64");

    private YoJsonSchema() {
    }

    /**
     * 编译工具函数入参 Schema（非 strict 默认模式）。
     */
    @NonNull
    public static JSONObject compileToolParameters(
            @Nullable JSONObject rawSchema,
            @NonNull YoSchemaDialect dialect) {
        return compileToolParameters(rawSchema, dialect, false);
    }

    /**
     * 编译工具函数入参 Schema。
     *
     * <p>对于 {@link YoSchemaDialect#GEMINI_SCHEMA}，若入参表示无参数函数（空对象或无任何 {@code properties}），
     * 返回空 {@link JSONObject} 以便协议编码器省略 {@code parameters} 字段，避免 Gemini 服务端拒绝空
     * {@code OBJECT} 的 {@code properties}。</p>
     */
    @NonNull
    public static JSONObject compileToolParameters(
            @Nullable JSONObject rawSchema,
            @NonNull YoSchemaDialect dialect,
            boolean strict) {
        Objects.requireNonNull(dialect, "dialect");
        if (dialect == YoSchemaDialect.GEMINI_SCHEMA) {
            if (rawSchema == null || rawSchema.length() == 0) {
                return new JSONObject();
            }
            JSONObject compiled = compileInternal(rawSchema, dialect, false, true);
            JSONObject props = compiled.optJSONObject("properties");
            if ("OBJECT".equals(compiled.optString("type", ""))
                    && (props == null || props.length() == 0)) {
                return new JSONObject();
            }
            return compiled;
        }
        return compileInternal(rawSchema, dialect, strict, true);
    }

    /**
     * 编译结构化输出 Schema（Chat {@code response_format} / Responses {@code text.format} /
     * Anthropic {@code output_config} / Gemini {@code responseSchema}）。
     */
    @NonNull
    public static JSONObject compileStructuredOutput(
            @Nullable JSONObject rawSchema,
            @NonNull YoSchemaDialect dialect,
            boolean strict) {
        Objects.requireNonNull(dialect, "dialect");
        return compileInternal(rawSchema, dialect, strict, false);
    }

    /**
     * 通用编译入口，等价于按方言默认角色编译。
     */
    @NonNull
    public static JSONObject compile(
            @Nullable JSONObject rawSchema,
            @NonNull YoSchemaDialect dialect,
            boolean strict) {
        Objects.requireNonNull(dialect, "dialect");
        boolean isTool = dialect == YoSchemaDialect.OPENAI_FUNCTION
                || dialect == YoSchemaDialect.ANTHROPIC_TOOL;
        return compileInternal(rawSchema, dialect, strict, isTool);
    }

    /**
     * 静态诊断工具入参 Schema 是否符合跨厂商公共交集规范（Canonical Tool Input Schema）。
     *
     * @return 空列表表示完全合规，否则返回人类可读的违规说明列表
     */
    @NonNull
    public static List<String> findCanonicalToolViolations(@Nullable JSONObject schema) {
        List<String> violations = new ArrayList<>();
        if (schema == null) {
            violations.add("Root schema must be a non-null JSON object");
            return violations;
        }
        String type = schema.optString("type", "");
        if (!"object".equalsIgnoreCase(type)) {
            violations.add("Root schema must declare \"type\": \"object\" (actual: "
                    + (type.isEmpty() ? "<missing>" : type) + ")");
        }
        for (String forbidden : FORBIDDEN_TOP_LEVEL_KEYS) {
            if (schema.has(forbidden) && !schema.isNull(forbidden)) {
                violations.add("Root schema must not contain '" + forbidden + "' at top level");
            }
        }
        collectRecursiveViolations(schema, "$", violations, 0);
        return List.copyOf(violations);
    }

    // ------------------------------------------------------------------ Pipeline

    @NonNull
    private static JSONObject compileInternal(
            @Nullable JSONObject rawSchema,
            @NonNull YoSchemaDialect dialect,
            boolean strict,
            boolean isToolParameters) {
        try {
            if (rawSchema == null || rawSchema.length() == 0) {
                return emptyObjectSchema(dialect, strict);
            }

            // Pass 1: 深拷贝 + 局部 $ref 展开 + 剥离元关键字
            JSONObject rootCopy = deepCopyObject(rawSchema);
            JSONObject resolved = resolveRefsAndStripMeta(rootCopy, rootCopy, new HashSet<>(), 0);

            // Pass 2: 通用节点规范化（空 enum、required 清洗、递归子 schema）
            JSONObject normalized = normalizeNode(resolved, 0);

            // Pass 3: 顶层 Object 契约归约（所有工具入参 + OpenAI/Anthropic 结构化输出）
            boolean requireTopLevelObject = isToolParameters
                    || dialect == YoSchemaDialect.OPENAI_FUNCTION
                    || dialect == YoSchemaDialect.OPENAI_STRUCTURED_OUTPUT
                    || dialect == YoSchemaDialect.ANTHROPIC_TOOL
                    || dialect == YoSchemaDialect.ANTHROPIC_STRUCTURED_OUTPUT;
            if (requireTopLevelObject) {
                normalized = ensureTopLevelObjectContract(normalized);
            }

            // Pass 4: 方言编译
            return switch (dialect) {
                case OPENAI_FUNCTION, OPENAI_STRUCTURED_OUTPUT ->
                        strict ? applyOpenAiStrictClosure(normalized, 0) : normalized;
                case ANTHROPIC_TOOL, ANTHROPIC_STRUCTURED_OUTPUT -> normalized;
                case GEMINI_SCHEMA -> compileGeminiNode(normalized, true, 0);
            };
        } catch (JSONException ex) {
            throw new IllegalArgumentException("Failed to compile JSON schema for " + dialect, ex);
        }
    }

    @NonNull
    private static JSONObject emptyObjectSchema(
            @NonNull YoSchemaDialect dialect,
            boolean strict) throws JSONException {
        if (dialect == YoSchemaDialect.GEMINI_SCHEMA) {
            return new JSONObject().put("type", "OBJECT");
        }
        JSONObject obj = new JSONObject()
                .put("type", "object")
                .put("properties", new JSONObject());
        if (strict && (dialect == YoSchemaDialect.OPENAI_FUNCTION
                || dialect == YoSchemaDialect.OPENAI_STRUCTURED_OUTPUT)) {
            obj.put("additionalProperties", false);
            obj.put("required", new JSONArray());
        }
        return obj;
    }

    // ------------------------------------------------------------------ Pass 1: $ref & Meta

    @NonNull
    private static JSONObject resolveRefsAndStripMeta(
            @NonNull JSONObject node,
            @NonNull JSONObject documentRoot,
            @NonNull Set<String> activeRefs,
            int depth) throws JSONException {
        if (depth > MAX_DEPTH) {
            JSONObject fallback = new JSONObject().put("type", "object");
            copyDescriptionIfPresent(node, fallback);
            return fallback;
        }

        JSONObject working = node;
        if (working.has("$ref") && working.opt("$ref") instanceof String ref && !ref.isBlank()) {
            JSONObject expanded = null;
            if (!activeRefs.contains(ref)) {
                JSONObject target = lookupLocalRef(documentRoot, ref);
                if (target != null) {
                    activeRefs.add(ref);
                    try {
                        expanded = resolveRefsAndStripMeta(
                                deepCopyObject(target), documentRoot, activeRefs, depth + 1);
                    } finally {
                        activeRefs.remove(ref);
                    }
                }
            }
            JSONObject merged = expanded != null ? expanded : new JSONObject().put("type", "object");
            Iterator<String> keys = working.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if ("$ref".equals(key) || META_KEYWORDS.contains(key)) {
                    continue;
                }
                merged.put(key, resolveAny(working.get(key), documentRoot, activeRefs, depth + 1));
            }
            return merged;
        }

        JSONObject out = new JSONObject();
        Iterator<String> keys = working.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (META_KEYWORDS.contains(key)) {
                continue;
            }
            Object val = working.get(key);
            if ("properties".equals(key) && val instanceof JSONObject props) {
                JSONObject resolvedProps = new JSONObject();
                Iterator<String> propNames = props.keys();
                while (propNames.hasNext()) {
                    String propName = propNames.next();
                    Object propVal = props.get(propName);
                    if (propVal instanceof JSONObject propObj) {
                        resolvedProps.put(propName,
                                resolveRefsAndStripMeta(propObj, documentRoot, activeRefs, depth + 1));
                    }
                }
                out.put(key, resolvedProps);
            } else {
                out.put(key, resolveAny(val, documentRoot, activeRefs, depth + 1));
            }
        }
        return out;
    }

    @NonNull
    private static Object resolveAny(
            @NonNull Object val,
            @NonNull JSONObject documentRoot,
            @NonNull Set<String> activeRefs,
            int depth) throws JSONException {
        if (val instanceof JSONObject obj) {
            return resolveRefsAndStripMeta(obj, documentRoot, activeRefs, depth);
        }
        if (val instanceof JSONArray arr) {
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                out.put(resolveAny(arr.get(i), documentRoot, activeRefs, depth));
            }
            return out;
        }
        return val;
    }

    @Nullable
    private static JSONObject lookupLocalRef(@NonNull JSONObject root, @NonNull String ref) {
        if (!ref.startsWith("#/")) {
            return null;
        }
        String[] parts = ref.substring(2).split("/");
        Object current = root;
        for (String rawSegment : parts) {
            String segment = rawSegment.replace("~1", "/").replace("~0", "~");
            if (current instanceof JSONObject obj) {
                current = obj.opt(segment);
            } else {
                return null;
            }
            if (current == null) {
                return null;
            }
        }
        return current instanceof JSONObject obj ? obj : null;
    }

    // ------------------------------------------------------------------ Pass 2: Normalize

    @NonNull
    private static JSONObject normalizeNode(@NonNull JSONObject node, int depth) throws JSONException {
        if (depth > MAX_DEPTH) {
            return new JSONObject().put("type", "object");
        }
        JSONObject out = new JSONObject();
        Iterator<String> keys = node.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object val = node.get(key);
            if ("enum".equals(key)) {
                if (val instanceof JSONArray arr && arr.length() > 0) {
                    out.put(key, deepCopyArray(arr));
                }
                continue;
            }
            if ("properties".equals(key) && val instanceof JSONObject props) {
                JSONObject cleanProps = new JSONObject();
                Iterator<String> propNames = props.keys();
                while (propNames.hasNext()) {
                    String propName = propNames.next();
                    JSONObject propObj = props.optJSONObject(propName);
                    if (propObj != null) {
                        cleanProps.put(propName, normalizeNode(propObj, depth + 1));
                    }
                }
                out.put(key, cleanProps);
                continue;
            }
            if (("items".equals(key) || "additionalProperties".equals(key)) && val instanceof JSONObject sub) {
                out.put(key, normalizeNode(sub, depth + 1));
                continue;
            }
            if ("items".equals(key) && val instanceof JSONArray tupleItems) {
                JSONArray cleanItems = new JSONArray();
                for (int i = 0; i < tupleItems.length(); i++) {
                    JSONObject itemObj = tupleItems.optJSONObject(i);
                    if (itemObj != null) {
                        cleanItems.put(normalizeNode(itemObj, depth + 1));
                    }
                }
                if (cleanItems.length() > 0) {
                    out.put(key, cleanItems);
                }
                continue;
            }
            if (("anyOf".equals(key) || "oneOf".equals(key) || "allOf".equals(key))
                    && val instanceof JSONArray branches) {
                JSONArray cleanBranches = new JSONArray();
                for (int i = 0; i < branches.length(); i++) {
                    JSONObject branch = branches.optJSONObject(i);
                    if (branch != null) {
                        cleanBranches.put(normalizeNode(branch, depth + 1));
                    }
                }
                if (cleanBranches.length() > 0) {
                    out.put(key, cleanBranches);
                }
                continue;
            }
            if ("required".equals(key) && val instanceof JSONArray reqArr) {
                // 延迟到 properties 全部收集完后再过滤
                out.put(key, reqArr);
                continue;
            }
            out.put(key, deepCopyValue(val));
        }

        // 清洗 required：去重 + 非字符串过滤 + 若存在 properties 则剔除幽灵键
        if (out.has("required")) {
            JSONArray rawReq = out.optJSONArray("required");
            JSONObject props = out.optJSONObject("properties");
            LinkedHashSet<String> validReq = new LinkedHashSet<>();
            if (rawReq != null) {
                for (int i = 0; i < rawReq.length(); i++) {
                    Object item = rawReq.opt(i);
                    if (item instanceof String s && !s.isBlank()) {
                        if (props == null || props.has(s)) {
                            validReq.add(s);
                        }
                    }
                }
            }
            if (validReq.isEmpty()) {
                out.remove("required");
            } else {
                JSONArray cleanReq = new JSONArray();
                for (String req : validReq) {
                    cleanReq.put(req);
                }
                out.put("required", cleanReq);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Pass 3: Top-Level Object

    @NonNull
    private static JSONObject ensureTopLevelObjectContract(@NonNull JSONObject root) throws JSONException {
        JSONObject out = deepCopyObject(root);

        // 1. 合并顶层 allOf
        if (out.has("allOf")) {
            JSONArray allOf = out.optJSONArray("allOf");
            out.remove("allOf");
            if (allOf != null) {
                mergeAllOfBranches(out, allOf);
            }
        }

        // 2. 归约顶层 anyOf / oneOf（合并分支 properties，保留共同 required，将差异约束降级到 description）
        for (String unionKey : new String[] {"anyOf", "oneOf"}) {
            if (out.has(unionKey)) {
                JSONArray branches = out.optJSONArray(unionKey);
                out.remove(unionKey);
                if (branches != null && branches.length() > 0) {
                    reduceTopLevelUnion(out, unionKey, branches);
                }
            }
        }

        // 3. 剥离其余顶层禁止关键字（enum / const / not）
        out.remove("enum");
        out.remove("const");
        out.remove("not");

        // 4. 强制顶层 type="object"
        Object existingType = out.opt("type");
        if (!(existingType instanceof String s) || !"object".equalsIgnoreCase(s)) {
            out.put("type", "object");
        } else if (!"object".equals(s)) {
            out.put("type", "object");
        }
        return out;
    }

    private static void mergeAllOfBranches(
            @NonNull JSONObject target,
            @NonNull JSONArray allOf) throws JSONException {
        JSONObject props = target.optJSONObject("properties");
        LinkedHashSet<String> required = readRequiredSet(target);
        for (int i = 0; i < allOf.length(); i++) {
            JSONObject branch = allOf.optJSONObject(i);
            if (branch == null) {
                continue;
            }
            JSONObject branchProps = branch.optJSONObject("properties");
            if (branchProps != null) {
                if (props == null) {
                    props = new JSONObject();
                    target.put("properties", props);
                }
                Iterator<String> names = branchProps.keys();
                while (names.hasNext()) {
                    String name = names.next();
                    if (!props.has(name)) {
                        props.put(name, deepCopyValue(branchProps.get(name)));
                    }
                }
            }
            required.addAll(readRequiredSet(branch));
            String branchDesc = branch.optString("description", "").trim();
            if (!branchDesc.isEmpty()) {
                appendDescriptionNote(target, branchDesc);
            }
        }
        writeRequiredSet(target, required, props);
    }

    private static void reduceTopLevelUnion(
            @NonNull JSONObject target,
            @NonNull String unionKey,
            @NonNull JSONArray branches) throws JSONException {
        JSONObject props = target.optJSONObject("properties");
        LinkedHashSet<String> baseRequired = readRequiredSet(target);
        List<List<String>> branchRequiredGroups = new ArrayList<>();
        Set<String> commonRequired = null;

        for (int i = 0; i < branches.length(); i++) {
            JSONObject branch = branches.optJSONObject(i);
            if (branch == null) {
                continue;
            }
            JSONObject branchProps = branch.optJSONObject("properties");
            if (branchProps != null) {
                if (props == null) {
                    props = new JSONObject();
                    target.put("properties", props);
                }
                Iterator<String> names = branchProps.keys();
                while (names.hasNext()) {
                    String name = names.next();
                    if (!props.has(name)) {
                        props.put(name, deepCopyValue(branchProps.get(name)));
                    }
                }
            }
            LinkedHashSet<String> branchReq = readRequiredSet(branch);
            if (!branchReq.isEmpty()) {
                branchRequiredGroups.add(new ArrayList<>(branchReq));
            }
            if (commonRequired == null) {
                commonRequired = new LinkedHashSet<>(branchReq);
            } else {
                commonRequired.retainAll(branchReq);
            }
        }

        if (commonRequired != null) {
            baseRequired.addAll(commonRequired);
        }
        writeRequiredSet(target, baseRequired, props);

        if (!branchRequiredGroups.isEmpty()) {
            boolean hasDivergentBranches = false;
            for (List<String> group : branchRequiredGroups) {
                if (commonRequired == null || !commonRequired.containsAll(group)) {
                    hasDivergentBranches = true;
                    break;
                }
            }
            if (hasDivergentBranches) {
                String mode = "oneOf".equals(unionKey) ? "exactly one of" : "at least one of";
                StringBuilder note = new StringBuilder("Provide ").append(mode).append(": ");
                for (int i = 0; i < branchRequiredGroups.size(); i++) {
                    if (i > 0) {
                        note.append(" OR ");
                    }
                    note.append(branchRequiredGroups.get(i));
                }
                note.append('.');
                appendDescriptionNote(target, note.toString());
            }
        }
    }

    // ------------------------------------------------------------------ Pass 4a: OpenAI Strict

    @NonNull
    private static JSONObject applyOpenAiStrictClosure(
            @NonNull JSONObject node,
            int depth) throws JSONException {
        if (depth > MAX_DEPTH) {
            return node;
        }
        JSONObject out = deepCopyObject(node);
        boolean isObjectNode = "object".equalsIgnoreCase(out.optString("type", ""))
                || out.has("properties");

        if (isObjectNode) {
            out.put("type", "object");
            out.put("additionalProperties", false);
            JSONObject props = out.optJSONObject("properties");
            if (props == null) {
                props = new JSONObject();
                out.put("properties", props);
            }
            LinkedHashSet<String> originalRequired = readRequiredSet(out);
            JSONObject nextProps = new JSONObject();
            JSONArray allRequired = new JSONArray();
            Iterator<String> names = props.keys();
            while (names.hasNext()) {
                String name = names.next();
                JSONObject propSchema = props.optJSONObject(name);
                if (propSchema == null) {
                    continue;
                }
                JSONObject closedProp = applyOpenAiStrictClosure(propSchema, depth + 1);
                if (!originalRequired.contains(name)) {
                    closedProp = makeOpenAiNullable(closedProp);
                }
                nextProps.put(name, closedProp);
                allRequired.put(name);
            }
            out.put("properties", nextProps);
            out.put("required", allRequired);
        }

        if (out.has("items") && out.optJSONObject("items") != null) {
            out.put("items", applyOpenAiStrictClosure(out.getJSONObject("items"), depth + 1));
        }
        for (String key : new String[] {"anyOf", "oneOf", "allOf"}) {
            JSONArray arr = out.optJSONArray(key);
            if (arr != null) {
                JSONArray next = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject sub = arr.optJSONObject(i);
                    if (sub != null) {
                        next.put(applyOpenAiStrictClosure(sub, depth + 1));
                    }
                }
                out.put(key, next);
            }
        }
        return out;
    }

    @NonNull
    private static JSONObject makeOpenAiNullable(@NonNull JSONObject propSchema) throws JSONException {
        JSONObject copy = deepCopyObject(propSchema);
        Object typeVal = copy.opt("type");
        if (typeVal instanceof String t) {
            if (!"null".equalsIgnoreCase(t)) {
                copy.put("type", new JSONArray().put(t).put("null"));
            }
            return copy;
        }
        if (typeVal instanceof JSONArray types) {
            boolean hasNull = false;
            for (int i = 0; i < types.length(); i++) {
                if ("null".equalsIgnoreCase(types.optString(i, ""))) {
                    hasNull = true;
                    break;
                }
            }
            if (!hasNull) {
                types.put("null");
            }
            return copy;
        }
        JSONArray anyOf = copy.optJSONArray("anyOf");
        if (anyOf != null) {
            boolean hasNull = false;
            for (int i = 0; i < anyOf.length(); i++) {
                JSONObject sub = anyOf.optJSONObject(i);
                if (sub != null && "null".equalsIgnoreCase(sub.optString("type", ""))) {
                    hasNull = true;
                    break;
                }
            }
            if (!hasNull) {
                anyOf.put(new JSONObject().put("type", "null"));
            }
            return copy;
        }
        return copy;
    }

    // ------------------------------------------------------------------ Pass 4b: Gemini Proto

    @NonNull
    private static JSONObject compileGeminiNode(
            @NonNull JSONObject node,
            boolean isRoot,
            int depth) throws JSONException {
        if (depth > MAX_DEPTH) {
            return new JSONObject().put("type", "OBJECT");
        }

        JSONObject working = deepCopyObject(node);

        // 1. Gemini 不支持 allOf：先内联合并
        if (working.has("allOf")) {
            JSONArray allOf = working.optJSONArray("allOf");
            working.remove("allOf");
            if (allOf != null) {
                mergeAllOfBranches(working, allOf);
            }
        }

        // 2. Gemini 不支持 oneOf：转换为 anyOf
        if (working.has("oneOf") && !working.has("anyOf")) {
            JSONArray oneOf = working.optJSONArray("oneOf");
            if (oneOf != null) {
                working.put("anyOf", oneOf);
            }
        }
        working.remove("oneOf");

        // 3. 剥离 Gemini 不支持的关键字（additionalProperties, not 等稍后在白名单统一过滤）
        JSONObject out = new JSONObject();

        // 4. 处理 type（字符串或联合类型数组）
        boolean nullable = working.optBoolean("nullable", false);
        Object rawType = working.opt("type");
        if (rawType instanceof JSONArray typeArr) {
            List<String> nonNullTypes = new ArrayList<>();
            for (int i = 0; i < typeArr.length(); i++) {
                String t = typeArr.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (t.isEmpty()) {
                    continue;
                }
                if ("null".equals(t)) {
                    nullable = true;
                } else {
                    String mapped = toGeminiType(t);
                    if (mapped != null && !nonNullTypes.contains(mapped)) {
                        nonNullTypes.add(mapped);
                    }
                }
            }
            if (nonNullTypes.size() == 1) {
                out.put("type", nonNullTypes.get(0));
            } else if (nonNullTypes.size() > 1) {
                JSONArray anyOf = new JSONArray();
                for (String t : nonNullTypes) {
                    anyOf.put(new JSONObject().put("type", t));
                }
                out.put("anyOf", anyOf);
            } else {
                out.put("type", "STRING");
                nullable = true;
            }
        } else if (rawType instanceof String s && !s.isBlank()) {
            if ("null".equalsIgnoreCase(s.trim())) {
                out.put("type", "STRING");
                nullable = true;
            } else {
                String mapped = toGeminiType(s);
                if (mapped != null) {
                    out.put("type", mapped);
                }
            }
        } else if (working.has("properties")) {
            out.put("type", "OBJECT");
        }

        // 5. 处理 const -> Gemini enum（仅 STRING 支持 enum，其他类型降级到 description）
        if (working.has("const") && !working.isNull("const")) {
            Object constVal = working.get("const");
            if (constVal instanceof String strVal) {
                if (!out.has("type")) {
                    out.put("type", "STRING");
                }
                if ("STRING".equals(out.optString("type", ""))) {
                    out.put("enum", new JSONArray().put(strVal));
                } else {
                    appendDescriptionNote(working, "Constant value: " + strVal + ".");
                }
            } else {
                appendDescriptionNote(working, "Constant value: " + constVal + ".");
            }
        }

        // 6. 处理 anyOf（如果尚未由多类型数组生成）
        if (!out.has("anyOf") && working.has("anyOf")) {
            JSONArray rawAnyOf = working.optJSONArray("anyOf");
            if (rawAnyOf != null) {
                JSONArray compiledBranches = new JSONArray();
                for (int i = 0; i < rawAnyOf.length(); i++) {
                    JSONObject sub = rawAnyOf.optJSONObject(i);
                    if (sub == null) {
                        continue;
                    }
                    if ("null".equalsIgnoreCase(sub.optString("type", ""))) {
                        nullable = true;
                        continue;
                    }
                    compiledBranches.put(compileGeminiNode(sub, false, depth + 1));
                }
                if (compiledBranches.length() == 1 && !out.has("type")) {
                    // 仅剩一个非 null 分支（如 anyOf: [T, null]），直接提升为该分支 + nullable
                    JSONObject single = compiledBranches.getJSONObject(0);
                    Iterator<String> singleKeys = single.keys();
                    while (singleKeys.hasNext()) {
                        String k = singleKeys.next();
                        out.put(k, single.get(k));
                    }
                } else if (compiledBranches.length() > 0) {
                    out.put("anyOf", compiledBranches);
                }
            }
        }

        // 7. 拷贝白名单字段
        String resolvedType = out.optString("type", "");
        Iterator<String> keys = working.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if ("type".equals(key) || "anyOf".equals(key) || "nullable".equals(key) || "const".equals(key)) {
                continue;
            }
            if (!GEMINI_ALLOWED_KEYS.contains(key)) {
                continue;
            }
            Object val = working.get(key);
            switch (key) {
                case "properties" -> {
                    if (val instanceof JSONObject props && props.length() > 0) {
                        JSONObject compiledProps = new JSONObject();
                        Iterator<String> propNames = props.keys();
                        while (propNames.hasNext()) {
                            String propName = propNames.next();
                            JSONObject propObj = props.optJSONObject(propName);
                            if (propObj != null) {
                                compiledProps.put(propName, compileGeminiNode(propObj, false, depth + 1));
                            }
                        }
                        if (compiledProps.length() > 0) {
                            out.put("properties", compiledProps);
                        }
                    }
                }
                case "items" -> {
                    if (val instanceof JSONObject itemObj) {
                        out.put("items", compileGeminiNode(itemObj, false, depth + 1));
                    } else if (val instanceof JSONArray tuple && tuple.length() > 0) {
                        JSONObject first = tuple.optJSONObject(0);
                        if (first != null) {
                            out.put("items", compileGeminiNode(first, false, depth + 1));
                        }
                    }
                }
                case "enum" -> {
                    if (val instanceof JSONArray enumArr && enumArr.length() > 0) {
                        if ("STRING".equals(resolvedType) || resolvedType.isEmpty()) {
                            JSONArray strEnum = new JSONArray();
                            for (int i = 0; i < enumArr.length(); i++) {
                                Object item = enumArr.opt(i);
                                if (item != null && !JSONObject.NULL.equals(item)) {
                                    strEnum.put(String.valueOf(item));
                                }
                            }
                            if (strEnum.length() > 0) {
                                out.put("enum", strEnum);
                                if (resolvedType.isEmpty()) {
                                    out.put("type", "STRING");
                                    resolvedType = "STRING";
                                }
                            }
                        } else {
                            appendDescriptionNote(out, "Allowed values: " + enumArr + ".");
                        }
                    }
                }
                case "format" -> {
                    if (val instanceof String fmt && isGeminiFormatSupported(resolvedType, fmt)) {
                        out.put("format", fmt);
                    }
                }
                case "description" -> {
                    if (val instanceof String desc && !desc.isBlank()) {
                        appendDescriptionNote(out, desc);
                    }
                }
                default -> out.put(key, deepCopyValue(val));
            }
        }

        // 8. required 仅在存在对应 properties 时保留
        if (out.has("required")) {
            JSONObject compiledProps = out.optJSONObject("properties");
            if (compiledProps == null || compiledProps.length() == 0) {
                out.remove("required");
            }
        }

        if (nullable && !isRoot) {
            out.put("nullable", true);
        }
        return out;
    }

    @Nullable
    private static String toGeminiType(@NonNull String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "object" -> "OBJECT";
            case "string" -> "STRING";
            case "number" -> "NUMBER";
            case "integer" -> "INTEGER";
            case "boolean" -> "BOOLEAN";
            case "array" -> "ARRAY";
            default -> null;
        };
    }

    private static boolean isGeminiFormatSupported(@NonNull String geminiType, @NonNull String format) {
        return switch (geminiType) {
            case "STRING" -> GEMINI_STRING_FORMATS.contains(format);
            case "NUMBER" -> GEMINI_NUMBER_FORMATS.contains(format);
            case "INTEGER" -> GEMINI_INTEGER_FORMATS.contains(format);
            default -> false;
        };
    }

    // ------------------------------------------------------------------ Diagnostics & Helpers

    private static void collectRecursiveViolations(
            @NonNull JSONObject node,
            @NonNull String path,
            @NonNull List<String> violations,
            int depth) {
        if (depth > MAX_DEPTH) {
            violations.add("Schema exceeds max nesting depth (" + MAX_DEPTH + ") at " + path);
            return;
        }
        if (node.has("enum")) {
            JSONArray enumArr = node.optJSONArray("enum");
            if (enumArr == null || enumArr.length() == 0) {
                violations.add("Empty or non-array 'enum' at " + path);
            }
        }
        JSONObject props = node.optJSONObject("properties");
        if (props != null) {
            Iterator<String> names = props.keys();
            while (names.hasNext()) {
                String name = names.next();
                JSONObject propObj = props.optJSONObject(name);
                if (propObj != null) {
                    collectRecursiveViolations(propObj, path + ".properties." + name, violations, depth + 1);
                }
            }
        }
        JSONObject items = node.optJSONObject("items");
        if (items != null) {
            collectRecursiveViolations(items, path + ".items", violations, depth + 1);
        }
    }

    @NonNull
    private static LinkedHashSet<String> readRequiredSet(@NonNull JSONObject obj) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        JSONArray req = obj.optJSONArray("required");
        if (req != null) {
            for (int i = 0; i < req.length(); i++) {
                Object item = req.opt(i);
                if (item instanceof String s && !s.isBlank()) {
                    set.add(s);
                }
            }
        }
        return set;
    }

    private static void writeRequiredSet(
            @NonNull JSONObject obj,
            @NonNull Set<String> required,
            @Nullable JSONObject props) throws JSONException {
        LinkedHashSet<String> filtered = new LinkedHashSet<>();
        for (String key : required) {
            if (props == null || props.has(key)) {
                filtered.add(key);
            }
        }
        if (filtered.isEmpty()) {
            obj.remove("required");
            return;
        }
        JSONArray arr = new JSONArray();
        for (String key : filtered) {
            arr.put(key);
        }
        obj.put("required", arr);
    }

    private static void copyDescriptionIfPresent(
            @NonNull JSONObject from,
            @NonNull JSONObject to) throws JSONException {
        String desc = from.optString("description", "").trim();
        if (!desc.isEmpty()) {
            to.put("description", desc);
        }
    }

    private static void appendDescriptionNote(
            @NonNull JSONObject target,
            @NonNull String note) throws JSONException {
        String trimmedNote = note.trim();
        if (trimmedNote.isEmpty()) {
            return;
        }
        String existing = target.optString("description", "").trim();
        if (existing.isEmpty()) {
            target.put("description", trimmedNote);
        } else if (!existing.contains(trimmedNote)) {
            target.put("description", existing + " " + trimmedNote);
        }
    }

    @NonNull
    private static JSONObject deepCopyObject(@NonNull JSONObject source) throws JSONException {
        return new JSONObject(source.toString());
    }

    @NonNull
    private static JSONArray deepCopyArray(@NonNull JSONArray source) throws JSONException {
        return new JSONArray(source.toString());
    }

    @NonNull
    private static Object deepCopyValue(@NonNull Object value) throws JSONException {
        if (value instanceof JSONObject obj) {
            return deepCopyObject(obj);
        }
        if (value instanceof JSONArray arr) {
            return deepCopyArray(arr);
        }
        return value;
    }
}
