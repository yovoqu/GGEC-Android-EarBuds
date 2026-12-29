package com.ggec.iot.provider.biz_agent.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiPlatformTemplate;
import com.ggec.iot.domain.ai.model.AiProtocol;
import com.ggec.iot.domain.ai.model.AiSpeedResult;
import com.ggec.iot.domain.ai.port.AiCancellable;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiModelGateway;
import com.ggec.iot.domain.ai.port.AiPlatformCatalog;
import com.ggec.iot.domain.ai.port.AiSpeedTestGateway;
import com.ggec.iot.domain.ai.port.AiSpeedTestListener;
import com.ggec.iot.domain.ai.port.AiVoiceModelGateway;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ProviderCatalogApi;
import com.yovo.biz_agent.model.catalog.LatencyProbeListener;
import com.yovo.biz_agent.model.catalog.LatencyProbeResult;
import com.yovo.biz_agent.model.catalog.ProviderEndpointSpec;
import com.yovo.biz_agent.model.catalog.ProviderErrorKind;
import com.yovo.biz_agent.model.catalog.ProviderException;
import com.yovo.biz_agent.model.catalog.ProviderTemplate;
import com.yovo.biz_agent.model.catalog.RemoteModelCategory;
import com.yovo.biz_agent.model.catalog.RemoteModelFeature;
import com.yovo.biz_agent.model.catalog.RemoteModelInfo;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 平台目录、远端模型拉取与延迟测速薄适配器（经由 {@link ProviderCatalogApi} 翻译）。
 */
