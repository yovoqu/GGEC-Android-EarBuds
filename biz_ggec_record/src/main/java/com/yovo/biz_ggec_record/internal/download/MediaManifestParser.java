package com.yovo.biz_ggec_record.internal.download;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 解析设备下发的 {@code .media_manifest.json}，只取 {@code audios[]}（AI 吊坠/会议录音）。
 *
 * <p>不依赖 org.json：用轻量扫描定位 {@code "audios"} 数组，再对每个元素复用 {@link JsonLite}
 * 解扁平对象。对文档示例中 {@code sports} 后缺逗号等书写瑕疵也能容错——只截取 audios 片段，
 * 不要求整份 JSON 严格合法。</p>
 */
public final class MediaManifestParser {

    private MediaManifestParser() {
    }

    /** audios 数组中的一条录音。字段缺失用空串 / 0 兜底。 */
    public record AudioItem(String filename, String url, double duration, String size) {
    }

    /** 解析 audios；找不到数组或为空时返回空列表（不抛异常）。 */
    public static List<AudioItem> parseAudios(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        String array = extractArray(json, "audios");
        if (array == null) {
            return Collections.emptyList();
        }
        List<AudioItem> out = new ArrayList<>();
        for (String obj : splitObjects(array)) {
            Map<String, String> m = JsonLite.flatObject(obj);
            String url = JsonLite.getString(m, "url", "");
            String filename = JsonLite.getString(m, "filename", "");
            if (url.isEmpty() && filename.isEmpty()) {
                continue;
            }
            out.add(new AudioItem(
                    filename,
                    url,
                    parseDouble(JsonLite.getString(m, "duration", "0")),
                    JsonLite.getString(m, "size", "")));
        }
        return out;
    }

    /** 返回 key 对应数组的内部文本（不含首尾方括号）；找不到返回 null。 */
    private static String extractArray(String json, String key) {
        String needle = '"' + key + '"';
        int k = json.indexOf(needle);
        if (k < 0) {
            return null;
        }
        int i = k + needle.length();
        int n = json.length();
        while (i < n && json.charAt(i) != '[') {
            i++;
        }
        if (i >= n) {
            return null;
        }
        int start = i + 1;
        int depth = 1;
        boolean inString = false;
        boolean escaped = false;
        for (int p = start; p < n; p++) {
            char c = json.charAt(p);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return json.substring(start, p);
                }
            }
        }
        return null;
    }

    /** 把数组内部文本按顶层对象拆分（字符串内的花括号不计）。 */
    private static List<String> splitObjects(String arrayContent) {
        List<String> objects = new ArrayList<>();
        int n = arrayContent.length();
        int i = 0;
        while (i < n) {
            if (arrayContent.charAt(i) != '{') {
                i++;
                continue;
            }
            int start = i;
            int depth = 0;
            boolean inString = false;
            boolean escaped = false;
            for (int p = i; p < n; p++) {
                char c = arrayContent.charAt(p);
                if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (c == '\\') {
                        escaped = true;
                    } else if (c == '"') {
                        inString = false;
                    }
                    continue;
                }
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        objects.add(arrayContent.substring(start, p + 1));
                        i = p + 1;
                        break;
                    }
                }
            }
            if (depth != 0) {
                // 没有配对的右括号，放弃剩余内容
                break;
            }
        }
        return objects;
    }

    private static double parseDouble(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }
}
