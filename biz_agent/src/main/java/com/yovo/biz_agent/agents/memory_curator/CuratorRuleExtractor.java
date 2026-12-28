package com.yovo.biz_agent.agents.memory_curator;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 包级私有规则抽取器（严格遵守 agents/memory_curator 仅暴露 1 个 public *Plugin 且零引用 internal.* 的架构边界）。
 */
final class CuratorRuleExtractor {

    record ExtractedBatch(
            @NonNull List<MemoryFact> candidates,
            @NonNull List<String> userCoreAdditions,
            @NonNull List<String> activeContextAdditions) {
    }

    private static final Pattern CN_LIVES_IN = Pattern.compile("(?:我(?:现在)?(?:住在|搬到|搬去|定居在)|住在)\\s*([\\p{IsHan}A-Za-z0-9·-]{2,20})");
    private static final Pattern EN_LIVES_IN = Pattern.compile("(?i)\\b(?:i\\s+(?:currently\\s+)?live\\s+in|i\\s+moved\\s+to)\\s+([A-Za-z][A-Za-z\\s-]{1,28})");
    private static final Pattern CN_NAME = Pattern.compile("(?:我叫|我的名字是)\\s*([\\p{IsHan}A-Za-z0-9_-]{1,20})");
    private static final Pattern EN_NAME = Pattern.compile("(?i)\\b(?:my\\s+name\\s+is|call\\s+me)\\s+([A-Za-z][A-Za-z\\s'-]{1,24})");

    private CuratorRuleExtractor() {
    }

    @NonNull
    static ExtractedBatch extract(@NonNull List<MemoryEpisode> episodes, long nowMs) {
        List<MemoryFact> candidates = new ArrayList<>();
        Set<String> userCore = new LinkedHashSet<>();
        Set<String> activeContext = new LinkedHashSet<>();
        Set<String> seen = new LinkedHashSet<>();

        for (MemoryEpisode ep : episodes) {
            if (!"user".equalsIgnoreCase(ep.role())) {
                continue;
            }
            String text = ep.content().trim();
            if (text.length() < 4 || text.length() > 320) {
                continue;
            }
            long validFrom = ep.createdAtMs() > 0L ? ep.createdAtMs() : nowMs;
            boolean matched = false;

            String city = match1(CN_LIVES_IN, text);
            if (city == null) {
                city = match1(EN_LIVES_IN, text);
            }
            if (city != null) {
                city = cleanTail(city);
                if (!city.isEmpty()) {
                    addFact(candidates, seen, MemoryCategory.PROFILE, "User Location",
                            "User lives in " + city, "user", "lives_in", city,
                            0.90, 0.85, List.of("curated", "profile", "location"), ep.id(), validFrom, nowMs);
                    userCore.add("Lives in " + city);
                    matched = true;
                }
            }

            String name = match1(CN_NAME, text);
            if (name == null) {
                name = match1(EN_NAME, text);
            }
            if (name != null) {
                name = cleanTail(name);
                if (!name.isEmpty()) {
                    addFact(candidates, seen, MemoryCategory.PROFILE, "User Name",
                            "User's name is " + name, "user", "name", name,
                            0.92, 0.88, List.of("curated", "profile", "identity"), ep.id(), validFrom, nowMs);
                    userCore.add("Name: " + name);
                    matched = true;
                }
            }

            if (isProcedural(text)) {
                String slot = inferProceduralSlot(text);
                addFact(candidates, seen, MemoryCategory.PROCEDURAL, "Procedural Rule",
                        text, "user", slot, text,
                        0.88, 0.90, List.of("curated", "procedural"), ep.id(), validFrom, nowMs);
                userCore.add("Rule: " + clip(text, 80));
                matched = true;
            }

            if (!matched && isDurablePreferenceOrFact(text)) {
                String lower = text.toLowerCase(Locale.ROOT);
                MemoryCategory cat = (lower.contains("记住") || lower.contains("remember that"))
                        ? MemoryCategory.FACT : MemoryCategory.PREFERENCE;
                String pred = inferPrefSlot(lower);
                addFact(candidates, seen, cat, clip(text, 32), text,
                        "user", pred, text,
                        0.80, 0.78, List.of("curated", cat.name().toLowerCase(Locale.ROOT)), ep.id(), validFrom, nowMs);
                if (cat == MemoryCategory.PREFERENCE) {
                    userCore.add(clip(text, 80));
                }
            }
        }
        return new ExtractedBatch(List.copyOf(candidates), List.copyOf(userCore), List.copyOf(activeContext));
    }

    private static void addFact(
            List<MemoryFact> out,
            Set<String> seen,
            MemoryCategory category,
            String title,
            String content,
            String subject,
            String predicate,
            String objectValue,
            double confidence,
            double importance,
            List<String> tags,
            String episodeId,
            long validFromMs,
            long nowMs) {
        String key = (subject + "|" + predicate + "|" + objectValue).toLowerCase(Locale.ROOT);
        if (!seen.add(key)) {
            return;
        }
        out.add(new MemoryFact(
                "fact_cur_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                MemoryScope.GLOBAL,
                category,
                title,
                content,
                tags,
                List.of(),
                confidence,
                importance,
                0,
                nowMs,
                episodeId,
                null,
                null,
                MemoryStatus.ACTIVE,
                nowMs,
                nowMs,
                subject,
                predicate,
                objectValue,
                1,
                BiTemporalSpan.activeFrom(validFromMs, nowMs),
                FactLifecycleState.CANDIDATE,
                null,
                0,
                List.of(episodeId)));
    }

    private static boolean isProcedural(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("以后不要") || lower.contains("以后请") || lower.contains("以后回答")
                || lower.contains("以后回复") || lower.contains("请总是") || lower.contains("不要在")
                || lower.contains("from now on") || lower.contains("always reply")
                || lower.contains("never interrupt") || lower.contains("don't use");
    }

    private static boolean isDurablePreferenceOrFact(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("我喜欢") || lower.contains("我不喜欢") || lower.contains("记住")
                || lower.contains("我是") || lower.contains("习惯") || lower.contains("偏好")
                || lower.contains("i prefer") || lower.contains("remember that")
                || lower.contains("my name is") || lower.contains("i usually");
    }

    private static String inferProceduralSlot(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("简短") || lower.contains("回复") || lower.contains("reply") || lower.contains("concise")) {
            return "procedural_reply_style";
        }
        if (lower.contains("开会") || lower.contains("meeting") || lower.contains("打扰") || lower.contains("interrupt")) {
            return "procedural_interruption_policy";
        }
        return "procedural_rule_" + Integer.toHexString(Math.abs(lower.hashCode()) % 4096);
    }

    private static String inferPrefSlot(@NonNull String lower) {
        if (lower.contains("咖啡") || lower.contains("coffee") || lower.contains("茶") || lower.contains("喝")) {
            return "prefers_drink";
        }
        if (lower.contains("吃") || lower.contains("菜") || lower.contains("food")) {
            return "prefers_food";
        }
        return "preference_" + Integer.toHexString(Math.abs(lower.hashCode()) % 4096);
    }

    private static String match1(@NonNull Pattern p, @NonNull String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String cleanTail(@NonNull String raw) {
        String trimmed = raw.trim().replaceAll("[了呢吧啊呀。.,!！?？;；]+$", "").trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '，' || c == ',' || c == '。' || c == '.' || c == '\n') {
                return trimmed.substring(0, i).trim();
            }
        }
        return trimmed;
    }

    private static String clip(@NonNull String text, int maxLen) {
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
