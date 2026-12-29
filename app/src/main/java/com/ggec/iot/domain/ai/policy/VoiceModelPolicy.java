package com.ggec.iot.domain.ai.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语音通信模型领域策略（唯一真相）：
 * <ol>
 *   <li>筛选：只保留支持实时<b>双向对话</b>的 {@link AiModelCategory#REALTIME} 模型，过滤转写/朗读/翻译专用模型；</li>
 *   <li>能力判定：优先采用目录返回的能力集合，对旧缓存无能力标记的实时模型按权威模型族兜底；</li>
 *   <li>分组与排序：同系列归组，且<b>默认首选 = 排序第一位 = 功能全面的最新旗舰模型</b>
 *       （支持视觉 + 工具调用的全能实时模型优先于受限/纯全双工模型，GA 正式版优先于 preview，
 *       旗舰版优先于 mini，高版本/最新别名优先于旧快照）。</li>
 * </ol>
 */
public final class VoiceModelPolicy {

    private static final Set<String> ASR_TOKENS = Set.of(
            "asr", "stt", "s2t", "whisper", "transcribe", "transcription", "transcriptions",
            "paraformer", "funasr", "sensevoice", "gummy", "diarize", "diarization");

    private static final Set<String> TTS_TOKENS = Set.of(
            "tts", "t2s", "speech", "speechsynthesis", "cosyvoice", "sambert", "voiceclone");

    private static final Set<String> NON_CONVERSATIONAL_OTHER_TOKENS = Set.of(
            "translate", "translation", "livetranslate", "mt");

    private static final Pattern TRAILING_DASHED_DATE = Pattern.compile("-(\\d{4})-(\\d{2})-(\\d{2})$");
    private static final Pattern TRAILING_COMPACT_DATE = Pattern.compile("-(\\d{4})(\\d{2})(\\d{2})$");
    private static final Pattern TRAILING_LATEST = Pattern.compile("-latest$");
    private static final Pattern TRAILING_VERSION = Pattern.compile("-(?:v)?(\\d+(?:\\.\\d+)*)$");
    private static final Pattern INFIX_VERSION = Pattern.compile("-(?:v)?(\\d+(?:\\.\\d+)*)(?=-)");
    private static final Pattern PREFIX_BRAND_VERSION = Pattern.compile("^([a-z]+)(\\d+(?:\\.\\d+)*)(-.*)$");

    public record ParsedRealtimeModel(
            @NonNull AiModel model,
            @NonNull String familyKey,
            @NonNull int[] version,
            int dateInt,
            boolean isLatestAlias,
            boolean fullFeatured,
            boolean preview,
            boolean mini,
            int originalIndex) {
    }

    public record RankedFamily(
            @NonNull String familyKey,
            @NonNull ParsedRealtimeModel latest,
            @NonNull List<ParsedRealtimeModel> members,
            int maxDate,
            int minOriginalIndex) {
    }

    private static boolean isExcludedToken(@NonNull String token) {
        return ASR_TOKENS.contains(token)
                || TTS_TOKENS.contains(token)
                || NON_CONVERSATIONAL_OTHER_TOKENS.contains(token);
    }

    /** 原始列表 → 实时对话语音可用的模型；顺序保持调用方给的顺序。 */
    @NonNull
    public List<AiModel> realtimeOnly(@NonNull List<AiModel> models) {
        return conversationalRealtime(models);
    }

    /** 过滤出适合实时语音对话的 {@link AiModelCategory#REALTIME} 模型，保持原有顺序。 */
    @NonNull
    public static List<AiModel> conversationalRealtime(@NonNull List<AiModel> models) {
        List<AiModel> usable = new ArrayList<>(models.size());
        for (AiModel model : models) {
            if (isConversationalVoiceModel(model)) {
                usable.add(model);
            }
        }
        return List.copyOf(usable);
    }

    /**
     * 过滤并按「功能全面最新优先」排序：返回列表的第 0 项即拉取后的默认首选模型，
     * 严格与 UI 分组列表第一组的首项完全一致。
     */
    @NonNull
    public static List<AiModel> rankRealtimeModels(@NonNull List<AiModel> models) {
        List<RankedFamily> families = groupAndRankRealtime(conversationalRealtime(models));
        List<AiModel> ordered = new ArrayList<>(models.size());
        for (RankedFamily family : families) {
            for (ParsedRealtimeModel member : family.members()) {
                ordered.add(member.model());
            }
        }
        return List.copyOf(ordered);
    }

    /** 按系列分组并按「功能全面最新优先」排序，供域默认选型与设置页分组视图共享。 */
    @NonNull
    public static List<RankedFamily> groupAndRankRealtime(@NonNull List<AiModel> models) {
        if (models.isEmpty()) {
            return List.of();
        }
        Map<String, List<ParsedRealtimeModel>> buckets = new LinkedHashMap<>();
        for (int i = 0; i < models.size(); i++) {
            AiModel model = models.get(i);
            if (model == null || model.id().isBlank()) {
                continue;
            }
            ParsedRealtimeModel parsed = parse(model, i);
            buckets.computeIfAbsent(parsed.familyKey(), k -> new ArrayList<>()).add(parsed);
        }

        List<RankedFamily> grouped = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<ParsedRealtimeModel>> entry : buckets.entrySet()) {
            List<ParsedRealtimeModel> members = entry.getValue();
            members.sort(MEMBER_ORDER);
            int maxDate = 0;
            int minIndex = Integer.MAX_VALUE;
            for (ParsedRealtimeModel m : members) {
                if (m.dateInt() > maxDate) {
                    maxDate = m.dateInt();
                }
                if (m.originalIndex() < minIndex) {
                    minIndex = m.originalIndex();
                }
            }
            grouped.add(new RankedFamily(
                    entry.getKey(), members.get(0), List.copyOf(members), maxDate, minIndex));
        }
        grouped.sort(FAMILY_ORDER);
        return List.copyOf(grouped);
    }

    /**
     * 返回模型的有效能力集合：优先采用拉取结果写入的 {@link AiModel#features()}；
     * 若旧磁盘缓存尚未记录能力集合，则针对已知实时模型家族补齐准确能力集合。
     */
    @NonNull
    public static Set<AiModelFeature> effectiveFeatures(@NonNull AiModel model) {
        if (!model.features().isEmpty()) {
            return model.features();
        }
        if (model.category() != AiModelCategory.REALTIME && model.category() != AiModelCategory.LIVE) {
            return Set.of();
        }
        String normalized = stripNamespace(model.id());
        if (normalized.startsWith("gpt-live")) {
            return Set.of(AiModelFeature.NATIVE_FULL_DUPLEX);
        }
        if (normalized.startsWith("gpt-realtime")
                || normalized.startsWith("gpt-4o-realtime")
                || normalized.startsWith("gpt-4o-mini-realtime")) {
            return EnumSet.of(AiModelFeature.VISION, AiModelFeature.TOOLS);
        }
        if (normalized.contains("qwen") && normalized.contains("omni")) {
            return EnumSet.of(AiModelFeature.VISION, AiModelFeature.TOOLS);
        }
        return Set.of();
    }

    /** 是否属于功能全面的实时模型（同时具备视觉输入 + 工具调用能力）。 */
    public static boolean isFullFeatured(@NonNull AiModel model) {
        Set<AiModelFeature> features = effectiveFeatures(model);
        return features.contains(AiModelFeature.VISION) && features.contains(AiModelFeature.TOOLS);
    }

    /** 判断模型是否为可用于双向对话的实时语音模型。 */
    public static boolean isConversationalVoiceModel(@Nullable AiModel model) {
        if (model == null
                || (model.category() != AiModelCategory.REALTIME && model.category() != AiModelCategory.LIVE)) {
            return false;
        }
        String lower = model.id().toLowerCase(Locale.ROOT);
        int tokenStart = -1;
        for (int i = 0; i <= lower.length(); i++) {
            boolean isAlnum = i < lower.length()
                    && ((lower.charAt(i) >= 'a' && lower.charAt(i) <= 'z')
                    || (lower.charAt(i) >= '0' && lower.charAt(i) <= '9'));
            if (isAlnum) {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
            } else if (tokenStart >= 0) {
                String token = lower.substring(tokenStart, i);
                if (isExcludedToken(token)) {
                    return false;
                }
                tokenStart = -1;
            }
        }
        return true;
    }

    @NonNull
    private static ParsedRealtimeModel parse(@NonNull AiModel model, int originalIndex) {
        String lower = model.id().strip().toLowerCase(Locale.ROOT);
        String work = stripNamespace(lower);

        int dateInt = 0;
        boolean isLatest = false;

        Matcher dashed = TRAILING_DASHED_DATE.matcher(work);
        if (dashed.find()) {
            dateInt = parseDate(dashed.group(1), dashed.group(2), dashed.group(3));
            work = work.substring(0, dashed.start());
        } else {
            Matcher compact = TRAILING_COMPACT_DATE.matcher(work);
            if (compact.find()) {
                dateInt = parseDate(compact.group(1), compact.group(2), compact.group(3));
                work = work.substring(0, compact.start());
            }
        }

        Matcher latestMatcher = TRAILING_LATEST.matcher(work);
        if (latestMatcher.find()) {
            isLatest = true;
            work = work.substring(0, latestMatcher.start());
        }

        int[] version = new int[0];
        Matcher trailVer = TRAILING_VERSION.matcher(work);
        if (trailVer.find()) {
            version = parseVersion(trailVer.group(1));
            work = work.substring(0, trailVer.start());
        }

        Matcher infixVer = INFIX_VERSION.matcher(work);
        if (infixVer.find()) {
            int[] midVer = parseVersion(infixVer.group(1));
            if (version.length == 0) {
                version = midVer;
            }
            work = work.substring(0, infixVer.start()) + work.substring(infixVer.end());
        }

        Matcher prefixVer = PREFIX_BRAND_VERSION.matcher(work);
        if (prefixVer.matches()) {
            int[] brandVersion = parseVersion(prefixVer.group(2));
            if (version.length == 0) {
                version = brandVersion;
            }
            work = prefixVer.group(1) + prefixVer.group(3);
        }

        String familyKey = work.isEmpty() ? lower : work;
        boolean fullFeatured = isFullFeatured(model);
        boolean preview = hasToken(familyKey, "preview");
        boolean mini = hasToken(familyKey, "mini");
        return new ParsedRealtimeModel(
                model, familyKey, version, dateInt, isLatest, fullFeatured, preview, mini, originalIndex);
    }

    private static final Comparator<ParsedRealtimeModel> MEMBER_ORDER = (a, b) -> {
        int verCmp = compareVersion(b.version(), a.version());
        if (verCmp != 0) {
            return verCmp;
        }
        int aliasRankA = aliasRank(a);
        int aliasRankB = aliasRank(b);
        if (aliasRankA != aliasRankB) {
            return Integer.compare(aliasRankB, aliasRankA);
        }
        if (a.dateInt() != b.dateInt()) {
            return Integer.compare(b.dateInt(), a.dateInt());
        }
        return Integer.compare(a.originalIndex(), b.originalIndex());
    };

    private static final Comparator<RankedFamily> FAMILY_ORDER = (a, b) -> {
        // 1. 功能全面的实时模型（视觉 + 工具调用）绝对置顶，确保默认首选具备完整 Agent 能力
        if (a.latest().fullFeatured() != b.latest().fullFeatured()) {
            return a.latest().fullFeatured() ? -1 : 1;
        }
        // 2. 同能力层级下，GA 正式版优先于 preview 预览版
        if (a.latest().preview() != b.latest().preview()) {
            return a.latest().preview() ? 1 : -1;
        }
        // 3. 旗舰型号优先于 mini 轻量版
        if (a.latest().mini() != b.latest().mini()) {
            return a.latest().mini() ? 1 : -1;
        }
        // 4. 显式版本号更高者优先（如 qwen3.8 > qwen-omni-turbo；gpt-realtime-1.5 > gpt-realtime）
        boolean aHasVer = a.latest().version().length > 0;
        boolean bHasVer = b.latest().version().length > 0;
        if (aHasVer != bHasVer) {
            return aHasVer ? -1 : 1;
        }
        if (aHasVer) {
            int verCmp = compareVersion(b.latest().version(), a.latest().version());
            if (verCmp != 0) {
                return verCmp;
            }
        }
        // 5. 日期快照更新者优先，最后保持原始顺序
        if (a.maxDate() != b.maxDate()) {
            return Integer.compare(b.maxDate(), a.maxDate());
        }
        return Integer.compare(a.minOriginalIndex(), b.minOriginalIndex());
    };

    private static int aliasRank(@NonNull ParsedRealtimeModel model) {
        if (model.isLatestAlias()) {
            return 3;
        }
        if (model.dateInt() == 0) {
            return 2;
        }
        return 1;
    }

    @NonNull
    private static String stripNamespace(@NonNull String rawId) {
        String lower = rawId.strip().toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        return slash >= 0 ? lower.substring(slash + 1) : lower;
    }

    private static boolean hasToken(@NonNull String normalized, @NonNull String target) {
        int start = 0;
        for (int i = 0; i <= normalized.length(); i++) {
            if (i == normalized.length() || normalized.charAt(i) == '-' || normalized.charAt(i) == '_') {
                if (normalized.regionMatches(start, target, 0, target.length())
                        && (i - start) == target.length()) {
                    return true;
                }
                start = i + 1;
            }
        }
        return false;
    }

    private static int parseDate(String y, String m, String d) {
        try {
            return Integer.parseInt(y) * 10000 + Integer.parseInt(m) * 100 + Integer.parseInt(d);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    @NonNull
    private static int[] parseVersion(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return new int[0];
        }
        String[] parts = raw.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                nums[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                nums[i] = 0;
            }
        }
        return nums;
    }

    private static int compareVersion(@NonNull int[] a, @NonNull int[] b) {
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int va = i < a.length ? a[i] : 0;
            int vb = i < b.length ? b[i] : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }
}
