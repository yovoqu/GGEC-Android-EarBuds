package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.workflow.CompensationRecord;
import com.yovo.biz_agent.model.workflow.WorkflowCheckpoint;
import com.yovo.biz_agent.model.workflow.WorkflowInterrupt;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 纯 Java 21 RFC 8259 强类型 JSON 检查点编解码器（零第三方依赖）。
 * 完整无损序列化与反序列化 {@link String}、{@link Long}/{@link Integer}、{@link Double}、
 * {@link Boolean}、{@link List}、{@link Map}、{@code null} 及 {@link WorkflowInterrupt}、
 * {@link CompensationRecord}、{@link WorkflowCheckpoint}。
 */
public final class TypedJsonCheckpointCodec {

    private static final int SCHEMA_FORMAT = 1;
    private static final String TYPED_NUMBER_KEY = "__wfNum";
    private static final String TYPED_NUMBER_VALUE_KEY = "value";
    private static final String TYPED_INT_TAG = "int";

    @NonNull
    public String encodeCheckpoint(@NonNull WorkflowCheckpoint checkpoint) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaFormat", (long) SCHEMA_FORMAT);
        root.put("runId", checkpoint.runId());
        root.put("graphId", checkpoint.graphId());
        root.put("superstep", (long) checkpoint.superstep());
        root.put("state", checkpoint.state().name());
        root.put("activeNodeIds", new ArrayList<>(checkpoint.activeNodeIds()));
        root.put("typedState", checkpoint.typedState());
        root.put("pendingInterrupt", checkpoint.pendingInterrupt() == null
                ? null : interruptToMap(checkpoint.pendingInterrupt()));

        Map<String, Object> nodeStateMap = new LinkedHashMap<>();
        for (Map.Entry<String, WorkflowNodeState> entry : checkpoint.nodeStates().entrySet()) {
            nodeStateMap.put(entry.getKey(), entry.getValue().name());
        }
        root.put("nodeStates", nodeStateMap);

