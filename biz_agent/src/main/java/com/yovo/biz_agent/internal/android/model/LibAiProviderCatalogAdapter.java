package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ProviderCatalogApi;
import com.yovo.biz_agent.model.catalog.LatencyProbeListener;
import com.yovo.biz_agent.model.catalog.LatencyProbeResult;
import com.yovo.biz_agent.model.catalog.ProviderEndpointSpec;
import com.yovo.biz_agent.model.catalog.ProviderErrorKind;
import com.yovo.biz_agent.model.catalog.ProviderException;
import com.yovo.biz_agent.model.catalog.ProviderTemplate;
import com.yovo.biz_agent.model.catalog.RealtimeModelProfile;
import com.yovo.biz_agent.model.catalog.RemoteModelCategory;
import com.yovo.biz_agent.model.catalog.RemoteModelFeature;
import com.yovo.biz_agent.model.catalog.RemoteModelInfo;
import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.catalog.YoPlatformDescriptor;
import com.yovo.lib_ai.catalog.YoPlatformSettings;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.spec.YoModality;
import com.yovo.lib_ai.models.spec.YoModelCapability;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.models.spec.YoModelSpec;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;
import com.yovo.lib_ai.probe.YoProbeListener;
import com.yovo.lib_ai.probe.YoProbePlan;
import com.yovo.lib_ai.probe.YoProbeResult;
import com.yovo.lib_ai.probe.YoProbeSummary;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * {@link ProviderCatalogApi} 的 `:lib_ai` 适配器：统一收口平台模板（含 Google Gemini）、
 * BaseURL 规范化、远端模型列表拉取（文本与实时语音）以及并发延迟测速探针。
 */
public final class LibAiProviderCatalogAdapter implements ProviderCatalogApi {

    private static final String VOICE_MODELS_INSTANCE_ID = "voice-models";
    private static final int PROBE_CONCURRENCY = 3;
    private static final long PROBE_TIMEOUT_MILLIS = 25_000L;
    private static final long VOICE_CONNECT_TIMEOUT_MILLIS = 15_000L;
    private static final long VOICE_READ_TIMEOUT_MILLIS = 30_000L;
    private static final long VOICE_WRITE_TIMEOUT_MILLIS = 30_000L;

    private final LibAiClientPool pool;
    private final List<ProviderTemplate> templates;

    public LibAiProviderCatalogAdapter(@NonNull LibAiClientPool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
        List<ProviderTemplate> mapped = new ArrayList<>();
        for (YoPlatformDescriptor descriptor : YoPlatformCatalog.standard().descriptors()) {
            List<String> protocolIds = new ArrayList<>();
            for (YoProtocol p : descriptor.protocols()) {
                protocolIds.add(p.id());
            }
            mapped.add(new ProviderTemplate(
                    descriptor.templateId(),
                    descriptor.displayName(),
                    descriptor.defaultBaseUrl(),
                    protocolIds,
                    descriptor.custom(),
                    descriptor.apiKeyHint(),
                    descriptor.consoleUrl()));
        }
        this.templates = List.copyOf(mapped);
    }

    @NonNull
    @Override
    public List<ProviderTemplate> templates() {
        return templates;
    }

    @NonNull
    @Override
    public String normalizeBaseUrl(@Nullable String raw) {
        return normalizeForRequest(raw);
    }

    @NonNull
    @Override
    public List<RemoteModelInfo> fetchModels(@NonNull ProviderEndpointSpec endpoint) throws ProviderException {
        Objects.requireNonNull(endpoint, "endpoint");
        if (endpoint.apiKey().isBlank()) {
            throw new ProviderException(ProviderErrorKind.AUTHENTICATION, "API key is not configured", null);
        }
        try (LibAiClientPool.Lease lease = pool.acquire(
                endpoint.instanceId(), endpoint.templateId(), endpoint.baseUrl(), endpoint.apiKey())) {
            return mapModels(lease.client().models(endpoint.instanceId()).list(), endpoint.baseUrl());
        } catch (RuntimeException error) {
            throw LibAiErrorMapper.toProviderException(error, endpoint.apiKey());
        }
    }

