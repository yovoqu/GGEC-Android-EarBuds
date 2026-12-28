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
 * 纯 Java 21 RFC 6570 Level 1 / Level 2 URI 模板解析、匹配与展开器。
 * <p>支持：
 * <ul>
 *   <li>Level 1 简单变量：{@code calendar://events/{date}}、{@code item://{a,b}}</li>
 *   <li>Level 2 保留字符展开：{@code docs://{+path}}</li>
 *   <li>Level 2 片段展开：{@code manual://guide{#section}}</li>
 * </ul>
 */
public final class Rfc6570UriTemplateMatcher {

    private enum Operator {
        SIMPLE('\0'),
        RESERVED('+'),
        FRAGMENT('#');

        final char symbol;

        Operator(char symbol) {
            this.symbol = symbol;
        }
    }

    private sealed interface Token {
        record Literal(@NonNull String text) implements Token {
        }

        record Expression(@NonNull Operator operator, @NonNull List<String> variables) implements Token {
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

            Operator operator = Operator.SIMPLE;
            char first = exprBody.charAt(0);
            if (first == '+') {
                operator = Operator.RESERVED;
                exprBody = exprBody.substring(1);
            } else if (first == '#') {
                operator = Operator.FRAGMENT;
                exprBody = exprBody.substring(1);
            }

            String[] rawVars = exprBody.split(",");
            List<String> exprVars = new ArrayList<>(rawVars.length);
            for (String raw : rawVars) {
                String name = raw.trim();
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("Invalid variable in URI template: " + template);
                }
                exprVars.add(name);
                varNames.add(name);
            }
            tokens.add(new Token.Expression(operator, List.copyOf(exprVars)));

            if (operator == Operator.FRAGMENT) {
                regex.append('#');
            }
            for (int v = 0; v < exprVars.size(); v++) {
                if (v > 0) {
                    regex.append(',');
                }
                if (operator == Operator.SIMPLE) {
                    regex.append(exprVars.size() > 1 ? "([^/?#&,]+)" : "([^/?#]+)");
                } else if (operator == Operator.RESERVED) {
                    regex.append(exprVars.size() > 1 ? "([^#,]+)" : "([^#]+)");
                } else {
                    regex.append(exprVars.size() > 1 ? "([^,]+)" : "(.+)");
                }
            }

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
        StringBuilder out = new StringBuilder();
        for (Token token : tokens) {
            if (token instanceof Token.Literal lit) {
                out.append(lit.text());
            } else if (token instanceof Token.Expression expr) {
                List<String> values = new ArrayList<>();
                for (String varName : expr.variables()) {
                    String val = variables.get(varName);
                    if (val != null) {
                        values.add(encodeValue(val, expr.operator()));
                    }
                }
                if (!values.isEmpty()) {
                    if (expr.operator() == Operator.FRAGMENT) {
                        out.append('#');
                    }
                    for (int i = 0; i < values.size(); i++) {
                        if (i > 0) {
                            out.append(',');
                        }
                        out.append(values.get(i));
                    }
                }
            }
        }
        return out.toString();
    }

    @NonNull
    private static String encodeValue(@NonNull String value, @NonNull Operator operator) {
        boolean allowReserved = (operator == Operator.RESERVED || operator == Operator.FRAGMENT);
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
