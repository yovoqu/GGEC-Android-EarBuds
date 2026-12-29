package com.yovo.agent.demo;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.log.YoLog;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Objects;

/**
 * 独立测试配置存储（仅保存在 Demo APP 自身私有空间，绝不打印任何 API Key 明文）。
 * 支持 UI 编辑、BuildConfig 默认注入、以及从 app 外部私有目录 {@code demo_config.json} 自动导入。
 */
public final class DemoConfigStore {

    public enum ProviderPreset {
        CHATGPT_REALTIME("ChatGPT Realtime (gpt-realtime)"),
        CHATGPT_LIVE("ChatGPT Live (gpt-live)"),
        QWEN_REALTIME("Qwen Omni Realtime");

        private final String label;

        ProviderPreset(@NonNull String label) {
            this.label = label;
        }

        @NonNull
        public String label() {
            return label;
        }
    }

    public record Config(
            @NonNull ProviderPreset preset,
            @NonNull String openaiBaseUrl,
            @NonNull String openaiApiKey,
            @NonNull String openaiRealtimeModel,
            @NonNull String openaiLiveModel,
            @NonNull String openaiChatModel,
            @NonNull String openaiReasonerModel,
            @NonNull String openaiVoice,
            @NonNull String qwenBaseUrl,
            @NonNull String qwenRealtimeBaseUrl,
            @NonNull String qwenApiKey,
            @NonNull String qwenRealtimeModel,
            @NonNull String qwenChatModel,
            @NonNull String qwenReasonerModel,
            @NonNull String qwenVoice) {

        public boolean hasOpenAiKey() {
            return !openaiApiKey.isBlank();
        }

        public boolean hasQwenKey() {
            return !qwenApiKey.isBlank();
        }

        @NonNull
        public String redactedSummary() {
            return "preset=" + preset.name()
                    + " | openaiKey=" + (hasOpenAiKey() ? "SET(len=" + openaiApiKey.length() + ")" : "EMPTY")
                    + " rt=" + openaiRealtimeModel + " live=" + openaiLiveModel
                    + " | qwenKey=" + (hasQwenKey() ? "SET(len=" + qwenApiKey.length() + ")" : "EMPTY")
                    + " rt=" + qwenRealtimeModel;
        }
    }

    private static final String TAG = "DemoConfigStore";
    private static final String PREFS = "agent_demo_config";

    private static final String K_PRESET = "preset";
    private static final String K_OPENAI_BASE = "openai_base_url";
    private static final String K_OPENAI_KEY = "openai_api_key";
    private static final String K_OPENAI_RT = "openai_realtime_model";
    private static final String K_OPENAI_LIVE = "openai_live_model";
    private static final String K_OPENAI_CHAT = "openai_chat_model";
    private static final String K_OPENAI_REASONER = "openai_reasoner_model";
    private static final String K_OPENAI_VOICE = "openai_voice";

    private static final String K_QWEN_BASE = "qwen_base_url";
    private static final String K_QWEN_RT_BASE = "qwen_realtime_base_url";
    private static final String K_QWEN_KEY = "qwen_api_key";
    private static final String K_QWEN_RT = "qwen_realtime_model";
    private static final String K_QWEN_CHAT = "qwen_chat_model";
    private static final String K_QWEN_REASONER = "qwen_reasoner_model";
    private static final String K_QWEN_VOICE = "qwen_voice";

    private final Context appContext;
    private final SharedPreferences prefs;

    public DemoConfigStore(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        tryImportExternalConfigFile();
    }

    @NonNull
    public synchronized Config load() {
        ProviderPreset preset = parsePreset(prefs.getString(K_PRESET, ProviderPreset.CHATGPT_REALTIME.name()));
        String openaiBase = nonBlankOrDefault(prefs.getString(K_OPENAI_BASE, null),
                nonBlankOrDefault(BuildConfig.DEFAULT_OPENAI_BASE_URL, "https://api.openai.com/v1"));
        String openaiKey = nonBlankOrDefault(prefs.getString(K_OPENAI_KEY, null),
                BuildConfig.DEFAULT_OPENAI_API_KEY);
        String openaiRt = nonBlankOrDefault(prefs.getString(K_OPENAI_RT, null), "gpt-realtime");
        String openaiLive = nonBlankOrDefault(prefs.getString(K_OPENAI_LIVE, null), "gpt-live-1.1");
        String openaiChat = nonBlankOrDefault(prefs.getString(K_OPENAI_CHAT, null), "gpt-4o-mini");
        String openaiReasoner = nonBlankOrDefault(prefs.getString(K_OPENAI_REASONER, null), "gpt-4o");
        String openaiVoice = nonBlankOrDefault(prefs.getString(K_OPENAI_VOICE, null), "marin");

        String qwenBase = nonBlankOrDefault(prefs.getString(K_QWEN_BASE, null),
                nonBlankOrDefault(BuildConfig.DEFAULT_QWEN_BASE_URL,
                        "https://dashscope.aliyuncs.com/compatible-mode/v1"));
        String qwenRtBase = nonBlankOrDefault(prefs.getString(K_QWEN_RT_BASE, null),
                "https://dashscope.aliyuncs.com");
        String qwenKey = nonBlankOrDefault(prefs.getString(K_QWEN_KEY, null),
                BuildConfig.DEFAULT_QWEN_API_KEY);
        String qwenRt = nonBlankOrDefault(prefs.getString(K_QWEN_RT, null), "qwen3.8-omni-flash-realtime");
        String qwenChat = nonBlankOrDefault(prefs.getString(K_QWEN_CHAT, null), "qwen-plus");
        String qwenReasoner = nonBlankOrDefault(prefs.getString(K_QWEN_REASONER, null), "qwen-max");
        String qwenVoice = nonBlankOrDefault(prefs.getString(K_QWEN_VOICE, null), "Tina");

        return new Config(
                preset,
                openaiBase, openaiKey, openaiRt, openaiLive, openaiChat, openaiReasoner, openaiVoice,
                qwenBase, qwenRtBase, qwenKey, qwenRt, qwenChat, qwenReasoner, qwenVoice);
    }

