package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.policy.VoiceModelPolicy;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 语音交流模式的配置聚合：当前选哪一家 + 每一家自己的状态 + 通话默认双工模式。
 *
 * <p>领域模型包含三份正交状态：
 * <ul>
 *   <li>{@link #model}：当前选中的服务商，只是一个指针；</li>
 *   <li>{@link #providers}：按服务商索引的 {@link AiVoiceProvider}，地址、选中模型、方言、
 *       已拉列表都挂在自己名下；</li>
 *   <li>{@link #defaultDuplex}：发起新通话时默认采用的通信方式（全双工 / 半双工）。</li>
 * </ul>
 * 切换服务商或切换默认双工模式互不影响。</p>
 *
 * <p>Key 不在领域里：每家"是否已填 Key"只作为事实 {@link #configuredProviders} 存在，
 * 明文密钥由 {@code AiCredentialStore} 在建立连接/拉取模型的那一刻提供。</p>
 */
public record AiVoiceConfig(
        @NonNull AiVoiceModel model,
        @NonNull Set<AiVoiceModel> configuredProviders,
        @NonNull Map<AiVoiceModel, AiVoiceProvider> providers,
        @NonNull VoiceDuplex defaultDuplex,
        @NonNull AiMessageTiming wearableMessageTiming,
        @NonNull AiMessageTiming audioDeviceMessageTiming) {

    public static final AiVoiceConfig DEFAULT = new AiVoiceConfig(
            AiVoiceModel.defaultModel(),
            Set.of(),
            Map.of(),
            VoiceDuplex.defaultMode(),
            AiMessageTiming.defaultForWearable(),
            AiMessageTiming.defaultForAudioDevice());

    public AiVoiceConfig(
            @NonNull AiVoiceModel model,
            @NonNull Set<AiVoiceModel> configuredProviders,
            @NonNull Map<AiVoiceModel, AiVoiceProvider> providers,
            @NonNull VoiceDuplex defaultDuplex) {
        this(model, configuredProviders, providers, defaultDuplex,
                AiMessageTiming.defaultForWearable(), AiMessageTiming.defaultForAudioDevice());
    }

    public AiVoiceConfig(
            @NonNull AiVoiceModel model,
            @NonNull Set<AiVoiceModel> configuredProviders,
            @NonNull Map<AiVoiceModel, AiVoiceProvider> providers) {
        this(model, configuredProviders, providers, VoiceDuplex.defaultMode());
    }

    public AiVoiceConfig {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(defaultDuplex, "defaultDuplex");
        Objects.requireNonNull(wearableMessageTiming, "wearableMessageTiming");
        Objects.requireNonNull(audioDeviceMessageTiming, "audioDeviceMessageTiming");
        EnumSet<AiVoiceModel> configured = EnumSet.noneOf(AiVoiceModel.class);
        for (AiVoiceModel provider : configuredProviders) {
            if (provider != null) {
                configured.add(provider);
            }
        }
        configuredProviders = Collections.unmodifiableSet(configured);
        EnumMap<AiVoiceModel, AiVoiceProvider> stateCopy = new EnumMap<>(AiVoiceModel.class);
        for (Map.Entry<AiVoiceModel, AiVoiceProvider> entry : providers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                stateCopy.put(entry.getKey(), entry.getValue());
            }
        }
        providers = Collections.unmodifiableMap(stateCopy);
    }

    /** 当前这一家自己的状态；没配过就是 {@link AiVoiceProvider#EMPTY}。 */
    @NonNull
    public AiVoiceProvider provider() {
        return providers.getOrDefault(model, AiVoiceProvider.EMPTY);
    }

    /** 只选了模型还不算配好：没有 Key 就连不上，通话入口不该放出去。 */
    public boolean configured() {
        return configuredProviders.contains(model);
    }

    /** 当前这一家改过的接口地址；空串表示用厂商预设。 */
    @NonNull
    public String baseUrl() {
        return provider().baseUrl();
    }

    /** 真正去连的主机。没改过地址时用厂商预设。 */
    @NonNull
    public String effectiveBaseUrl() {
        String override = baseUrl();
        return override.isEmpty() ? model.baseUrl() : override;
    }

    /** 当前这一家选中的实时模型 id；空串表示用厂商预设。 */
    @NonNull
    public String realtimeModelId() {
        return provider().realtimeModelId();
    }

    /** 当前这一家已拉到的可对话实时模型（自动过滤旧缓存中的非对话专用模型）。 */
    @NonNull
    public List<AiModel> realtimeModels() {
        return VoiceModelPolicy.conversationalRealtime(provider().realtimeModels());
    }

    /**
     * 真正去连的实时模型。拉取过、选了、而且它确实是实时类别时才用那个 id，否则用厂商预设。
     *
     * <p>只认实时类别：服务商目录里聊天模型排在最前，若把「列表里第一个」直接当成实时模型，
     * 通话会拿一个文本模型去连 realtime 端点并失败。</p>
     */
    @NonNull
    public String resolvedRealtimeModel() {
        String selected = realtimeModelId();
        return selected.isEmpty() || !isRealtime(selected) ? model.realtimeModel() : selected;
    }

    private boolean isRealtime(@NonNull String id) {
        for (AiModel listed : realtimeModels()) {
            if (listed.id().equals(id)) {
                return listed.category() == AiModelCategory.REALTIME
                        || listed.category() == AiModelCategory.LIVE;
            }
        }
        return false;
    }

    /** 按设备形态画像返回生效的 AI 消息时机（穿戴陪伴终端默认触摸时，耳机/手机默认实时对话）。 */
    @NonNull
    public AiMessageTiming messageTimingForWearable(boolean wearableProfile) {
        return wearableProfile ? wearableMessageTiming : audioDeviceMessageTiming;
    }

    @NonNull
    public AiVoiceConfig withMessageTimingForWearable(boolean wearableProfile, @NonNull AiMessageTiming next) {
        Objects.requireNonNull(next, "next");
        if (wearableProfile) {
            return next == wearableMessageTiming ? this
                    : new AiVoiceConfig(model, configuredProviders, providers, defaultDuplex,
                    next, audioDeviceMessageTiming);
        }
        return next == audioDeviceMessageTiming ? this
                : new AiVoiceConfig(model, configuredProviders, providers, defaultDuplex,
                wearableMessageTiming, next);
    }

    /**
     * 换服务商：只移动指针，保留每一家自己的地址、选中模型、方言与已拉列表。
     * 这正是修复"切走再切回，模型不见了"的地方。
     */
    @NonNull
    public AiVoiceConfig withModel(@NonNull AiVoiceModel next) {
        Objects.requireNonNull(next, "model");
        return next == model ? this : new AiVoiceConfig(
                next, configuredProviders, providers, defaultDuplex,
                wearableMessageTiming, audioDeviceMessageTiming);
    }

    /** 更换新通话的默认双工模式（全双工 / 半双工），不影响各服务商自身状态。 */
    @NonNull
    public AiVoiceConfig withDefaultDuplex(@NonNull VoiceDuplex next) {
        Objects.requireNonNull(next, "defaultDuplex");
        return next == defaultDuplex ? this : new AiVoiceConfig(
                model, configuredProviders, providers, next,
                wearableMessageTiming, audioDeviceMessageTiming);
    }

    /** 用密钥库扫描结果整体刷新"已填 Key"集合，保留服务商状态与默认双工模式。 */
    @NonNull
    public AiVoiceConfig withConfiguredProviders(@NonNull Set<AiVoiceModel> configured) {
        Objects.requireNonNull(configured, "configured");
        AiVoiceConfig updated = new AiVoiceConfig(
                model, configured, providers, defaultDuplex,
                wearableMessageTiming, audioDeviceMessageTiming);
        return updated.configuredProviders.equals(configuredProviders) ? this : updated;
    }

    /** 记录指定服务商是否已填 Key；真正的密钥写入由用例调用凭证端口完成。 */
    @NonNull
    public AiVoiceConfig withConfiguredFor(@NonNull AiVoiceModel owner, boolean configured) {
        Objects.requireNonNull(owner, "owner");
        EnumSet<AiVoiceModel> next = EnumSet.noneOf(AiVoiceModel.class);
        next.addAll(configuredProviders);
        if (configured) {
            next.add(owner);
        } else {
            next.remove(owner);
        }
        return new AiVoiceConfig(model, next, providers, defaultDuplex,
                wearableMessageTiming, audioDeviceMessageTiming);
    }

    /** 记录当前这一家是否已填 Key；真正的密钥写入由用例调用凭证端口完成。 */
    @NonNull
    public AiVoiceConfig withConfigured(boolean configured) {
        return withConfiguredFor(model, configured);
    }

    /** 改指定服务商的接口地址，不改变当前活跃服务商指针。空串恢复成厂商预设。必须是 http 或 https。 */
    @NonNull
    public AiVoiceConfig withBaseUrlFor(@NonNull AiVoiceModel owner, @NonNull String url) {
        Objects.requireNonNull(owner, "owner");
        String normalized = AiVoiceProvider.normalizeBaseUrl(url);
        if (!normalized.isEmpty()
                && !normalized.startsWith("https://")
                && !normalized.startsWith("http://")) {
            throw new IllegalArgumentException("baseUrl must start with http:// or https://");
        }
        AiVoiceProvider current = providers.getOrDefault(owner, AiVoiceProvider.EMPTY);
        List<AiModel> models = VoiceModelPolicy.conversationalRealtime(current.realtimeModels());
        return withProviderFor(owner, new AiVoiceProvider(normalized, current.realtimeModelId(), models));
    }

    /** 改当前这一家的接口地址。空串恢复成厂商预设。必须是 http 或 https。 */
    @NonNull
    public AiVoiceConfig withBaseUrl(@NonNull String url) {
        return withBaseUrlFor(model, url);
    }

    /** 在指定服务商已拉取的模型列表里选择实时模型，不改变当前活跃服务商指针。 */
    @NonNull
    public AiVoiceConfig withRealtimeModelFor(@NonNull AiVoiceModel owner, @NonNull String modelId) {
        Objects.requireNonNull(owner, "owner");
        String id = modelId.strip();
        AiVoiceProvider current = providers.getOrDefault(owner, AiVoiceProvider.EMPTY);
        List<AiModel> models = VoiceModelPolicy.conversationalRealtime(current.realtimeModels());
        if (id.isEmpty() || !AiVoiceProvider.contains(models, id)) {
            throw new IllegalArgumentException("realtime model is not in the fetched list");
        }
        return withProviderFor(owner, new AiVoiceProvider(current.baseUrl(), id, models));
    }

    /** 只在当前这一家已拉取的模型列表里选；不在列表里抛 {@link IllegalArgumentException}。 */
    @NonNull
    public AiVoiceConfig withRealtimeModel(@NonNull String modelId) {
        return withRealtimeModelFor(model, modelId);
    }

    /** 用刚拉到的实时模型替换当前这一家的候选；当前选择还在新列表里就留着，否则改选第一项。 */
    @NonNull
    public AiVoiceConfig withRealtimeModels(@NonNull List<AiModel> models) {
        return withRealtimeModelsFor(model, models);
    }

    /**
     * 把拉取结果写回<b>发起请求的那一家</b>，而不是"写入时恰好选中的那一家"。
     *
     * <p>网络返回可能晚于用户切换服务商；按 active 写会把 Qwen 的结果写进 ChatGPT。
     * 拉取用例在开始时捕获 provider id，回来时用这个入口落到正确归属。</p>
     */
    @NonNull
    public AiVoiceConfig withRealtimeModelsFor(@NonNull AiVoiceModel owner, @NonNull List<AiModel> models) {
        Objects.requireNonNull(owner, "owner");
        AiVoiceProvider current = providers.getOrDefault(owner, AiVoiceProvider.EMPTY);
        // 统一按 VoiceModelPolicy.rankRealtimeModels 排序：第 0 项即功能最全的最新旗舰模型，
        // 与 UI 分组列表第一组首项严格一致。
        List<AiModel> ranked = VoiceModelPolicy.rankRealtimeModels(
                AiVoiceProvider.cleanModels(models));
        String selected = current.realtimeModelId();
        if (!AiVoiceProvider.contains(ranked, selected)) {
            selected = ranked.isEmpty() ? "" : ranked.get(0).id();
        }
        AiVoiceProvider updated = new AiVoiceProvider(current.baseUrl(), selected, ranked);
        EnumMap<AiVoiceModel, AiVoiceProvider> map = new EnumMap<>(AiVoiceModel.class);
        map.putAll(providers);
        if (updated.isEmpty()) {
            map.remove(owner);
        } else {
            map.put(owner, updated);
        }
        return new AiVoiceConfig(model, configuredProviders, map, defaultDuplex,
                wearableMessageTiming, audioDeviceMessageTiming);
    }

    @NonNull
    private AiVoiceConfig withProviderFor(@NonNull AiVoiceModel owner, @NonNull AiVoiceProvider next) {
        EnumMap<AiVoiceModel, AiVoiceProvider> map = new EnumMap<>(AiVoiceModel.class);
        map.putAll(providers);
        if (next.isEmpty()) {
            map.remove(owner);
        } else {
            map.put(owner, next);
        }
        return new AiVoiceConfig(model, configuredProviders, map, defaultDuplex,
                wearableMessageTiming, audioDeviceMessageTiming);
    }
}
