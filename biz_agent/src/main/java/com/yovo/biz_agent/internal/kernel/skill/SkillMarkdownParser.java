package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 纯 Java 21 {@code SKILL.md} 解析器（零三方 YAML 依赖）：
 * <ul>
 *   <li>支持标准 YAML Frontmatter 标量、引号转义、多行折叠块（{@code >} / {@code >-} / {@code >+}）、
 *       字面量块（{@code |} / {@code |-} / {@code |+}）、行内流式数组（{@code [a, b]}）、
 *       缩进块列表（{@code - item}）以及嵌套映射（如 {@code metadata:}）；</li>
 *   <li>严格分离 Frontmatter 与 Markdown 正文并统计正文行数；</li>
 *   <li>基于 UTF-8 原始字节计算确定性 SHA-256 {@code contentHash} 支撑增量热重载。</li>
 * </ul>
 */
public final class SkillMarkdownParser {

    private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]+$");

    public record ParsedSkillDocument(
            @Nullable String name,
            @Nullable String description,
            @Nullable String version,
            @Nullable String license,
            @NonNull List<String> requiredTools,
            @NonNull List<String> allowedModalities,
            @NonNull List<String> tags,
            @NonNull Map<String, String> metadata,
            @NonNull Map<String, String> rawScalars,
            @NonNull String bodyMarkdown,
            int bodyLineCount,
            @NonNull String contentHash) {

        public ParsedSkillDocument {
            requiredTools = List.copyOf(Objects.requireNonNull(requiredTools, "requiredTools"));
            allowedModalities = List.copyOf(Objects.requireNonNull(allowedModalities, "allowedModalities"));
            tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
            metadata = Map.copyOf(Objects.requireNonNull(metadata, "metadata"));
            rawScalars = Map.copyOf(Objects.requireNonNull(rawScalars, "rawScalars"));
            Objects.requireNonNull(bodyMarkdown, "bodyMarkdown");
            Objects.requireNonNull(contentHash, "contentHash");
        }
    }

    public record ParseResult(
            boolean success,
            @Nullable ParsedSkillDocument document,
            @Nullable String errorMessage) {

        @NonNull
        public static ParseResult ok(@NonNull ParsedSkillDocument document) {
            return new ParseResult(true, Objects.requireNonNull(document, "document"), null);
        }

        @NonNull
        public static ParseResult error(@NonNull String message) {
            return new ParseResult(false, null, Objects.requireNonNull(message, "message"));
        }
    }

    private SkillMarkdownParser() {
    }

    @NonNull
    public static String computeContentHash(@NonNull String rawSkillMarkdown) {
        Objects.requireNonNull(rawSkillMarkdown, "rawSkillMarkdown");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawSkillMarkdown.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    @NonNull
    public static ParseResult parse(@NonNull String rawSkillMarkdown) {
        Objects.requireNonNull(rawSkillMarkdown, "rawSkillMarkdown");
        String contentHash = computeContentHash(rawSkillMarkdown);
        String text = rawSkillMarkdown;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] allLines = normalized.split("\n", -1);

        if (allLines.length == 0 || !isOpeningDelimiter(allLines[0])) {
            return ParseResult.error("Missing YAML frontmatter opening delimiter '---' on first line");
        }

        int closingIndex = -1;
        for (int i = 1; i < allLines.length; i++) {
            if (isClosingDelimiter(allLines[i])) {
                closingIndex = i;
                break;
            }
        }
        if (closingIndex < 0) {
            return ParseResult.error("Unterminated YAML frontmatter block: missing closing '---'");
        }

        List<String> headerLines = new ArrayList<>(closingIndex - 1);
        for (int i = 1; i < closingIndex; i++) {
            headerLines.add(allLines[i]);
        }

        Map<String, String> scalars = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        Map<String, Map<String, String>> nestedMaps = new LinkedHashMap<>();

        String parseError = parseFrontmatterLines(headerLines, scalars, lists, nestedMaps);
        if (parseError != null) {
            return ParseResult.error(parseError);
        }

        String bodyMarkdown = extractBody(allLines, closingIndex + 1);
        int bodyLineCount = bodyMarkdown.isEmpty() ? 0 : bodyMarkdown.split("\n", -1).length;

        Map<String, String> metadata = nestedMaps.getOrDefault("metadata", Map.of());
        String name = scalars.get("name");
        String description = scalars.get("description");
        String version = firstNonBlank(scalars.get("version"), metadata.get("version"));
        String license = firstNonBlank(scalars.get("license"), metadata.get("license"));

        List<String> requiredTools = resolveListField(lists, scalars, "required_tools", "requiredTools");
        List<String> allowedModalities = resolveListField(lists, scalars, "allowed_modalities", "allowedModalities");
        List<String> tags = resolveListField(lists, scalars, "tags", null);

        return ParseResult.ok(new ParsedSkillDocument(
                name,
                description,
                version,
                license,
                requiredTools,
                allowedModalities,
                tags,
                metadata,
                scalars,
                bodyMarkdown,
                bodyLineCount,
                contentHash));
    }

    @Nullable
    private static String parseFrontmatterLines(
            @NonNull List<String> lines,
            @NonNull Map<String, String> scalars,
            @NonNull Map<String, List<String>> lists,
            @NonNull Map<String, Map<String, String>> nestedMaps) {
        int i = 0;
        while (i < lines.size()) {
            String rawLine = lines.get(i);
            int lineNo = i + 2; // 1-based line number in SKILL.md
            if (isBlankOrComment(rawLine)) {
                i++;
                continue;
            }
            if (hasLeadingTab(rawLine)) {
                return "Illegal tab indentation in YAML frontmatter at line " + lineNo;
            }
            int indent = countLeadingSpaces(rawLine);
            if (indent != 0) {
                return "Unexpected indentation at line " + lineNo + ": '" + rawLine.trim() + "'";
            }
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("- ") || "-".equals(trimmed)) {
                return "Orphan YAML list item without parent key at line " + lineNo;
            }

            int colon = findKeyColon(trimmed);
            if (colon <= 0) {
                return "Malformed YAML frontmatter entry (missing ':') at line " + lineNo + ": '" + trimmed + "'";
            }
            String key = trimmed.substring(0, colon).trim();
            if (!KEY_PATTERN.matcher(key).matches()) {
                return "Invalid YAML key '" + key + "' at line " + lineNo;
            }

            String afterColon = trimmed.substring(colon + 1);
            String valueSpec;
            try {
                valueSpec = stripInlineComment(afterColon).trim();
            } catch (IllegalArgumentException ex) {
                return ex.getMessage() + " at line " + lineNo;
            }

            if (isBlockScalarIndicator(valueSpec)) {
                BlockScalarResult block = parseBlockScalar(lines, i + 1, indent, valueSpec);
                if (block.error != null) {
                    return block.error;
                }
                scalars.put(key, block.value);
                i = block.nextIndex;
                continue;
            }

            if (valueSpec.startsWith("[")) {
                InlineArrayResult arr = parseInlineArray(valueSpec, key, lineNo);
                if (arr.error != null) {
                    return arr.error;
                }
                lists.put(key, arr.items);
                i++;
                continue;
            }

            if (valueSpec.isEmpty()) {
                int nextIdx = nextSignificantLine(lines, i + 1);
                if (nextIdx >= 0) {
                    String nextRaw = lines.get(nextIdx);
                    if (hasLeadingTab(nextRaw)) {
                        return "Illegal tab indentation in YAML frontmatter at line " + (nextIdx + 2);
                    }
                    int nextIndent = countLeadingSpaces(nextRaw);
                    String nextTrimmed = nextRaw.trim();
                    if (nextIndent >= indent && (nextTrimmed.startsWith("- ") || "-".equals(nextTrimmed))) {
                        BlockListResult listRes = parseBlockList(lines, nextIdx, nextIndent);
                        if (listRes.error != null) {
                            return listRes.error;
                        }
                        lists.put(key, listRes.items);
                        i = listRes.nextIndex;
                        continue;
                    }
                    if (nextIndent > indent) {
                        NestedMapResult mapRes = parseNestedMap(lines, nextIdx, nextIndent);
                        if (mapRes.error != null) {
                            return mapRes.error;
                        }
                        nestedMaps.put(key, mapRes.entries);
                        i = mapRes.nextIndex;
                        continue;
                    }
                }
                scalars.put(key, "");
                i++;
                continue;
            }

            ScalarResult scalarRes = unquoteScalar(valueSpec, key, lineNo);
            if (scalarRes.error != null) {
                return scalarRes.error;
            }
            scalars.put(key, scalarRes.value);
            i++;
        }
        return null;
    }

    private record BlockScalarResult(String value, int nextIndex, @Nullable String error) {
    }

    @NonNull
    private static BlockScalarResult parseBlockScalar(
            @NonNull List<String> lines,
            int startIndex,
            int parentIndent,
            @NonNull String indicator) {
        boolean folded = indicator.charAt(0) == '>';
        char chomp = indicator.length() == 2 ? indicator.charAt(1) : ' ';

        List<String> rawContentLines = new ArrayList<>();
        int blockIndent = -1;
        int idx = startIndex;

        while (idx < lines.size()) {
            String raw = lines.get(idx);
            if (raw.trim().isEmpty()) {
                rawContentLines.add("");
                idx++;
                continue;
            }
            if (hasLeadingTab(raw)) {
                return new BlockScalarResult("", idx, "Illegal tab indentation in block scalar at line " + (idx + 2));
            }
            int indent = countLeadingSpaces(raw);
            if (indent <= parentIndent) {
                break;
            }
            if (blockIndent < 0) {
                blockIndent = indent;
            } else if (indent < blockIndent) {
                return new BlockScalarResult("", idx, "Inconsistent indentation in block scalar at line " + (idx + 2));
            }
            rawContentLines.add(raw.substring(blockIndent));
            idx++;
        }

        // Count and strip trailing empty lines according to YAML chomping mode
        int trailingEmpty = 0;
        int contentEnd = rawContentLines.size();
        while (contentEnd > 0 && rawContentLines.get(contentEnd - 1).isEmpty()) {
            contentEnd--;
            trailingEmpty++;
        }

        StringBuilder out = new StringBuilder();
        if (folded) {
            boolean prevWasBlank = false;
            boolean prevWasMoreIndented = false;
            for (int k = 0; k < contentEnd; k++) {
                String line = rawContentLines.get(k);
                if (line.isEmpty()) {
                    if (out.length() > 0) {
                        out.append('\n');
                    }
                    prevWasBlank = true;
                    prevWasMoreIndented = false;
                } else {
                    boolean moreIndented = !line.isEmpty() && line.charAt(0) == ' ';
                    if (out.length() > 0) {
                        if (prevWasBlank) {
                            // Paragraph break already appended as '\n'
                        } else if (prevWasMoreIndented || moreIndented) {
                            out.append('\n');
                        } else {
                            out.append(' ');
                        }
                    }
                    out.append(line);
                    prevWasBlank = false;
                    prevWasMoreIndented = moreIndented;
                }
            }
        } else {
            for (int k = 0; k < contentEnd; k++) {
                if (k > 0) {
                    out.append('\n');
                }
                out.append(rawContentLines.get(k));
            }
        }

        if (chomp == '+' && out.length() > 0) {
            for (int k = 0; k < trailingEmpty; k++) {
                out.append('\n');
            }
        }
        String result = chomp == '+' ? out.toString() : out.toString().trim();
        return new BlockScalarResult(result, idx, null);
    }

    private record BlockListResult(List<String> items, int nextIndex, @Nullable String error) {
    }

    @NonNull
    private static BlockListResult parseBlockList(
            @NonNull List<String> lines,
            int startIndex,
            int listIndent) {
        List<String> items = new ArrayList<>();
        int idx = startIndex;
        while (idx < lines.size()) {
            String raw = lines.get(idx);
            int lineNo = idx + 2;
            if (isBlankOrComment(raw)) {
                idx++;
                continue;
            }
            if (hasLeadingTab(raw)) {
                return new BlockListResult(List.of(), idx, "Illegal tab indentation in YAML list at line " + lineNo);
            }
            int indent = countLeadingSpaces(raw);
            if (indent < listIndent) {
                break;
            }
            if (indent > listIndent) {
                return new BlockListResult(List.of(), idx, "Unexpected nested list indentation at line " + lineNo);
            }
            String trimmed = raw.trim();
            if (!trimmed.startsWith("- ") && !"-".equals(trimmed)) {
                break;
            }
            String itemRaw = trimmed.length() > 1 ? trimmed.substring(1).trim() : "";
            String cleaned;
            try {
                cleaned = stripInlineComment(itemRaw).trim();
            } catch (IllegalArgumentException ex) {
                return new BlockListResult(List.of(), idx, ex.getMessage() + " at line " + lineNo);
            }
            ScalarResult scalar = unquoteScalar(cleaned, "list-item", lineNo);
            if (scalar.error != null) {
                return new BlockListResult(List.of(), idx, scalar.error);
            }
            if (!scalar.value.isEmpty()) {
                items.add(scalar.value);
            }
            idx++;
        }
        return new BlockListResult(items, idx, null);
    }

    private record NestedMapResult(Map<String, String> entries, int nextIndex, @Nullable String error) {
    }

    @NonNull
    private static NestedMapResult parseNestedMap(
            @NonNull List<String> lines,
            int startIndex,
            int mapIndent) {
        Map<String, String> entries = new LinkedHashMap<>();
        int idx = startIndex;
        while (idx < lines.size()) {
            String raw = lines.get(idx);
            int lineNo = idx + 2;
            if (isBlankOrComment(raw)) {
                idx++;
                continue;
            }
            if (hasLeadingTab(raw)) {
                return new NestedMapResult(Map.of(), idx, "Illegal tab indentation in nested YAML map at line " + lineNo);
            }
            int indent = countLeadingSpaces(raw);
            if (indent < mapIndent) {
                break;
            }
            if (indent > mapIndent) {
                return new NestedMapResult(Map.of(), idx, "Unexpected deep indentation in nested YAML map at line " + lineNo);
            }
            String trimmed = raw.trim();
            int colon = findKeyColon(trimmed);
            if (colon <= 0) {
                return new NestedMapResult(Map.of(), idx, "Malformed nested YAML entry at line " + lineNo + ": '" + trimmed + "'");
            }
            String subKey = trimmed.substring(0, colon).trim();
            if (!KEY_PATTERN.matcher(subKey).matches()) {
                return new NestedMapResult(Map.of(), idx, "Invalid nested YAML key '" + subKey + "' at line " + lineNo);
            }
            String afterColon;
            try {
                afterColon = stripInlineComment(trimmed.substring(colon + 1)).trim();
            } catch (IllegalArgumentException ex) {
                return new NestedMapResult(Map.of(), idx, ex.getMessage() + " at line " + lineNo);
            }
            if (afterColon.startsWith("[")) {
                InlineArrayResult arr = parseInlineArray(afterColon, subKey, lineNo);
                if (arr.error != null) {
                    return new NestedMapResult(Map.of(), idx, arr.error);
                }
                entries.put(subKey, String.join(", ", arr.items));
            } else {
                ScalarResult scalar = unquoteScalar(afterColon, subKey, lineNo);
                if (scalar.error != null) {
                    return new NestedMapResult(Map.of(), idx, scalar.error);
                }
                entries.put(subKey, scalar.value);
            }
            idx++;
        }
        return new NestedMapResult(entries, idx, null);
    }

    private record InlineArrayResult(List<String> items, @Nullable String error) {
    }

    @NonNull
    private static InlineArrayResult parseInlineArray(
            @NonNull String raw,
            @NonNull String key,
            int lineNo) {
        if (!raw.endsWith("]")) {
            return new InlineArrayResult(List.of(), "Unclosed inline YAML array for key '" + key + "' at line " + lineNo);
        }
        String inner = raw.substring(1, raw.length() - 1).trim();
        if (inner.isEmpty()) {
            return new InlineArrayResult(List.of(), null);
        }
        List<String> items = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean escaped = false;

        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (quote != 0) {
                token.append(c);
                if (quote == '"' && escaped) {
                    escaped = false;
                } else if (quote == '"' && c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    if (quote == '\'' && i + 1 < inner.length() && inner.charAt(i + 1) == '\'') {
                        token.append('\'');
                        i++;
                    } else {
                        quote = 0;
                    }
                }
            } else {
                if (c == '"' || c == '\'') {
                    quote = c;
                    token.append(c);
                } else if (c == ',') {
                    ScalarResult res = unquoteScalar(token.toString().trim(), key, lineNo);
                    if (res.error != null) {
                        return new InlineArrayResult(List.of(), res.error);
                    }
                    if (!res.value.isEmpty()) {
                        items.add(res.value);
                    }
                    token.setLength(0);
                } else {
                    token.append(c);
                }
            }
        }
        if (quote != 0) {
            return new InlineArrayResult(List.of(), "Unterminated quoted element in inline array '" + key + "' at line " + lineNo);
        }
        String last = token.toString().trim();
        if (!last.isEmpty()) {
            ScalarResult res = unquoteScalar(last, key, lineNo);
            if (res.error != null) {
                return new InlineArrayResult(List.of(), res.error);
            }
            if (!res.value.isEmpty()) {
                items.add(res.value);
            }
        }
        return new InlineArrayResult(items, null);
    }

    private record ScalarResult(String value, @Nullable String error) {
    }

    @NonNull
    private static ScalarResult unquoteScalar(
            @NonNull String raw,
            @NonNull String key,
            int lineNo) {
        if (raw.isEmpty()) {
            return new ScalarResult("", null);
        }
        char first = raw.charAt(0);
        if (first == '"') {
            if (raw.length() < 2 || raw.charAt(raw.length() - 1) != '"') {
                return new ScalarResult("", "Unterminated double-quoted string for key '" + key + "' at line " + lineNo);
            }
            String inner = raw.substring(1, raw.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            boolean escaped = false;
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (escaped) {
                    switch (c) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case '\\' -> sb.append('\\');
                        case '"' -> sb.append('"');
                        default -> {
                            sb.append('\\').append(c);
                        }
                    }
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return new ScalarResult("", "Unescaped quote in double-quoted string for key '" + key + "' at line " + lineNo);
                } else {
                    sb.append(c);
                }
            }
            if (escaped) {
                return new ScalarResult("", "Trailing escape in double-quoted string for key '" + key + "' at line " + lineNo);
            }
            return new ScalarResult(sb.toString(), null);
        }
        if (first == '\'') {
            if (raw.length() < 2 || raw.charAt(raw.length() - 1) != '\'') {
                return new ScalarResult("", "Unterminated single-quoted string for key '" + key + "' at line " + lineNo);
            }
            String inner = raw.substring(1, raw.length() - 1);
            return new ScalarResult(inner.replace("''", "'"), null);
        }
        return new ScalarResult(raw, null);
    }

    @NonNull
    private static String stripInlineComment(@NonNull String raw) {
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (quote == '"' && escaped) {
                    escaped = false;
                } else if (quote == '"' && c == '\\') {
                    escaped = true;
                } else if (c == quote) {
                    if (quote == '\'' && i + 1 < raw.length() && raw.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
            } else {
                if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '#' && (i == 0 || Character.isWhitespace(raw.charAt(i - 1)))) {
                    return raw.substring(0, i);
                }
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unterminated quoted YAML value");
        }
        return raw;
    }

    @NonNull
    private static List<String> resolveListField(
            @NonNull Map<String, List<String>> lists,
            @NonNull Map<String, String> scalars,
            @NonNull String primaryKey,
            @Nullable String aliasKey) {
        List<String> found = lists.get(primaryKey);
        if (found != null) {
            return found;
        }
        if (aliasKey != null && lists.containsKey(aliasKey)) {
            return lists.get(aliasKey);
        }
        String scalarVal = scalars.get(primaryKey);
        if (scalarVal == null && aliasKey != null) {
            scalarVal = scalars.get(aliasKey);
        }
        if (scalarVal != null && !scalarVal.isBlank()) {
            return List.of(scalarVal.trim());
        }
        return List.of();
    }

    @NonNull
    private static String extractBody(@NonNull String[] allLines, int startIndex) {
        int first = startIndex;
        while (first < allLines.length && allLines[first].trim().isEmpty()) {
            first++;
        }
        if (first >= allLines.length) {
            return "";
        }
        int last = allLines.length - 1;
        while (last >= first && allLines[last].trim().isEmpty()) {
            last--;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = first; i <= last; i++) {
            if (i > first) {
                sb.append('\n');
            }
            sb.append(allLines[i]);
        }
        return sb.toString();
    }

    private static boolean isOpeningDelimiter(@NonNull String line) {
        return "---".equals(line.trim());
    }

    private static boolean isClosingDelimiter(@NonNull String line) {
        String trimmed = line.trim();
        return "---".equals(trimmed) || "...".equals(trimmed);
    }

    private static boolean isBlankOrComment(@NonNull String line) {
        String trimmed = line.trim();
        return trimmed.isEmpty() || trimmed.startsWith("#");
    }

    private static boolean hasLeadingTab(@NonNull String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\t') {
                return true;
            }
            if (c != ' ') {
                return false;
            }
        }
        return false;
    }

    private static int countLeadingSpaces(@NonNull String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static int findKeyColon(@NonNull String trimmedLine) {
        for (int i = 0; i < trimmedLine.length(); i++) {
            if (trimmedLine.charAt(i) == ':') {
                if (i + 1 == trimmedLine.length() || Character.isWhitespace(trimmedLine.charAt(i + 1))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean isBlockScalarIndicator(@NonNull String valueSpec) {
        return ">".equals(valueSpec)
                || ">-".equals(valueSpec)
                || ">+".equals(valueSpec)
                || "|".equals(valueSpec)
                || "|-".equals(valueSpec)
                || "|+".equals(valueSpec);
    }

    private static int nextSignificantLine(@NonNull List<String> lines, int startIndex) {
        for (int i = startIndex; i < lines.size(); i++) {
            if (!isBlankOrComment(lines.get(i))) {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String firstNonBlank(@Nullable String a, @Nullable String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }
}
