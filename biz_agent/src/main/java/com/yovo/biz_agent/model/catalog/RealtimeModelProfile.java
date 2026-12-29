package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.EnumSet;
import java.util.Set;

/**
 * 实时语音模型的权威协议能力画像（由 `:biz_agent` 经 `:lib_ai` 真源投影给宿主应用，
 * 杜绝宿主层按模型字符串前缀硬编码猜测能力）。
 */
public record RealtimeModelProfile(
        boolean audioBidi,
        boolean visionInput,
        boolean toolCalling,
        boolean semanticVad,
        boolean perTurnInstructions,
        boolean nativeFullDuplex,
        int maxImagePayloadBytes,
        boolean clientDelegation,
        boolean liveContextInjection) {

    public RealtimeModelProfile(
            boolean audioBidi,
            boolean visionInput,
            boolean toolCalling,
            boolean semanticVad,
            boolean perTurnInstructions,
            boolean nativeFullDuplex,
            int maxImagePayloadBytes) {
        this(
                audioBidi,
                visionInput,
                toolCalling,
                semanticVad,
                perTurnInstructions,
                nativeFullDuplex,
                maxImagePayloadBytes,
                nativeFullDuplex,
                nativeFullDuplex);
    }

    public RealtimeModelProfile {
        maxImagePayloadBytes = Math.max(0, maxImagePayloadBytes);
    }

    /** 是否为全能力实时模型（同时支持双向语音、视觉上下文与工具调用）。 */
    public boolean isFullFeatured() {
        return audioBidi && visionInput && toolCalling;
    }

    /** 转换为平台内部 {@link ModelCapability} 集合。 */
    @NonNull
    public Set<ModelCapability> toModelCapabilities() {
        EnumSet<ModelCapability> caps = EnumSet.noneOf(ModelCapability.class);
        if (audioBidi) {
            caps.add(ModelCapability.AUDIO_BIDI);
        }
        if (visionInput) {
            caps.add(ModelCapability.VISION_IMAGE);
        }
        if (toolCalling) {
            caps.add(ModelCapability.TOOL_CALLING);
        }
        if (semanticVad) {
            caps.add(ModelCapability.SEMANTIC_VAD);
        }
        if (perTurnInstructions) {
            caps.add(ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
        }
        if (nativeFullDuplex) {
            caps.add(ModelCapability.NATIVE_FULL_DUPLEX);
        }
        if (clientDelegation) {
            caps.add(ModelCapability.CLIENT_DELEGATION);
        }
        if (liveContextInjection) {
            caps.add(ModelCapability.LIVE_CONTEXT_INJECTION);
        }
        return Set.copyOf(caps);
    }
}
