package com.yovo.biz_ggec_cg.internal.center.protocol;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tiny dependency-free reader for FLAT JSON objects, used to decode GlassInfo/GlassStorage style
 * payloads without pulling a JSON library into the protocol core. Supports string, number, boolean
 * and null values at the top level only. Nested structures are not interpreted (returned as raw).
 */
public final class JsonLite {

    private JsonLite() {
    }

    public static Map<String, String> flatObject(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) {
            return out;
        }
        int n = json.length();
        int i = 0;
        while (i < n && json.charAt(i) != '{') {
            i++;
        }
        i++;
        while (i < n) {
            char c = json.charAt(i);
            if (c == '}') {
                break;
            }
            if (c == ',' || Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c != '"') {
                i++;
                continue;
            }
            int[] keyEnd = new int[1];
            String key = readString(json, i, keyEnd);
            i = keyEnd[0];
            while (i < n && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ':')) {
                i++;
            }
            int[] valEnd = new int[1];
            String value;
            if (i < n && json.charAt(i) == '"') {
                value = readString(json, i, valEnd);
                i = valEnd[0];
            } else {
                int start = i;
                while (i < n && json.charAt(i) != ',' && json.charAt(i) != '}') {
                    i++;
                }
                value = json.substring(start, i).trim();
            }
            out.put(key, value);
        }
        return out;
    }

    public static String getString(Map<String, String> map, String key, String fallback) {
        String v = map.get(key);
        return v == null ? fallback : v;
    }

    public static long getLong(Map<String, String> map, String key, long fallback) {
        String v = map.get(key);
        if (v == null || v.isEmpty() || "null".equals(v)) {
            return fallback;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static int getInt(Map<String, String> map, String key, int fallback) {
        return (int) getLong(map, key, fallback);
    }

    private static String readString(String json, int startQuote, int[] endOut) {
        StringBuilder sb = new StringBuilder();
        int i = startQuote + 1;
        int n = json.length();
        while (i < n) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char next = json.charAt(i + 1);
                switch (next) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    default: sb.append(next); break;
                }
                i += 2;
                continue;
            }
            if (c == '"') {
                endOut[0] = i + 1;
                return sb.toString();
            }
            sb.append(c);
            i++;
        }
        endOut[0] = n;
        return sb.toString();
    }
}