    @NonNull
    @Override
    public List<RemoteModelInfo> fetchVoiceModels(@NonNull String baseUrl, @NonNull String apiKey)
            throws ProviderException {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(apiKey, "apiKey");
        if (apiKey.isBlank()) {
            throw new ProviderException(ProviderErrorKind.AUTHENTICATION, "API key is not configured", null);
        }
        String effectiveUrl = normalizeForRequest(baseUrl);
        String templateId = effectiveUrl.toLowerCase(Locale.ROOT).contains("generativelanguage.googleapis.com")
                ? GeminiPlatform.ID
                : YoPlatformCatalog.OPENAI_COMPATIBLE;
        YoPlatform platform = YoPlatformCatalog.standard().create(
                YoPlatformSettings.builder(templateId)
                        .instanceId(VOICE_MODELS_INSTANCE_ID)
                        .apiKey(apiKey)
                        .baseUrl(effectiveUrl)
                        .build());
        try (YoAiClient client = YoAiClient.builder()
                .platform(platform)
                .maxRetries(2)
                .connectTimeoutMillis(VOICE_CONNECT_TIMEOUT_MILLIS)
                .readTimeoutMillis(VOICE_READ_TIMEOUT_MILLIS)
                .writeTimeoutMillis(VOICE_WRITE_TIMEOUT_MILLIS)
                .callbackExecutor(Runnable::run)
                .build()) {
            return mapModels(client.models().list(), baseUrl);
        } catch (RuntimeException error) {
            throw LibAiErrorMapper.toProviderException(error, apiKey);
        }
    }

    @NonNull
    @Override
    public RealtimeModelProfile describeRealtimeModel(@NonNull String baseUrl, @NonNull String modelId) {
        YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(baseUrl, modelId);
        return new RealtimeModelProfile(
                caps.audioBidi(),
                caps.visionInput(),
                caps.toolCalling(),
                caps.semanticVad(),
                caps.perTurnInstructions(),
                caps.nativeFullDuplex(),
                caps.maxImagePayloadBytes());
    }

    @NonNull
    @Override
    public AgentSubscription probeLatency(
            @NonNull ProviderEndpointSpec endpoint,
            @NonNull List<String> modelIds,
            @NonNull LatencyProbeListener listener) throws ProviderException {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(modelIds, "modelIds");
        Objects.requireNonNull(listener, "listener");
        if (endpoint.apiKey().isBlank()) {
            throw new ProviderException(ProviderErrorKind.AUTHENTICATION, "API key is not configured", null);
        }
        YoProtocol protocol = resolveProbeProtocol(endpoint);
        if (protocol == null) {
            throw new ProviderException(
                    ProviderErrorKind.PROTOCOL,
                    "Unsupported protocol: " + endpoint.protocolId(),
                    null);
        }
        LibAiClientPool.Lease lease = null;
        try {
            lease = pool.acquire(
                    endpoint.instanceId(), endpoint.templateId(), endpoint.baseUrl(), endpoint.apiKey());
            LibAiClientPool.Lease held = lease;
            YoProbePlan plan = YoProbePlan.builder()
                    .protocol(protocol)
                    .models(modelIds)
                    .concurrency(PROBE_CONCURRENCY)
                    .timeoutMillis(PROBE_TIMEOUT_MILLIS)
                    .build();
            YoAiCall call = lease.client().latencyProbe(endpoint.instanceId()).run(plan, new YoProbeListener() {
                @Override
                public void onStarted(String model) {
                    listener.onStarted(model);
                }

                @Override
                public void onResult(YoProbeResult result) {
                    listener.onResult(mapProbeResult(result));
                }

                @Override
                public void onComplete(YoProbeSummary summary) {
                    held.close();
                    listener.onComplete(summary.cancelled());
                }
            });
            return call::cancel;
        } catch (RuntimeException error) {
            if (lease != null) {
                lease.close();
            }
            throw LibAiErrorMapper.toProviderException(error, endpoint.apiKey());
        }
    }

    @Nullable
    static YoProtocol resolveProbeProtocol(@NonNull ProviderEndpointSpec endpoint) {
        String raw = endpoint.protocolId().trim();
        int sep = raw.indexOf('|');
        String protocolToken = sep > 0 ? raw.substring(sep + 1).trim() : raw;
        YoProtocol parsed = YoProtocol.fromId(protocolToken.toLowerCase(Locale.ROOT));
        if (parsed != null) {
            return parsed;
        }
        if (GeminiPlatform.ID.equalsIgnoreCase(endpoint.templateId().trim())
                || endpoint.baseUrl().toLowerCase(Locale.ROOT).contains("generativelanguage.googleapis.com")) {
            return YoProtocol.GEMINI_GENERATE_CONTENT;
        }
        return null;
    }