        List<Object> compList = new ArrayList<>(checkpoint.compensationStack().size());
        for (CompensationRecord record : checkpoint.compensationStack()) {
            compList.add(compensationToMap(record));
        }
        root.put("compensationStack", compList);
        root.put("errorMessage", checkpoint.errorMessage());
        root.put("updatedAtMs", checkpoint.updatedAtMs());
        root.put("parallelForkState", checkpoint.parallelForkState() == null
                ? null : parallelForkToMap(checkpoint.parallelForkState()));
        root.put("nodeResumeValues", resumeValuesToMap(checkpoint.nodeResumeValues()));
        return encodeValue(root);
    }

    @NonNull
    public WorkflowCheckpoint decodeCheckpoint(@NonNull String json) {
        Map<String, Object> root = requireMap(decodeValue(json), "checkpoint root");
        String runId = requireString(root, "runId");
        String graphId = requireString(root, "graphId");
        int superstep = (int) requireLong(root, "superstep");
        WorkflowRunState state = WorkflowRunState.valueOf(requireString(root, "state"));

        Set<String> activeNodeIds = new LinkedHashSet<>();
        List<Object> rawActive = requireList(root.get("activeNodeIds"), "activeNodeIds");
        for (Object item : rawActive) {
            if (!(item instanceof String s)) {
                throw new IllegalArgumentException("activeNodeIds element must be String");
            }
            activeNodeIds.add(s);
        }

        Map<String, Object> typedState = requireMap(root.get("typedState"), "typedState");

        WorkflowInterrupt pendingInterrupt = null;
        Object rawInterrupt = root.get("pendingInterrupt");
        if (rawInterrupt != null) {
            pendingInterrupt = mapToInterrupt(requireMap(rawInterrupt, "pendingInterrupt"));
        }

        Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>();
        Map<String, Object> rawNodeStates = requireMap(root.get("nodeStates"), "nodeStates");
        for (Map.Entry<String, Object> entry : rawNodeStates.entrySet()) {
            if (!(entry.getValue() instanceof String s)) {
                throw new IllegalArgumentException("nodeStates value must be String for key " + entry.getKey());
            }
            nodeStates.put(entry.getKey(), WorkflowNodeState.valueOf(s));
        }

        List<CompensationRecord> compensationStack = new ArrayList<>();
        Object rawComp = root.get("compensationStack");
        if (rawComp != null) {
            List<Object> rawCompList = requireList(rawComp, "compensationStack");
            for (Object item : rawCompList) {
                compensationStack.add(mapToCompensation(requireMap(item, "compensationStack item")));
            }
        }

        String errorMessage = optionalString(root, "errorMessage");
        long updatedAtMs = requireLong(root, "updatedAtMs");

        WorkflowCheckpoint.ParallelForkCheckpoint parallelForkState = null;
        Object rawFork = root.get("parallelForkState");
        if (rawFork != null) {
            parallelForkState = mapToParallelFork(requireMap(rawFork, "parallelForkState"));
        }

        Map<String, Map<Integer, Object>> nodeResumeValues = Map.of();
        Object rawResumeValues = root.get("nodeResumeValues");
        if (rawResumeValues != null) {
            nodeResumeValues = mapToResumeValues(requireMap(rawResumeValues, "nodeResumeValues"));
        }

        return new WorkflowCheckpoint(
                runId,
                graphId,
                superstep,
                state,
                activeNodeIds,
                typedState,
                pendingInterrupt,
                nodeStates,
                compensationStack,
                errorMessage,
                updatedAtMs,
                parallelForkState,
                nodeResumeValues);
    }

    @NonNull
    public String encodeInterrupt(@NonNull WorkflowInterrupt interrupt) {
        return encodeValue(interruptToMap(Objects.requireNonNull(interrupt, "interrupt")));
    }

    @NonNull
    public WorkflowInterrupt decodeInterrupt(@NonNull String json) {
        return mapToInterrupt(requireMap(decodeValue(json), "WorkflowInterrupt"));
    }

    @NonNull
    public String encodeCompensationRecord(@NonNull CompensationRecord record) {
        return encodeValue(compensationToMap(Objects.requireNonNull(record, "record")));
    }

    @NonNull
    public CompensationRecord decodeCompensationRecord(@NonNull String json) {
        return mapToCompensation(requireMap(decodeValue(json), "CompensationRecord"));
    }

    @NonNull
    public String encodeStateMap(@NonNull Map<String, Object> state) {
        return encodeValue(Objects.requireNonNull(state, "state"));
    }

    @NonNull
    public Map<String, Object> decodeStateMap(@NonNull String json) {
        return requireMap(decodeValue(json), "stateMap");
    }

    @NonNull
    public String encodeValue(@Nullable Object value) {
        StringBuilder sb = new StringBuilder(128);
        writeValue(value, sb);
        return sb.toString();
    }

    @Nullable
    public Object decodeValue(@NonNull String json) {
        Objects.requireNonNull(json, "json");
        Parser parser = new Parser(json);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (!parser.isEnd()) {
            throw new IllegalArgumentException(
                    "Unexpected trailing character at index " + parser.pos + ": " + parser.peek());
        }
        return value;
    }

    @NonNull
    private static Map<String, Object> interruptToMap(@NonNull WorkflowInterrupt interrupt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("interruptId", interrupt.interruptId());
        map.put("nodeId", interrupt.nodeId());
        map.put("prompt", interrupt.prompt());
        map.put("inputSchemaJson", interrupt.inputSchemaJson());
        map.put("createdAtMs", interrupt.createdAtMs());
        return map;
    }

    @NonNull
    private static WorkflowInterrupt mapToInterrupt(@NonNull Map<String, Object> map) {
        return new WorkflowInterrupt(
                requireString(map, "interruptId"),
                requireString(map, "nodeId"),
                requireString(map, "prompt"),
                optionalString(map, "inputSchemaJson"),
                requireLong(map, "createdAtMs"));
    }

    @NonNull
    private static Map<String, Object> compensationToMap(@NonNull CompensationRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("nodeId", record.nodeId());
        map.put("superstep", (long) record.superstep());
        map.put("nodeOutputPatch", record.nodeOutputPatch());
        map.put("completedAtMs", record.completedAtMs());
        return map;
    }

    @NonNull
    private static CompensationRecord mapToCompensation(@NonNull Map<String, Object> map) {
        return new CompensationRecord(
                requireString(map, "nodeId"),
                (int) requireLong(map, "superstep"),
                requireMap(map.get("nodeOutputPatch"), "nodeOutputPatch"),
                requireLong(map, "completedAtMs"));
    }

    @NonNull
    private static Map<String, Object> parallelForkToMap(
            @NonNull WorkflowCheckpoint.ParallelForkCheckpoint fork) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("forkId", fork.forkId());
        map.put("pendingBranchIds", new ArrayList<>(fork.pendingBranchIds()));
        Map<String, Object> patches = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : fork.completedBranchPatches().entrySet()) {
            patches.put(entry.getKey(), entry.getValue());
        }
        map.put("completedBranchPatches", patches);
        return map;
    }

    @NonNull
    private static WorkflowCheckpoint.ParallelForkCheckpoint mapToParallelFork(
            @NonNull Map<String, Object> map) {
        String forkId = requireString(map, "forkId");
        List<Object> rawPending = requireList(map.get("pendingBranchIds"), "pendingBranchIds");
        List<String> pendingBranchIds = new ArrayList<>(rawPending.size());
        for (Object item : rawPending) {
            if (!(item instanceof String s)) {
                throw new IllegalArgumentException("pendingBranchIds element must be String");
            }
            pendingBranchIds.add(s);
        }
        Map<String, Object> rawPatches = requireMap(map.get("completedBranchPatches"), "completedBranchPatches");
        Map<String, Map<String, Object>> completedBranchPatches = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawPatches.entrySet()) {
            completedBranchPatches.put(
                    entry.getKey(), requireMap(entry.getValue(), "completedBranchPatches." + entry.getKey()));
        }
        return new WorkflowCheckpoint.ParallelForkCheckpoint(forkId, pendingBranchIds, completedBranchPatches);
    }

    @NonNull
    private static Map<String, Object> resumeValuesToMap(
            @NonNull Map<String, Map<Integer, Object>> nodeResumeValues) {
        Map<String, Object> outer = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Integer, Object>> entry : nodeResumeValues.entrySet()) {
            Map<String, Object> inner = new LinkedHashMap<>();
            for (Map.Entry<Integer, Object> idxEntry : entry.getValue().entrySet()) {
                inner.put(String.valueOf(idxEntry.getKey()), idxEntry.getValue());
            }
            outer.put(entry.getKey(), inner);
        }
        return outer;
    }

    @NonNull
    private static Map<String, Map<Integer, Object>> mapToResumeValues(@NonNull Map<String, Object> raw) {
        Map<String, Map<Integer, Object>> outer = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            Map<String, Object> rawInner = requireMap(entry.getValue(), "nodeResumeValues." + entry.getKey());
            Map<Integer, Object> inner = new LinkedHashMap<>();
            for (Map.Entry<String, Object> idxEntry : rawInner.entrySet()) {
                int idx = Integer.parseInt(idxEntry.getKey());
                inner.put(idx, idxEntry.getValue());
            }
            outer.put(entry.getKey(), inner);
        }
        return outer;
    }

    private static void writeValue(@Nullable Object value, @NonNull StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            writeString(s, sb);
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Integer i) {
            sb.append("{\"");
            sb.append(TYPED_NUMBER_KEY);
            sb.append("\":\"");
            sb.append(TYPED_INT_TAG);
            sb.append("\",\"");
            sb.append(TYPED_NUMBER_VALUE_KEY);
            sb.append("\":");
            sb.append(i.intValue());
            sb.append('}');
        } else if (value instanceof Long || value instanceof Short || value instanceof Byte) {
            sb.append(((Number) value).longValue());
        } else if (value instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) {
                throw new IllegalArgumentException("Non-finite Double cannot be JSON encoded: " + d);
            }
            sb.append(Double.toString(d));
        } else if (value instanceof Float f) {
            if (f.isNaN() || f.isInfinite()) {
                throw new IllegalArgumentException("Non-finite Float cannot be JSON encoded: " + f);
            }
            sb.append(Double.toString(f.doubleValue()));
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException(
                            "JSON object keys must be String, got: " + entry.getKey());
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(key, sb);
                sb.append(':');
                writeValue(entry.getValue(), sb);
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeValue(list.get(i), sb);
            }
            sb.append(']');
        } else if (value instanceof WorkflowInterrupt interrupt) {
            writeValue(interruptToMap(interrupt), sb);
        } else if (value instanceof CompensationRecord record) {
            writeValue(compensationToMap(record), sb);
        } else {
            throw new IllegalArgumentException(
                    "Unsupported non-JSON workflow state value type: " + value.getClass().getName());
        }
    }

    private static void writeString(@NonNull String s, @NonNull StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    @SuppressWarnings("unchecked")
    @NonNull
    private static Map<String, Object> requireMap(@Nullable Object value, @NonNull String field) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object for " + field);
        }
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    @NonNull
    private static List<Object> requireList(@Nullable Object value, @NonNull String field) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected JSON array for " + field);
        }
        return (List<Object>) list;
    }

    @NonNull
    private static String requireString(@NonNull Map<String, Object> map, @NonNull String key) {
        Object value = map.get(key);
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("Expected String for field '" + key + "'");
        }
        return s;
    }

    @Nullable
    private static String optionalString(@NonNull Map<String, Object> map, @NonNull String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("Expected String or null for field '" + key + "'");
        }
        return s;
    }

    private static long requireLong(@NonNull Map<String, Object> map, @NonNull String key) {
        Object value = map.get(key);
        if (!(value instanceof Number n)) {
            throw new IllegalArgumentException("Expected Number for field '" + key + "'");
        }
        return n.longValue();
    }

    /** 递归下降纯 Java RFC 8259 JSON 解析器。 */
    private static final class Parser {
        private final String src;
        private final int len;
        private int pos;

        Parser(@NonNull String src) {
            this.src = src;
            this.len = src.length();
            this.pos = 0;
        }

        boolean isEnd() {
            return pos >= len;
        }

        char peek() {
            return src.charAt(pos);
        }

        void skipWhitespace() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        @Nullable
        Object parseValue() {
            skipWhitespace();
            if (isEnd()) {
                throw new IllegalArgumentException("Unexpected end of JSON input at index " + pos);
            }
            char c = peek();
            return switch (c) {
                case '{' -> unwrapTypedValue(parseObject());
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char '" + c + "' at index " + pos);
                }
            };
        }

        @NonNull
        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (!isEnd() && peek() == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (isEnd()) {
                    throw new IllegalArgumentException("Unterminated JSON object");
                }
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == '}') {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}' at index " + pos);
                }
            }
        }

        @Nullable
        private Object unwrapTypedValue(@NonNull Map<String, Object> map) {
            if (map.size() == 2
                    && TYPED_INT_TAG.equals(map.get(TYPED_NUMBER_KEY))
                    && map.get(TYPED_NUMBER_VALUE_KEY) instanceof Number n) {
                return Integer.valueOf(n.intValue());
            }
            return map;
        }

        @NonNull
        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (!isEnd() && peek() == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (isEnd()) {
                    throw new IllegalArgumentException("Unterminated JSON array");
                }
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == ']') {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']' at index " + pos);
                }
            }
        }

        @NonNull
        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new IllegalArgumentException("Unterminated escape sequence in JSON string");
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
                        case 'u' -> {
                            if (pos + 4 > len) {
                                throw new IllegalArgumentException("Incomplete \\u escape at index " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            sb.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException(
                                "Invalid JSON escape '\\" + esc + "' at index " + (pos - 1));
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char in JSON string at index " + (pos - 1));
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        @NonNull
        private Number parseNumber() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            if (pos >= len) {
                throw new IllegalArgumentException("Invalid JSON number at index " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else if (src.charAt(pos) >= '1' && src.charAt(pos) <= '9') {
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                }
            } else {
                throw new IllegalArgumentException("Invalid JSON number at index " + start);
            }
            boolean isFloat = false;
            if (pos < len && src.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                int fracStart = pos;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                }
                if (pos == fracStart) {
                    throw new IllegalArgumentException("Invalid fractional JSON number at index " + start);
                }
            }
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                int expStart = pos;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                }
                if (pos == expStart) {
                    throw new IllegalArgumentException("Invalid exponent JSON number at index " + start);
                }
            }
            String token = src.substring(start, pos);
            if (isFloat) {
                return Double.parseDouble(token);
            }
            try {
                return Long.parseLong(token);
            } catch (NumberFormatException ex) {
                return Double.parseDouble(token);
            }
        }

        @Nullable
        private Object parseLiteral(@NonNull String literal, @Nullable Object value) {
            if (!src.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Expected '" + literal + "' at index " + pos);
            }
            pos += literal.length();
            return value;
        }

        private void expect(char expected) {
            if (pos >= len || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at index " + pos);
            }
            pos++;
        }
    }
}
