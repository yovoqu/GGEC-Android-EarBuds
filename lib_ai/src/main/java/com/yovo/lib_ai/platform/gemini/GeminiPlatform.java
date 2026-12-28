package com.yovo.lib_ai.platform.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.chat.OpenAiChatPartEncoder;
import com.yovo.lib_ai.chat.YoChatPartEncoder;
import com.yovo.lib_ai.chat.YoChatRequestPolicy;
import com.yovo.lib_ai.messages.YoMessagesPolicy;
import com.yovo.lib_ai.models.GeminiModelListing;
import com.yovo.lib_ai.models.YoModelCatalog;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelListing;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.responses.YoResponsesPolicy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 官方 Google Gemini 平台（Generative Language API）。
 *
 * <p>默认基址 {@code https://generativelanguage.googleapis.com}，通过请求头 {@code x-goog-api-key} 鉴权，
 * 原生提供 {@link YoProtocol#GEMINI_GENERATE_CONTENT}、Embeddings、TokenCounter 及模型列表。</p>
 */
public final class GeminiPlatform implements YoPlatform {

    public static final String ID = "gemini";
    public static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";
    public static final String HEADER_API_KEY = "x-goog-api-key";
    public static final String DEFAULT_MODEL = "gemini-2.5-pro";
    public static final String DEFAULT_FLASH_MODEL = "gemini-2.5-flash";
    public static final String DEFAULT_LIVE_MODEL = "gemini-2.5-flash-native-audio-preview";
    public static final List<YoProtocol> OFFERED = List.of(YoProtocol.GEMINI_GENERATE_CONTENT);

    private final String id;
    private final YoServiceTarget target;

    private GeminiPlatform(String id, YoServiceTarget target) {
        this.id = id;
        this.target = target;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 从平台返回的模型列表中推断推荐的最新 Gemini 旗舰对话模型；列表为空或无匹配时回落到 {@link #DEFAULT_MODEL}。
     */
    @NonNull
    public static String inferDefaultFlagshipModel(@Nullable List<YoModelInfo> models) {
        String selected = YoModelCatalog.inferLatestGeminiFlagship(models);
        return selected != null ? selected : DEFAULT_MODEL;
    }

    @NonNull
    @Override
    public String id() {
        return id;
    }

    @NonNull
    @Override
    public Set<YoProtocol> protocols() {
        return Set.copyOf(OFFERED);
    }

    @NonNull
    @Override
    public YoModelListing modelListing() {
        return new GeminiModelListing(target);
    }

    @Nullable
    @Override
    public YoServiceTarget chatTarget() {
        return null;
    }

    @Nullable
    @Override
    public YoServiceTarget responsesTarget() {
        return null;
    }

    @Nullable
    @Override
    public YoServiceTarget messagesTarget() {
        return null;
    }

    @NonNull
    @Override
    public YoServiceTarget geminiTarget() {
        return target;
    }

    @NonNull
    @Override
    public YoServiceTarget apiTarget() {
        return target;
    }

    @NonNull
    @Override
    public YoChatPartEncoder chatPartEncoder() {
        return OpenAiChatPartEncoder.INSTANCE;
    }

    @NonNull
    @Override
    public YoChatRequestPolicy chatPolicy() {
        return YoChatRequestPolicy.none();
    }

    @NonNull
    @Override
    public YoResponsesPolicy responsesPolicy() {
        return YoResponsesPolicy.none();
    }

    @NonNull
    @Override
    public YoMessagesPolicy messagesPolicy() {
        return YoMessagesPolicy.none();
    }

    @NonNull
    @Override
    public String toString() {
        return "GeminiPlatform{baseUrl=" + target.baseUrl() + ", apiKey=redacted}";
    }

    public static final class Builder {
        private String id = ID;
        private String baseUrl = DEFAULT_BASE_URL;
        private String apiKey;

        @NonNull
        public Builder id(@NonNull String id) {
            this.id = YoServiceTarget.requireText(id, "id");
            return this;
        }

        @NonNull
        public Builder baseUrl(@NonNull String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        @NonNull
        public Builder apiKey(@NonNull String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        @NonNull
        public GeminiPlatform build() {
            String key = YoServiceTarget.requireText(apiKey, "apiKey");
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put(HEADER_API_KEY, key);
            return new GeminiPlatform(id, new YoServiceTarget(baseUrl, headers));
        }
    }
}
