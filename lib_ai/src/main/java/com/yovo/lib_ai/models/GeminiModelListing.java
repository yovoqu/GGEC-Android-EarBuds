package com.yovo.lib_ai.models;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.spec.YoModality;
import com.yovo.lib_ai.models.spec.YoModelCapability;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.models.spec.YoModelLimits;
import com.yovo.lib_ai.models.spec.YoModelSpec;
import com.yovo.lib_ai.models.spec.YoReasoning;
import com.yovo.lib_ai.models.spec.YoReasoningEffort;
import com.yovo.lib_ai.models.spec.YoReasoningMode;
import com.yovo.lib_ai.models.spec.YoSpecSource;
import com.yovo.lib_ai.models.spec.YoSupport;
import com.yovo.lib_ai.platform.YoServiceTarget;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Google Gemini {@code GET /v1beta/models} 模型列表解析器。
 * 使用 {@code pageToken} / {@code nextPageToken} 翻页，并将 {@code models/gemini-*} 规范为裸模型 ID。
 */
public final class GeminiModelListing implements YoModelListing {

    public static final String PATH = "/v1beta/models";
    public static final int PAGE_SIZE = 1000;

    private final YoServiceTarget target;

    public GeminiModelListing(@NonNull YoServiceTarget target) {
        this.target = target;
    }

    @NonNull
    @Override
    public YoServiceTarget target() {
        return target;
    }

    @NonNull
    @Override
    public String path(@Nullable String cursor) {
        String path = PATH + "?pageSize=" + PAGE_SIZE;
        if (cursor == null || cursor.isBlank()) {
            return path;
        }
        return path + "&pageToken=" + encodeCursor(cursor);
    }

    @NonNull
    @Override
    public YoModelPage decode(@NonNull String body) {
        String trimmed = body.trim();
        JSONObject root;
        try {
            root = new JSONObject(trimmed);
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Gemini model list is not valid JSON", trimmed, exception);
        }
        JSONArray entries = root.optJSONArray("models");
        if (entries == null) {
            throw new YoAiProtocolException("Gemini model list has no models array", trimmed);
        }
        List<YoModelInfo> models = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            YoModelInfo info = entry == null ? null : decodeEntry(entry);
            if (info != null && seen.add(info.id())) {
                models.add(info);
            }
        }
        String next = ModelJson.string(root, "nextPageToken");
        return new YoModelPage(models, next);
    }

    @Nullable
    private static YoModelInfo decodeEntry(@NonNull JSONObject json) {
        String rawName = ModelJson.string(json, "name", "id");
        if (rawName == null) {
            return null;
        }
        String id = rawName.startsWith("models/") ? rawName.substring("models/".length()) : rawName;
        if (id.isBlank()) {
            return null;
        }
        YoModelSpec.Builder spec = YoModelInference.infer(id).toBuilder()
                .displayName(ModelJson.string(json, "displayName", "display_name"));

        Integer inputLimit = ModelJson.positiveInt(json, "inputTokenLimit");
        Integer outputLimit = ModelJson.positiveInt(json, "outputTokenLimit");
        if (inputLimit != null || outputLimit != null) {
            spec.limits(YoModelLimits.tokens(inputLimit, null, outputLimit));
        }

        Set<String> methods = readMethods(json.optJSONArray("supportedGenerationMethods"));
        if (!methods.isEmpty()) {
            boolean supportsGenerate = methods.contains("generatecontent");
            boolean supportsEmbed = methods.contains("embedcontent") || methods.contains("batchembedcontents");
            boolean supportsBidi = methods.contains("bidigeneratecontent");
            if (supportsBidi && (!supportsGenerate || YoModelInference.isGeminiLiveModel(id))) {
                spec.category(YoModelCategory.REALTIME, YoSpecSource.REPORTED);
            } else if (supportsEmbed && !supportsGenerate) {
                spec.category(YoModelCategory.EMBEDDING, YoSpecSource.REPORTED);
            } else if (supportsGenerate) {
                spec.category(YoModelCategory.TEXT, YoSpecSource.REPORTED);
                spec.capability(YoModelCapability.FUNCTION_CALLING, YoSupport.YES, YoSpecSource.REPORTED);
                spec.capability(YoModelCapability.STRUCTURED_OUTPUT, YoSupport.YES, YoSpecSource.REPORTED);
                if (YoModelInference.isGeminiModel(id)) {
                    spec.capability(YoModelCapability.CONTEXT_CACHE, YoSupport.YES, YoSpecSource.REPORTED);
                    spec.input(YoModality.IMAGE, YoSupport.YES, YoSpecSource.REPORTED);
                    spec.input(YoModality.AUDIO, YoSupport.YES, YoSpecSource.REPORTED);
                    spec.input(YoModality.VIDEO, YoSupport.YES, YoSpecSource.REPORTED);
                    spec.input(YoModality.DOCUMENT, YoSupport.YES, YoSpecSource.REPORTED);
                }
            }
        }

        if (json.has("thinking") && json.opt("thinking") instanceof Boolean thinking) {
            if (thinking) {
                spec.reasoning(new YoReasoning(
                        YoReasoningMode.SWITCHABLE,
                        EnumSet.of(YoReasoningEffort.LOW, YoReasoningEffort.MEDIUM, YoReasoningEffort.HIGH),
                        true,
                        YoSpecSource.REPORTED));
            } else {
                spec.reasoning(YoReasoning.of(YoReasoningMode.NONE, YoSpecSource.REPORTED));
            }
        }

        return YoModelInfo.builder(spec.build())
                .ownedBy("google")
                .rawJson(json.toString())
                .build();
    }

    @NonNull
    private static Set<String> readMethods(@Nullable JSONArray array) {
        Set<String> methods = new HashSet<>();
        if (array == null) {
            return methods;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (!value.isBlank()) {
                methods.add(value.trim().toLowerCase(Locale.ROOT));
            }
        }
        return methods;
    }

    @NonNull
    private static String encodeCursor(@NonNull String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException error) {
            return value;
        }
    }
}
