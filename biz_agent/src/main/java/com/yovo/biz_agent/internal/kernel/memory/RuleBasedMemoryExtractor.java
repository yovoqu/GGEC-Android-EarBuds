package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 增强型离线规则结构化记忆抽取器（纯 Java 21）：
 * 当 LLM 离线或未配置时，从用户对话情景中提取带双时态实体三元组的语义事实、程序性行为约束（PROCEDURAL）与 Core Block 增量。
 */
public final class RuleBasedMemoryExtractor {

    public record ExtractionBatch(
            @NonNull List<MemoryFact> candidateFacts,
            @NonNull List<KnowledgeRelation> relations,
            @NonNull Map<String, List<String>> coreBlockAdditions) {
    }

    private static final Pattern CN_LIVES_IN = Pattern.compile("(?:我(?:现在)?(?:住在|搬到|搬去|定居在)|住在)\\s*([\\p{IsHan}A-Za-z0-9·-]{2,20})");
    private static final Pattern EN_LIVES_IN = Pattern.compile("(?i)\\b(?:i\\s+(?:currently\\s+)?live\\s+in|i\\s+moved\\s+to|i\\s+relocated\\s+to)\\s+([A-Za-z][A-Za-z\\s-]{1,28})");
    private static final Pattern CN_NAME = Pattern.compile("(?:我叫|我的名字是)\\s*([\\p{IsHan}A-Za-z0-9_-]{1,20})");
    private static final Pattern EN_NAME = Pattern.compile("(?i)\\b(?:my\\s+name\\s+is|call\\s+me)\\s+([A-Za-z][A-Za-z\\s'-]{1,24})");
    private static final Pattern CN_WORKS_AT = Pattern.compile("我在\\s*([\\p{IsHan}A-Za-z0-9_.-]{2,24})\\s*(?:工作|上班|任职)");
    private static final Pattern EN_WORKS_AT = Pattern.compile("(?i)\\bi\\s+work\\s+(?:at|for)\\s+([A-Za-z0-9&._\\s-]{2,28})");
    private static final Pattern CN_PROJECT = Pattern.compile("(?:我正在做|最近在做|最近在准备|当前重点是)\\s*(.{2,60})");
    private static final Pattern EN_PROJECT = Pattern.compile("(?i)\\b(?:i'm|i\\s+am)\\s+(?:currently\\s+)?working\\s+on\\s+(.{2,60})");

    private RuleBasedMemoryExtractor() {
    }

    @NonNull
    public static ExtractionBatch extract(@NonNull List<MemoryEpisode> episodes, long nowMs) {
        List<MemoryFact> facts = new ArrayList<>();
        List<KnowledgeRelation> relations = new ArrayList<>();
        Set<String> userCoreLines = new LinkedHashSet<>();
        Set<String> activeContextLines = new LinkedHashSet<>();
        Set<String> dedupKeys = new LinkedHashSet<>();

        for (MemoryEpisode ep : episodes) {
            if (!"user".equalsIgnoreCase(ep.role())) {
                continue;
            }
            String text = ep.content().trim();
            if (text.length() < 4 || text.length() > 360) {
                continue;
            }
            long eventTs = ep.createdAtMs() > 0L ? ep.createdAtMs() : nowMs;
            boolean extractedSpecialized = false;

            // 1. Residence / relocation (user, lives_in, city)
            String city = matchGroup1(CN_LIVES_IN, text);
            if (city == null) {
                city = matchGroup1(EN_LIVES_IN, text);
            }
            if (city != null) {
                city = cleanEntityTail(city);
                if (!city.isEmpty()) {
                    addCandidate(facts, relations, dedupKeys,
                            MemoryCategory.PROFILE, "User Location", "User lives in " + city,
                            "user", "lives_in", city, 0.90, 0.85,
                            List.of("profile", "location"), ep.id(), eventTs, nowMs);
                    userCoreLines.add("Lives in " + city);
                    extractedSpecialized = true;
                }
            }

            // 2. Identity name (user, name, X)
            String name = matchGroup1(CN_NAME, text);
            if (name == null) {
                name = matchGroup1(EN_NAME, text);
            }
            if (name != null) {
                name = cleanEntityTail(name);
                if (!name.isEmpty()) {
                    addCandidate(facts, relations, dedupKeys,
                            MemoryCategory.PROFILE, "User Name", "User's name is " + name,
                            "user", "name", name, 0.92, 0.90,
                            List.of("profile", "identity"), ep.id(), eventTs, nowMs);
                    userCoreLines.add("Name: " + name);
                    extractedSpecialized = true;
                }
            }

            // 3. Workplace (user, works_at, org)
            String org = matchGroup1(CN_WORKS_AT, text);
            if (org == null) {
                org = matchGroup1(EN_WORKS_AT, text);
            }
            if (org != null) {
                org = cleanEntityTail(org);
                if (!org.isEmpty()) {
                    addCandidate(facts, relations, dedupKeys,
                            MemoryCategory.PROFILE, "Workplace", "User works at " + org,
                            "user", "works_at", org, 0.88, 0.82,
                            List.of("profile", "work"), ep.id(), eventTs, nowMs);
                    userCoreLines.add("Works at " + org);
                    extractedSpecialized = true;
                }
            }

            // 4. Procedural behavioral constraint / user correction (MemoryCategory.PROCEDURAL)
            if (isProceduralInstruction(text)) {
                String slot = inferProceduralSlot(text);
                addCandidate(facts, relations, dedupKeys,
                        MemoryCategory.PROCEDURAL, "Procedural Rule: " + slot, text,
                        "user", slot, text, 0.88, 0.90,
                        List.of("procedural", "habit"), ep.id(), eventTs, nowMs);
                userCoreLines.add("Rule: " + truncate(text, 80));
                extractedSpecialized = true;
            }

            // 5. Active project / context
            String project = matchGroup1(CN_PROJECT, text);
            if (project == null) {
                project = matchGroup1(EN_PROJECT, text);
            }
            if (project != null) {
                project = cleanEntityTail(project);
                if (!project.isEmpty()) {
                    addCandidate(facts, relations, dedupKeys,
                            MemoryCategory.EVENT, "Active Project", "User is working on " + project,
                            "user", "active_project", project, 0.84, 0.82,
                            List.of("project", "active_context"), ep.id(), eventTs, nowMs);
                    activeContextLines.add("Working on: " + truncate(project, 80));
                    extractedSpecialized = true;
                }
            }

            // 6. Preferences & explicit reminders
            if (!extractedSpecialized && isPreferenceOrReminder(text)) {
                MemoryCategory cat = isExplicitReminder(text) ? MemoryCategory.FACT : MemoryCategory.PREFERENCE;
                String pred = inferPreferencePredicate(text);
                addCandidate(facts, relations, dedupKeys,
                        cat, truncate(text, 32), text,
                        "user", pred, text, 0.80, 0.78,
                        List.of("curated", cat.name().toLowerCase(Locale.ROOT)), ep.id(), eventTs, nowMs);
                if (cat == MemoryCategory.PREFERENCE) {
                    userCoreLines.add(truncate(text, 80));
                }
            }
        }

        Map<String, List<String>> coreUpdates = new LinkedHashMap<>();
        if (!userCoreLines.isEmpty()) {
            coreUpdates.put("USER", List.copyOf(userCoreLines));
        }
        if (!activeContextLines.isEmpty()) {
            coreUpdates.put("ACTIVE_CONTEXT", List.copyOf(activeContextLines));
        }
        return new ExtractionBatch(List.copyOf(facts), List.copyOf(relations), Map.copyOf(coreUpdates));
    }