public final class AgentCatalogAdapter implements
        AiPlatformCatalog,
        AiModelGateway,
        AiVoiceModelGateway,
        AiSpeedTestGateway {

    private final ProviderCatalogApi catalogApi;
    private final AiCredentialStore credentials;
    private final List<AiPlatformTemplate> cachedTemplates;

    public AgentCatalogAdapter(
            @NonNull ProviderCatalogApi catalogApi,
            @NonNull AiCredentialStore credentials) {
        this.catalogApi = Objects.requireNonNull(catalogApi, "catalogApi");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        List<AiPlatformTemplate> mapped = new ArrayList<>();
        for (ProviderTemplate t : catalogApi.templates()) {
            AiPlatformTemplate template = toTemplateOrNull(t);
            if (template != null) {
                mapped.add(template);
            }
        }
        this.cachedTemplates = List.copyOf(mapped);
    }

    @Override
    public List<AiPlatformTemplate> templates() {
        return cachedTemplates;
    }

    @Override
    public String normalizeBaseUrl(String raw) {
        return catalogApi.normalizeBaseUrl(raw);
    }

    @Override
    public List<AiModel> fetch(AiPlatformConfig platform) {
        String apiKey = credentials.platformKey(platform.id());
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiFailure(AiFailureKind.AUTHENTICATION, "API key is not configured", null);
        }
        try {
            return mapModels(catalogApi.fetchModels(toEndpoint(platform, apiKey)));
        } catch (ProviderException e) {
            throw toFailure(e);
        }
    }

    @Override
    public List<AiModel> fetch(String baseUrl, String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiFailure(AiFailureKind.AUTHENTICATION, "API key is not configured", null);
        }
        try {
            return mapModels(catalogApi.fetchVoiceModels(baseUrl, apiKey));
        } catch (ProviderException e) {
            throw toFailure(e);
        }
    }

    @Override
    public AiCancellable run(AiPlatformConfig platform, List<String> modelIds, AiSpeedTestListener listener) {
        String apiKey = credentials.platformKey(platform.id());
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiFailure(AiFailureKind.AUTHENTICATION, "API key is not configured", null);
        }
        try {
            AgentSubscription sub = catalogApi.probeLatency(
                    toEndpoint(platform, apiKey),
                    modelIds,
                    new LatencyProbeListener() {
                        @Override
                        public void onStarted(@NonNull String modelId) {
                            listener.onStarted(modelId);
                        }

                        @Override
                        public void onResult(@NonNull LatencyProbeResult result) {
                            listener.onResult(toSpeedResult(result));
                        }

                        @Override
                        public void onComplete(boolean cancelled) {
                            listener.onComplete(cancelled);
                        }
                    });
            return sub::cancel;
        } catch (ProviderException e) {
            throw toFailure(e);
        }
    }

    @NonNull
    private static ProviderEndpointSpec toEndpoint(@NonNull AiPlatformConfig platform, @NonNull String apiKey) {
        return new ProviderEndpointSpec(
                platform.id(),
                platform.templateId(),
                platform.baseUrl(),
                platform.protocol().id(),
                apiKey);
    }

    @Nullable
    private static AiPlatformTemplate toTemplateOrNull(@NonNull ProviderTemplate t) {
        List<AiProtocol> protocols = new ArrayList<>(t.protocolIds().size());
        for (String id : t.protocolIds()) {
            AiProtocol.fromId(id).ifPresent(protocols::add);
        }
        if (protocols.isEmpty()) {
            return null;
        }
        return new AiPlatformTemplate(
                t.templateId(),
                t.displayName(),
                t.defaultBaseUrl(),
                protocols,
                t.custom(),
                t.apiKeyHint(),
                t.consoleUrl());
    }

    @NonNull
    private static List<AiModel> mapModels(@NonNull List<RemoteModelInfo> infos) {
        List<AiModel> out = new ArrayList<>(infos.size());
        for (RemoteModelInfo info : infos) {
            Set<AiModelFeature> features = EnumSet.noneOf(AiModelFeature.class);
            if (info.features().contains(RemoteModelFeature.VISION)) {
                features.add(AiModelFeature.VISION);
            }
            if (info.features().contains(RemoteModelFeature.REASONING)) {
                features.add(AiModelFeature.REASONING);
            }
            if (info.features().contains(RemoteModelFeature.TOOL_CALLING)) {
                features.add(AiModelFeature.TOOLS);
            }
            if (info.features().contains(RemoteModelFeature.NATIVE_FULL_DUPLEX)) {
                features.add(AiModelFeature.NATIVE_FULL_DUPLEX);
            }
            out.add(new AiModel(
                    info.id(),
                    info.displayName(),
                    info.contextWindow(),
                    info.maxOutputTokens(),
                    features,
                    false,
                    mapCategory(info.category())));
        }
        return List.copyOf(out);
    }

    @NonNull
    private static AiModelCategory mapCategory(@NonNull RemoteModelCategory c) {
        return switch (c) {
            case TEXT -> AiModelCategory.TEXT;
            case VISION -> AiModelCategory.VISION;
            case OMNI -> AiModelCategory.OMNI;
            case SPEECH_RECOGNITION -> AiModelCategory.SPEECH_RECOGNITION;
            case SPEECH_SYNTHESIS -> AiModelCategory.SPEECH_SYNTHESIS;
            case EMBEDDING -> AiModelCategory.EMBEDDING;
            case REALTIME -> AiModelCategory.REALTIME;
            case LIVE -> AiModelCategory.LIVE;
            case IMAGE_GENERATION -> AiModelCategory.IMAGE_GENERATION;
            case VIDEO_GENERATION -> AiModelCategory.VIDEO_GENERATION;
            case RERANK -> AiModelCategory.RERANK;
            case MODERATION -> AiModelCategory.MODERATION;
            case OTHER -> AiModelCategory.OTHER;
        };
    }

    @NonNull
    private static AiSpeedResult toSpeedResult(@NonNull LatencyProbeResult r) {
        AiSpeedResult.Status status = switch (r.status()) {
            case OK -> AiSpeedResult.Status.OK;
            case FAILED -> AiSpeedResult.Status.FAILED;
            case TIMEOUT -> AiSpeedResult.Status.TIMEOUT;
        };
        AiFailureKind kind = r.errorKind() == null ? null : mapErrorKind(r.errorKind());
        return new AiSpeedResult(
                r.modelId(),
                status,
                r.firstTokenMillis(),
                r.totalMillis(),
                kind,
                r.message(),
                0L,
                r.outputTokens());
    }

    @NonNull
    private static AiFailure toFailure(@NonNull ProviderException e) {
        return new AiFailure(mapErrorKind(e.kind()), e.getMessage(), e);
    }

    @NonNull
    private static AiFailureKind mapErrorKind(@Nullable ProviderErrorKind kind) {
        if (kind == null) {
            return AiFailureKind.UNKNOWN;
        }
        return switch (kind) {
            case AUTHENTICATION -> AiFailureKind.AUTHENTICATION;
            case PERMISSION -> AiFailureKind.PERMISSION;
            case QUOTA -> AiFailureKind.QUOTA;
            case RATE_LIMITED -> AiFailureKind.RATE_LIMITED;
            case NOT_FOUND -> AiFailureKind.NOT_FOUND;
            case BAD_REQUEST -> AiFailureKind.BAD_REQUEST;
            case CONTENT_FILTERED -> AiFailureKind.CONTENT_FILTERED;
            case CONTEXT_LENGTH -> AiFailureKind.CONTEXT_LENGTH;
            case UNSUPPORTED_PARAM -> AiFailureKind.UNSUPPORTED_PARAM;
            case OVERLOADED -> AiFailureKind.OVERLOADED;
            case SERVER -> AiFailureKind.SERVER;
            case NETWORK -> AiFailureKind.NETWORK;
            case TIMEOUT -> AiFailureKind.TIMEOUT;
            case CANCELLED -> AiFailureKind.CANCELLED;
            case UNSUPPORTED_CAPABILITY -> AiFailureKind.UNSUPPORTED_CAPABILITY;
            case PROTOCOL -> AiFailureKind.PROTOCOL;
            case UNKNOWN -> AiFailureKind.UNKNOWN;
        };
    }
}