    @NonNull
    public static String normalizeForRequest(@Nullable String raw) {
        String normalized = YoPlatformCatalog.normalizeBaseUrl(raw == null ? "" : raw);
        if (normalized.isEmpty()) {
            return "";
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.contains("dashscope") || lower.contains("aliyuncs")) {
            if (lower.endsWith("/compatible-mode")) {
                return normalized + "/v1";
            }
            if (!lower.endsWith("/compatible-mode/v1")) {
                return normalized + "/compatible-mode/v1";
            }
        }
        return normalized;
    }

    @NonNull
    private static List<RemoteModelInfo> mapModels(
            @NonNull List<YoModelInfo> infos,
            @NonNull String baseUrl) {
        List<YoModelInfo> selectable = new ArrayList<>();
        for (YoModelInfo info : infos) {
            if (info != null) {
                selectable.add(info);
            }
        }
        selectable.sort(Comparator.comparingLong(LibAiProviderCatalogAdapter::recency).reversed()
                .thenComparing(info -> info.displayName().toLowerCase(Locale.ROOT)));
        List<RemoteModelInfo> result = new ArrayList<>(selectable.size());
        for (YoModelInfo info : selectable) {
            YoModelSpec spec = info.spec();
            Set<RemoteModelFeature> features = EnumSet.noneOf(RemoteModelFeature.class);
            if (spec.accepts(YoModality.IMAGE) || spec.accepts(YoModality.VIDEO)) {
                features.add(RemoteModelFeature.VISION);
            }
            if (spec.reasoning().reasons()) {
                features.add(RemoteModelFeature.REASONING);
            }
            if (spec.supports(YoModelCapability.FUNCTION_CALLING)) {
                features.add(RemoteModelFeature.TOOL_CALLING);
            }
            if (spec.category() == YoModelCategory.REALTIME) {
                YoRealtimeCapabilities rt = YoRealtimeCapabilities.resolve(baseUrl, info.id());
                if (rt.visionInput()) {
                    features.add(RemoteModelFeature.VISION);
                }
                if (rt.toolCalling()) {
                    features.add(RemoteModelFeature.TOOL_CALLING);
                }
                if (rt.nativeFullDuplex()) {
                    features.add(RemoteModelFeature.NATIVE_FULL_DUPLEX);
                }
            }
            result.add(new RemoteModelInfo(
                    info.id(),
                    info.displayName(),
                    spec.limits().contextWindow(),
                    spec.limits().maxOutputTokens(),
                    features,
                    mapCategory(spec.category())));
        }
        return List.copyOf(result);
    }

    private static long recency(@NonNull YoModelInfo info) {
        return info.createdAtMillis() > 0 ? info.createdAtMillis() : Long.MIN_VALUE;
    }

    @NonNull
    private static RemoteModelCategory mapCategory(@NonNull YoModelCategory category) {
        return switch (category) {
            case TEXT -> RemoteModelCategory.TEXT;
            case VISION -> RemoteModelCategory.VISION;
            case OMNI -> RemoteModelCategory.OMNI;
            case SPEECH_RECOGNITION -> RemoteModelCategory.SPEECH_RECOGNITION;
            case SPEECH_SYNTHESIS -> RemoteModelCategory.SPEECH_SYNTHESIS;
            case EMBEDDING -> RemoteModelCategory.EMBEDDING;
            case REALTIME -> RemoteModelCategory.REALTIME;
            case IMAGE_GENERATION -> RemoteModelCategory.IMAGE_GENERATION;
            case VIDEO_GENERATION -> RemoteModelCategory.VIDEO_GENERATION;
            case RERANK -> RemoteModelCategory.RERANK;
            case MODERATION -> RemoteModelCategory.MODERATION;
            case OTHER -> RemoteModelCategory.OTHER;
        };
    }

    @NonNull
    private static LatencyProbeResult mapProbeResult(@NonNull YoProbeResult result) {
        LatencyProbeResult.Status status = switch (result.status()) {
            case OK -> LatencyProbeResult.Status.OK;
            case FAILED -> LatencyProbeResult.Status.FAILED;
            case TIMEOUT -> LatencyProbeResult.Status.TIMEOUT;
        };
        ProviderErrorKind kind = result.errorKind() == null
                ? null
                : LibAiErrorMapper.toProviderKind(result.errorKind());
        return new LatencyProbeResult(
                result.model(),
                status,
                result.firstTokenMillis(),
                result.totalMillis(),
                kind,
                result.message(),
                result.outputTokens());
    }
}
