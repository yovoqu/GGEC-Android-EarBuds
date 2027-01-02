package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.perception.ProactiveCandidate;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Canonical English visual observer prompt builder and strict JSON parser for {@link SceneObservation}.
 */
public final class VisualObserverPrompt {

    private static final String SYSTEM_PROMPT =
            "You are the Visual Scene Observer module for a Personal AI Companion, analyzing attached visual frames from the user's current point of view.\n"
                    + "Your job is to maintain an accurate, concise English understanding of the user's evolving environment and flag ONLY genuinely valuable proactive help opportunities.\n\n"
                    + "Rules:\n"
                    + "1. Grounding: Describe ONLY what is clearly visible. Never speculate beyond pixels.\n"
                    + "2. Continuity: Compare against <previous_scene_context> to detect meaningful transitions rather than repeating static details.\n"
                    + "3. Privacy Shield: Set \"privacy_sensitive\": true immediately if the frame shows passwords, verification codes, banking or payment screens, IDs or passports, private chat messages, medical records, or intimate private settings. When privacy_sensitive is true, set \"should_consider\": false and omit sensitive text from \"visible_text\".\n"
                    + "4. Restraint & Urgency Scale (1-10): Default to \"should_consider\": false. Only propose a proactive candidate if it clearly matches one of the enabled domains in <active_proactive_config> and justifies helping at the current sensitivity level. Score \"urgency\" strictly on a 1-10 scale:\n"
                    + "   - 1-3: Routine / static / no interruption warranted\n"
                    + "   - 4-5: Light helpful cue (EMOTIONAL_COMPANION or casual curiosity at PROACTIVE sensitivity)\n"
                    + "   - 6-7: Clear practical help (foreign menu/sign translation, product/nutrition label, schedule/task/receipt/boarding-pass reminder)\n"
                    + "   - 8: Important mistake prevention (expired food, wrong medication dosage, forgotten wallet/keys, wrong direction)\n"
                    + "   - 9-10: Urgent physical safety hazard (high voltage, wet floor, exposed cable, fire/smoke, oncoming danger)\n"
                    + "5. Language: Output strictly in canonical English, except \"visible_text\" which preserves the original text visible in the image.\n\n"
                    + "Return ONLY valid JSON matching this exact schema (no markdown fences or extra prose):\n"
                    + "{\n"
                    + "  \"environment\": \"short_snake_case_place\",\n"
                    + "  \"user_activity\": \"brief_english_phrase\",\n"
                    + "  \"key_objects\": [\"item1\", \"item2\"],\n"
                    + "  \"visible_text\": [\"exact text if relevant and non-sensitive\"],\n"
                    + "  \"scene_change\": \"none|minor|moderate|major\",\n"
                    + "  \"privacy_sensitive\": false,\n"
                    + "  \"scene_summary\": \"One concise English sentence describing the current state.\",\n"
                    + "  \"proactive_candidate\": {\n"
                    + "    \"should_consider\": false,\n"
                    + "    \"domain\": \"SAFETY_ERROR|ENVIRONMENT_OBJECT|LIFE_EFFICIENCY|EMOTIONAL_COMPANION|NONE\",\n"
                    + "    \"urgency\": 1,\n"
                    + "    \"topic_key\": \"short_stable_dedup_key\",\n"
                    + "    \"reason\": \"Brief English rationale\",\n"
                    + "    \"suggested_help_intent\": \"Brief English description of how the companion could help\"\n"
                    + "  }\n"
                    + "}";

    private VisualObserverPrompt() {
    }

    @NonNull
    public static String systemPrompt() {
        return SYSTEM_PROMPT;
    }

