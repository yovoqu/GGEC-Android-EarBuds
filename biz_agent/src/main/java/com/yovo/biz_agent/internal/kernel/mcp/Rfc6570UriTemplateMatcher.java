package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 21 RFC 6570 Level 1–4 URI 模板解析、匹配与展开器。
 * <p>完整支持全部标准操作符：
 * <ul>
 *   <li>Level 1 简单变量：{@code calendar://events/{date}}、{@code item://{a,b}}</li>
 *   <li>Level 2 保留字符与片段展开：{@code docs://{+path}}、{@code manual://guide{#section}}</li>
 *   <li>Level 3 标签/路径/矩阵/查询/继续展开：{@code {.ext}}、{@code {/path}}、{@code {;k}}、{@code {?a,b}}、{@code {&c,d}}</li>
 *   <li>Level 4 修饰符：explode {@code *}（展开列表/多值参数）与前缀截断 {@code :maxLen}</li>
 * </ul>
 */
public final class Rfc6570UriTemplateMatcher {

    private enum Operator {
        SIMPLE('\0', "", ",", false, false),
        RESERVED('+', "", ",", false, true),
        FRAGMENT('#', "#", ",", false, true),
        LABEL('.', ".", ".", false, false),
        PATH('/', "/", "/", false, false),
        MATRIX(';', ";", ";", true, false),
        QUERY('?', "?", "&", true, false),
        CONTINUATION('&', "&", "&", true, false);

        final char symbol;
        final String prefix;
        final String separator;
        final boolean named;
        final boolean allowReserved;

        Operator(char symbol, String prefix, String separator, boolean named, boolean allowReserved) {
            this.symbol = symbol;
            this.prefix = prefix;
            this.separator = separator;
            this.named = named;
            this.allowReserved = allowReserved;
        }
    }

    private record VarSpec(@NonNull String name, boolean explode, int maxLength) {
    }

    private sealed interface Token {
        record Literal(@NonNull String text) implements Token {
        }

        record Expression(@NonNull Operator operator, @NonNull List<VarSpec> variables) implements Token {
        }
    }

    private final String template;
    private final List<Token> tokens;
    private final List<String> variableNames;
    private final Pattern matchPattern;

    private Rfc6570UriTemplateMatcher(
            @NonNull String template,
            @NonNull List<Token> tokens,
            @NonNull List<String> variableNames,
            @NonNull Pattern matchPattern) {
        this.template = template;
        this.tokens = List.copyOf(tokens);
        this.variableNames = List.copyOf(variableNames);
        this.matchPattern = matchPattern;
    }

    @NonNull
    public static Rfc6570UriTemplateMatcher compile(@NonNull String template) {
        Objects.requireNonNull(template, "template");
        if (template.isBlank()) {
            throw new IllegalArgumentException("URI template must not be blank");
        }

        List<Token> tokens = new ArrayList<>();
        List<String> varNames = new ArrayList<>();
        StringBuilder regex = new StringBuilder("^");
        int len = template.length();
        int idx = 0;

        while (idx < len) {
            int open = template.indexOf('{', idx);
            if (open < 0) {
                String literal = template.substring(idx);
                tokens.add(new Token.Literal(literal));
                regex.append(Pattern.quote(literal));
                break;
            }
            if (open > idx) {
                String literal = template.substring(idx, open);
                tokens.add(new Token.Literal(literal));
                regex.append(Pattern.quote(literal));
            }
            int close = template.indexOf('}', open + 1);
            if (close < 0) {
                throw new IllegalArgumentException("Unclosed expression in URI template: " + template);
            }
            String exprBody = template.substring(open + 1, close).trim();
            if (exprBody.isEmpty()) {
                throw new IllegalArgumentException("Empty expression in URI template: " + template);
            }

            Operator operator = parseOperator(exprBody.charAt(0));
            if (operator != Operator.SIMPLE) {
                exprBody = exprBody.substring(1);
            }

            String[] rawVars = exprBody.split(",");
            List<VarSpec> exprVars = new ArrayList<>(rawVars.length);
            for (String raw : rawVars) {
                VarSpec spec = parseVarSpec(raw.trim(), template);
                exprVars.add(spec);
                varNames.add(spec.name());
            }
            tokens.add(new Token.Expression(operator, List.copyOf(exprVars)));
            appendExpressionRegex(regex, operator, exprVars);

            idx = close + 1;
        }

        regex.append('$');
        return new Rfc6570UriTemplateMatcher(
                template,
                tokens,
                varNames,
                Pattern.compile(regex.toString()));
    }

    @NonNull
    private static Operator parseOperator(char first) {
        return switch (first) {
            case '+' -> Operator.RESERVED;
            case '#' -> Operator.FRAGMENT;
            case '.' -> Operator.LABEL;
            case '/' -> Operator.PATH;
            case ';' -> Operator.MATRIX;
            case '?' -> Operator.QUERY;
            case '&' -> Operator.CONTINUATION;
            default -> Operator.SIMPLE;
        };
    }

    @NonNull
    private static VarSpec parseVarSpec(@NonNull String raw, @NonNull String template) {
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("Invalid variable in URI template: " + template);
        }
        boolean explode = false;
        int maxLength = -1;
        String name = raw;
        if (name.endsWith("*")) {
            explode = true;
            name = name.substring(0, name.length() - 1);
        } else {
            int colon = name.indexOf(':');
            if (colon >= 0) {
                String lenPart = name.substring(colon + 1);
                name = name.substring(0, colon);
                try {
                    maxLength = Integer.parseInt(lenPart);
                    if (maxLength <= 0 || maxLength > 9999) {
                        throw new IllegalArgumentException("Invalid prefix length in URI template: " + template);
                    }
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Invalid prefix length in URI template: " + template, ex);
                }
            }
        }
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Invalid variable name in URI template: " + template);
        }
        return new VarSpec(name, explode, maxLength);
    }

    private static void appendExpressionRegex(
            @NonNull StringBuilder regex,
            @NonNull Operator operator,
            @NonNull List<VarSpec> exprVars) {
        if (!operator.prefix.isEmpty()) {
            regex.append(Pattern.quote(operator.prefix));
        }
        for (int v = 0; v < exprVars.size(); v++) {
            VarSpec spec = exprVars.get(v);
            if (v > 0) {
                regex.append(Pattern.quote(operator.separator));
            }
            if (operator.named) {
                regex.append(Pattern.quote(spec.name())).append('=');
            }
            String valueClass = switch (operator) {
                case SIMPLE -> exprVars.size() > 1 ? "([^/?#&,]+)" : "([^/?#]+)";
                case RESERVED -> exprVars.size() > 1 ? "([^#,]+)" : "([^#]+)";
                case FRAGMENT -> exprVars.size() > 1 ? "([^,]+)" : "(.+)";
                case LABEL -> spec.explode() ? "([^/?#]+)" : "([^/?#.,]+)";
                case PATH -> spec.explode() ? "([^?#]+)" : "([^/?#]+)";
                case MATRIX -> spec.explode() ? "([^?#]+)" : "([^/?#;]+)";
                case QUERY, CONTINUATION -> spec.explode() ? "([^#]+)" : "([^&#]+)";
            };
            regex.append(valueClass);
        }
    }

    @NonNull
    public String template() {
        return template;
    }

    @NonNull
    public List<String> variableNames() {
        return variableNames;
    }

    public boolean matches(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        return matchPattern.matcher(uri).matches();
    }

    @Nullable
    public Map<String, String> match(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        Matcher matcher = matchPattern.matcher(uri);
        if (!matcher.matches()) {
            return null;
        }
        Map<String, String> bindings = new LinkedHashMap<>();
        for (int i = 0; i < variableNames.size(); i++) {
            String raw = matcher.group(i + 1);
            bindings.put(variableNames.get(i), raw != null ? percentDecode(raw) : "");
        }
        return Collections.unmodifiableMap(bindings);
    }

    @NonNull
    public String expand(@NonNull Map<String, String> variables) {
        Objects.requireNonNull(variables, "variables");
        Map<String, List<String>> listMap = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            if (entry.getValue() != null) {
                listMap.put(entry.getKey(), List.of(entry.getValue()));
            }
        }
        return expandValues(listMap);
    }

    /** Level 4 扩展展开入口：支持多值列表与 {@code *} explode 修饰符。 */
    @NonNull
    public String expandValues(@NonNull Map<String, List<String>> variables) {
        Objects.requireNonNull(variables, "variables");
        StringBuilder out = new StringBuilder();
        for (Token token : tokens) {
            if (token instanceof Token.Literal lit) {
                out.append(lit.text());
            } else if (token instanceof Token.Expression expr) {
                Operator op = expr.operator();
                List<String> rendered = new ArrayList<>();
                for (VarSpec spec : expr.variables()) {
                    List<String> rawList = variables.get(spec.name());
                    if (rawList == null || rawList.isEmpty()) {
                        continue;
                    }
                    if (spec.explode() && rawList.size() > 1) {
                        for (String item : rawList) {
                            String enc = encodeValue(applyMaxLen(item, spec.maxLength()), op);
                            rendered.add(op.named ? formatNamedItem(spec.name(), enc, op) : enc);
                        }
                    } else if (rawList.size() > 1) {
                        StringBuilder joined = new StringBuilder();
                        for (int i = 0; i < rawList.size(); i++) {
                            if (i > 0) {
                                joined.append(',');
                            }
                            joined.append(encodeValue(applyMaxLen(rawList.get(i), spec.maxLength()), op));
                        }
                        rendered.add(op.named
                                ? formatNamedItem(spec.name(), joined.toString(), op)
                                : joined.toString());
                    } else {
                        String single = rawList.get(0);
                        if (single == null) {
                            continue;
                        }
                        String enc = encodeValue(applyMaxLen(single, spec.maxLength()), op);
                        rendered.add(op.named ? formatNamedItem(spec.name(), enc, op) : enc);
                    }
                }
                if (!rendered.isEmpty()) {
                    out.append(op.prefix);
                    for (int i = 0; i < rendered.size(); i++) {
                        if (i > 0) {
                            out.append(op.separator);
                        }
                        out.append(rendered.get(i));
                    }
                }
            }
        }
        return out.toString();
    }

    @NonNull
    private static String applyMaxLen(@NonNull String value, int maxLength) {
        if (maxLength > 0 && value.length() > maxLength) {
            return value.substring(0, maxLength);
        }
        return value;
    }

    @NonNull
    private static String formatNamedItem(@NonNull String name, @NonNull String encodedValue, @NonNull Operator op) {
        if (encodedValue.isEmpty() && op == Operator.MATRIX) {
            return name;
        }
        return name + "=" + encodedValue;
    }

    @NonNull
    private static String encodeValue(@NonNull String value, @NonNull Operator operator) {
        boolean allowReserved = operator.allowReserved;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (isUnreserved(c) || (allowReserved && isReserved(c))) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(HEX[(c >>> 4) & 0x0F]);
                sb.append(HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    @NonNull
    private static String percentDecode(@NonNull String encoded) {
        int len = encoded.length();
        byte[] buf = new byte[len];
        int pos = 0;
        for (int i = 0; i < len; i++) {
            char ch = encoded.charAt(i);
            if (ch == '%' && i + 2 < len) {
                int hi = hexValue(encoded.charAt(i + 1));
                int lo = hexValue(encoded.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    buf[pos++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            if (ch < 0x80) {
                buf[pos++] = (byte) ch;
            } else {
                byte[] utf8 = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
                if (pos + utf8.length > buf.length) {
                    byte[] grown = new byte[Math.max(buf.length * 2, pos + utf8.length)];
                    System.arraycopy(buf, 0, grown, 0, pos);
                    buf = grown;
                }
                System.arraycopy(utf8, 0, buf, pos, utf8.length);
                pos += utf8.length;
            }
        }
        return new String(buf, 0, pos, StandardCharsets.UTF_8);
    }

    private static boolean isUnreserved(int c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '.' || c == '_' || c == '~';
    }

    private static boolean isReserved(int c) {
        return c == ':' || c == '/' || c == '?' || c == '#' || c == '[' || c == ']' || c == '@'
                || c == '!' || c == '$' || c == '&' || c == '\'' || c == '(' || c == ')'
                || c == '*' || c == '+' || c == ',' || c == ';' || c == '=';
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        return -1;
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
}