    public synchronized void setPreset(@NonNull ProviderPreset preset) {
        prefs.edit().putString(K_PRESET, Objects.requireNonNull(preset, "preset").name()).apply();
    }

    public synchronized void updateKeys(@Nullable String openaiKey, @Nullable String qwenKey) {
        SharedPreferences.Editor editor = prefs.edit();
        if (openaiKey != null) {
            editor.putString(K_OPENAI_KEY, openaiKey.trim());
        }
        if (qwenKey != null) {
            editor.putString(K_QWEN_KEY, qwenKey.trim());
        }
        editor.apply();
    }

    public synchronized void updateOverrides(
            @Nullable String openaiBaseUrl,
            @Nullable String openaiApiKey,
            @Nullable String openaiRealtimeModel,
            @Nullable String openaiLiveModel,
            @Nullable String openaiChatModel,
            @Nullable String qwenBaseUrl,
            @Nullable String qwenRealtimeBaseUrl,
            @Nullable String qwenApiKey,
            @Nullable String qwenRealtimeModel,
            @Nullable String qwenChatModel) {
        SharedPreferences.Editor editor = prefs.edit();
        putIfNonNull(editor, K_OPENAI_BASE, openaiBaseUrl);
        putIfNonNull(editor, K_OPENAI_KEY, openaiApiKey);
        putIfNonNull(editor, K_OPENAI_RT, openaiRealtimeModel);
        putIfNonNull(editor, K_OPENAI_LIVE, openaiLiveModel);
        putIfNonNull(editor, K_OPENAI_CHAT, openaiChatModel);
        putIfNonNull(editor, K_QWEN_BASE, qwenBaseUrl);
        putIfNonNull(editor, K_QWEN_RT_BASE, qwenRealtimeBaseUrl);
        putIfNonNull(editor, K_QWEN_KEY, qwenApiKey);
        putIfNonNull(editor, K_QWEN_RT, qwenRealtimeModel);
        putIfNonNull(editor, K_QWEN_CHAT, qwenChatModel);
        editor.apply();
    }

    public synchronized boolean tryImportExternalConfigFile() {
        File extDir = appContext.getExternalFilesDir(null);
        if (extDir == null) {
            return false;
        }
        File file = new File(extDir, "demo_config.json");
        if (!file.isFile()) {
            return false;
        }
        try {
            String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            JSONObject json = new JSONObject(raw);
            updateOverrides(
                    optNonEmpty(json, "openaiBaseUrl"),
                    optNonEmpty(json, "openaiApiKey"),
                    optNonEmpty(json, "openaiRealtimeModel"),
                    optNonEmpty(json, "openaiLiveModel"),
                    optNonEmpty(json, "openaiChatModel"),
                    optNonEmpty(json, "qwenBaseUrl"),
                    optNonEmpty(json, "qwenRealtimeBaseUrl"),
                    optNonEmpty(json, "qwenApiKey"),
                    optNonEmpty(json, "qwenRealtimeModel"),
                    optNonEmpty(json, "qwenChatModel"));
            YoLog.i(TAG, "Imported external demo_config.json (keys redacted): " + load().redactedSummary());
            return true;
        } catch (Exception e) {
            YoLog.w(TAG, "Failed to parse external demo_config.json: " + e.getMessage());
            return false;
        }
    }

    private static void putIfNonNull(
            @NonNull SharedPreferences.Editor editor,
            @NonNull String key,
            @Nullable String value) {
        if (value != null && !value.isBlank()) {
            editor.putString(key, value.trim());
        }
    }

    @Nullable
    private static String optNonEmpty(@NonNull JSONObject json, @NonNull String key) {
        String value = json.optString(key, "");
        return value.isBlank() ? null : value.trim();
    }

    @NonNull
    private static String nonBlankOrDefault(@Nullable String value, @NonNull String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }

    @NonNull
    private static ProviderPreset parsePreset(@Nullable String raw) {
        if (raw == null) {
            return ProviderPreset.CHATGPT_REALTIME;
        }
        try {
            return ProviderPreset.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return ProviderPreset.CHATGPT_REALTIME;
        }
    }
}