    @NonNull
    public static String buildUserPrompt(
            @NonNull RollingSceneSnapshot previousScene,
            @NonNull CompanionPreferences preferences,
            float deltaScore) {
        Objects.requireNonNull(previousScene, "previousScene");
        Objects.requireNonNull(preferences, "preferences");

        JSONArray domainsArray = new JSONArray();
        for (ProactiveHelpDomain domain : preferences.enabledHelpDomains()) {
            if (domain.isActionable()) {
                domainsArray.put(domain.name());
            }
        }
        String configJson;
        try {
            configJson = new JSONObject()
                    .put("sensitivity_level", preferences.sensitivity().name())
                    .put("min_urgency", preferences.sensitivity().minUrgency())
                    .put("enabled_domains", domainsArray)
                    .put("visual_delta_score", Math.round(deltaScore * 100.0f) / 100.0)
                    .toString();
        } catch (JSONException ignored) {
            configJson = "{\"sensitivity_level\":\"" + preferences.sensitivity().name() + "\"}";
        }

        return "Analyze the attached visual frame and return the JSON SceneObservation.\n\n"
                + "<active_proactive_config>\n"
                + configJson
                + "\n</active_proactive_config>\n\n"
                + "<previous_scene_context>\n"
                + previousScene.toCompactSummary()
                + "\n</previous_scene_context>";
    }

    @Nullable
    public static SceneObservation parseObservation(@Nullable String rawJson, long observedAtMs) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        String cleaned = extractJsonObject(stripCodeFence(rawJson.trim()));
        if (cleaned == null) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(cleaned);
            String environment = root.optString("environment", "").trim();
            String userActivity = root.optString("user_activity", "").trim();
            String sceneSummary = root.optString("scene_summary", "").trim();
            if (environment.isEmpty() && sceneSummary.isEmpty()) {
                return null;
            }
            if (environment.isEmpty()) {
                environment = "unknown_environment";
            }
            if (userActivity.isEmpty()) {
                userActivity = "observing";
            }
            if (sceneSummary.isEmpty()) {
                sceneSummary = environment + ": " + userActivity;
            }

            List<String> keyObjects = readStringList(root.optJSONArray("key_objects"));
            boolean privacySensitive = root.optBoolean("privacy_sensitive", false);
            List<String> visibleText = privacySensitive
                    ? List.of()
                    : readStringList(root.optJSONArray("visible_text"));
            String sceneChange = normalizeSceneChange(root.optString("scene_change", "minor"));

            ProactiveCandidate candidate = ProactiveCandidate.NONE;
            if (!privacySensitive) {
                JSONObject candObj = root.optJSONObject("proactive_candidate");
                if (candObj != null) {
                    boolean shouldConsider = candObj.optBoolean("should_consider", false);
                    ProactiveHelpDomain domain = ProactiveHelpDomain.fromWireName(candObj.optString("domain", "NONE"));
                    int urgency = Math.max(1, Math.min(10, candObj.optInt("urgency", 1)));
                    String topicKey = candObj.optString("topic_key", "").trim();
                    String reason = candObj.optString("reason", "").trim();
                    String suggestedHelpIntent = candObj.optString("suggested_help_intent", "").trim();
                    if (!domain.isActionable()) {
                        shouldConsider = false;
                    }
                    candidate = new ProactiveCandidate(
                            shouldConsider,
                            domain,
                            urgency,
                            topicKey,
                            reason,
                            suggestedHelpIntent);
                }
            }

            long effectiveTs = root.optLong("observed_at_ms", observedAtMs);
            if (effectiveTs <= 0L) {
                effectiveTs = observedAtMs;
            }

            return new SceneObservation(
                    effectiveTs,
                    environment,
                    userActivity,
                    keyObjects,
                    visibleText,
                    sceneChange,
                    privacySensitive,
                    sceneSummary,
                    candidate);
        } catch (JSONException ignored) {
            return null;
        }
    }

    @NonNull
    private static String normalizeSceneChange(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "minor";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "none", "minor", "moderate", "major" -> lower;
            default -> "minor";
        };
    }

    @NonNull
    private static List<String> readStringList(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String item = arr.optString(i, "").trim();
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    private static String stripCodeFence(@NonNull String raw) {
        if (!raw.startsWith("```")) {
            return raw;
        }
        int firstNewline = raw.indexOf('\n');
        int lastFence = raw.lastIndexOf("```");
        if (firstNewline >= 0 && lastFence > firstNewline) {
            return raw.substring(firstNewline + 1, lastFence).trim();
        }
        return raw;
    }

    @Nullable
    private static String extractJsonObject(@NonNull String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }
}