    private static void addCandidate(
            List<MemoryFact> facts,
            List<KnowledgeRelation> relations,
            Set<String> dedupKeys,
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
        if (!dedupKeys.add(key)) {
            return;
        }
        String factId = "fact_sleep_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        facts.add(new MemoryFact(
                factId,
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
        relations.add(new KnowledgeRelation(
                subject,
                predicate.toUpperCase(Locale.ROOT),
                objectValue,
                confidence,
                nowMs));
    }

    private static boolean isProceduralInstruction(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("以后不要") || lower.contains("以后请") || lower.contains("以后都")
                || lower.contains("以后总是") || lower.contains("以后回答") || lower.contains("以后回复")
                || lower.contains("每次都") || lower.contains("请总是") || lower.contains("不要在")
                || lower.contains("记住以后") || lower.contains("请用中文") || lower.contains("请用英文")
                || lower.contains("from now on") || lower.contains("always reply")
                || lower.contains("always respond") || lower.contains("never interrupt")
                || lower.contains("don't use") || lower.contains("do not use")
                || lower.contains("always use bullet");
    }

    private static boolean isPreferenceOrReminder(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("我喜欢") || lower.contains("我不喜欢") || lower.contains("我讨厌")
                || lower.contains("我偏好") || lower.contains("我习惯") || lower.contains("记住")
                || lower.contains("我是") || lower.contains("i prefer") || lower.contains("i like")
                || lower.contains("i dislike") || lower.contains("i usually")
                || lower.contains("remember that");
    }

    private static boolean isExplicitReminder(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("记住") || lower.contains("remember that");
    }

    @NonNull
    private static String inferProceduralSlot(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("简短") || lower.contains("concise") || lower.contains("brief")
                || lower.contains("bullet") || lower.contains("回复") || lower.contains("reply")
                || lower.contains("respond")) {
            return "procedural_reply_style";
        }
        if (lower.contains("开会") || lower.contains("meeting") || lower.contains("打扰") || lower.contains("interrupt")) {
            return "procedural_interruption_policy";
        }
        if (lower.contains("中文") || lower.contains("英文") || lower.contains("english") || lower.contains("chinese")) {
            return "procedural_language_rule";
        }
        return "procedural_rule_" + Integer.toHexString((lower.hashCode() & 0x7fffffff) % 4096);
    }

    @NonNull
    private static String inferPreferencePredicate(@NonNull String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("咖啡") || lower.contains("coffee") || lower.contains("茶")
                || lower.contains("tea") || lower.contains("喝") || lower.contains("drink")) {
            return "prefers_drink";
        }
        if (lower.contains("吃") || lower.contains("食") || lower.contains("菜")
                || lower.contains("food") || lower.contains("eat")) {
            return "prefers_food";
        }
        if (lower.contains("音乐") || lower.contains("music") || lower.contains("歌")) {
            return "prefers_music";
        }
        return "preference_" + Integer.toHexString((lower.hashCode() & 0x7fffffff) % 4096);
    }

    private static String matchGroup1(@NonNull Pattern pattern, @NonNull String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    @NonNull
    private static String cleanEntityTail(@NonNull String raw) {
        String cleaned = raw.trim().replaceAll("[了呢吧啊呀。.,!！?？;；]+$", "").trim();
        int punct = indexOfSentenceBreak(cleaned);
        return punct > 0 ? cleaned.substring(0, punct).trim() : cleaned;
    }

    private static int indexOfSentenceBreak(@NonNull String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '，' || c == ',' || c == '。' || c == '.' || c == '；' || c == ';' || c == '\n') {
                return i;
            }
        }
        return -1;
    }

    @NonNull
    private static String truncate(@NonNull String text, int maxLen) {
        String clean = text.trim();
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }
}
