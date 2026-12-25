package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 中英文混合分词器（纯 Java，零三方依赖）：
 * - 拉丁/数字词元转小写并按非字母数字切分
 * - CJK 汉字生成 Unigram + Bigram，兼顾精确单字与词组召回
 */
public final class HybridTokenizer {

    private HybridTokenizer() {
    }

    @NonNull
    public static List<String> tokenize(@NonNull String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder latin = new StringBuilder();
        StringBuilder cjkRun = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                flushLatin(latin, tokens);
                cjkRun.append(c);
            } else if (Character.isLetterOrDigit(c)) {
                flushCjk(cjkRun, tokens);
                latin.append(Character.toLowerCase(c));
            } else {
                flushLatin(latin, tokens);
                flushCjk(cjkRun, tokens);
            }
        }
        flushLatin(latin, tokens);
        flushCjk(cjkRun, tokens);
        return tokens;
    }

    private static void flushLatin(StringBuilder latin, List<String> tokens) {
        if (latin.length() > 0) {
            String word = latin.toString().toLowerCase(Locale.ROOT);
            if (word.length() >= 2 || Character.isDigit(word.charAt(0))) {
                tokens.add(word);
            }
            latin.setLength(0);
        }
    }

    private static void flushCjk(StringBuilder cjk, List<String> tokens) {
        int len = cjk.length();
        if (len == 0) {
            return;
        }
        for (int i = 0; i < len; i++) {
            tokens.add(String.valueOf(cjk.charAt(i)));
            if (i + 1 < len) {
                tokens.add(cjk.substring(i, i + 2));
            }
        }
        cjk.setLength(0);
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }
}
