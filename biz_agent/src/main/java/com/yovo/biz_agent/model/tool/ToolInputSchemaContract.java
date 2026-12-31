package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 平台标准工具入参 Schema 契约（Canonical Tool Input Schema，纯 Java 21、厂商无关）。
 *
 * <p>主流大模型工具协议（OpenAI Chat/Responses/Realtime、Anthropic Messages、Google Gemini、
 * 通义 Omni-Realtime）的公共交集要求所有工具入参必须满足：
 * <ol>
 *   <li>合法的 JSON 对象；</li>
 *   <li>顶层必须声明 {@code "type": "object"}；</li>
 *   <li>顶层严禁包含组合或枚举关键字（{@code oneOf} / {@code anyOf} / {@code allOf} /
 *       {@code enum} / {@code const} / {@code not}）；</li>
 *   <li>任意层级严禁出现空枚举 {@code "enum": []}；</li>
 *   <li>{@code required} 若存在，必须是字符串数组且每一项都对应 {@code properties} 中的已声明字段。</li>
 * </ol>
 * 所有自有内置工具、Agent 私有工具与宿主设备工具均须严格遵守本契约；
 * 来自第三方外部 MCP Server 的不可信 Schema 在内核保留原文供本地入参校验，并在协议网关层按目标厂商方言编译。</p>
 */
public final class ToolInputSchemaContract {

    private static final int MAX_DEPTH = 32;

    /** 顶层在主流模型工具协议中均非法的组合/枚举关键字。 */
    public static final Set<String> FORBIDDEN_TOP_LEVEL_KEYWORDS = Set.of(
            "oneOf", "anyOf", "allOf", "enum", "const", "not");

    private ToolInputSchemaContract() {
    }

    /**
     * 校验工具入参 JSON Schema 是否满足跨平台 Canonical 契约。
     *
     * @return 空列表表示完全合规，否则返回逐条违规说明
     */
    @NonNull
    public static List<String> findViolations(@NonNull String schemaJson) {
        Objects.requireNonNull(schemaJson, "schemaJson");
        String trimmed = schemaJson.trim();
        if (trimmed.isEmpty()) {
            return List.of("Tool input schema must not be blank");
        }
        JSONObject root;
        try {
            root = new JSONObject(trimmed);
        } catch (JSONException ex) {
            return List.of("Tool input schema is not a valid JSON object: " + ex.getMessage());
        }

        List<String> violations = new ArrayList<>();
        Object rawType = root.opt("type");
        if (!(rawType instanceof String typeStr) || !"object".equals(typeStr)) {
            violations.add("Root schema must declare \"type\": \"object\" (actual: "
                    + (rawType == null ? "<missing>" : rawType) + ")");
        }
        for (String forbidden : FORBIDDEN_TOP_LEVEL_KEYWORDS) {
            if (root.has(forbidden) && !root.isNull(forbidden)) {
                violations.add("Root schema must not contain '" + forbidden + "' at top level");
            }
        }
        validateNode(root, "$", violations, 0);
        return List.copyOf(violations);
    }

    /**
     * 强校验指定工具的入参 Schema，发现任何违反 Canonical 契约的问题立即抛出 {@link IllegalArgumentException}。
     */
    public static void requireCanonical(@NonNull String toolName, @NonNull String schemaJson) {
        Objects.requireNonNull(toolName, "toolName");
        List<String> violations = findViolations(schemaJson);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(
                    "Invalid canonical input schema for tool '" + toolName + "': "
                            + String.join("; ", violations));
        }
    }

    private static void validateNode(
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
                violations.add("Empty or non-array 'enum' is forbidden at " + path);
            }
        }
        JSONObject props = node.optJSONObject("properties");
        if (node.has("required")) {
            JSONArray reqArr = node.optJSONArray("required");
            if (reqArr == null) {
                violations.add("'required' must be an array of property names at " + path);
            } else {
                for (int i = 0; i < reqArr.length(); i++) {
                    Object entry = reqArr.opt(i);
                    if (!(entry instanceof String key) || key.isBlank()) {
                        violations.add("'required[" + i + "]' must be a non-blank string at " + path);
                    } else if (props != null && !props.has(key)) {
                        violations.add("'required' references undeclared property '" + key + "' at " + path);
                    }
                }
            }
        }
        if (props != null) {
            Iterator<String> names = props.keys();
            while (names.hasNext()) {
                String propName = names.next();
                JSONObject propSchema = props.optJSONObject(propName);
                if (propSchema == null) {
                    violations.add("Property '" + propName + "' must be a JSON schema object at " + path);
                } else {
                    validateNode(propSchema, path + ".properties." + propName, violations, depth + 1);
                }
            }
        }
        if (node.has("items")) {
            JSONObject itemObj = node.optJSONObject("items");
            if (itemObj != null) {
                validateNode(itemObj, path + ".items", violations, depth + 1);
            } else {
                JSONArray tupleItems = node.optJSONArray("items");
                if (tupleItems != null) {
                    for (int i = 0; i < tupleItems.length(); i++) {
                        JSONObject sub = tupleItems.optJSONObject(i);
                        if (sub != null) {
                            validateNode(sub, path + ".items[" + i + "]", violations, depth + 1);
                        }
                    }
                }
            }
        }
        for (String comb : new String[] {"anyOf", "oneOf", "allOf"}) {
            JSONArray branches = node.optJSONArray(comb);
            if (branches != null) {
                for (int i = 0; i < branches.length(); i++) {
                    JSONObject sub = branches.optJSONObject(i);
                    if (sub != null) {
                        validateNode(sub, path + "." + comb + "[" + i + "]", violations, depth + 1);
                    }
                }
            }
        }
    }
}
