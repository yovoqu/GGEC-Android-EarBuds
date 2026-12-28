package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.media.MediaModality;

import java.util.Objects;
import java.util.Set;

/**
 * 泛化终端能力契约（零具体硬件产品名称、零视觉硬编码）：
 * 描述任意物理终端或本地通道所具备的触发、唤醒、媒体感知模态与外设工具能力。
 */
public record EndpointCapabilities(
        boolean explicitCommandTrigger,
        boolean continuousAmbientStream,
        boolean hardwareVad,
        @NonNull Set<MediaModality> supportedModalities,
        boolean deviceTools) {

    /** 标准显式语音交互终端。 */
    public static final EndpointCapabilities EXPLICIT_AUDIO_ENDPOINT =
            new EndpointCapabilities(true, false, false, Set.of(MediaModality.AUDIO), false);

    /** 多模态持续感知终端。 */
    public static final EndpointCapabilities MULTIMODAL_AMBIENT_ENDPOINT =
            new EndpointCapabilities(true, true, false, Set.of(MediaModality.AUDIO, MediaModality.IMAGE), true);

    /** 本地终端。 */
    public static final EndpointCapabilities LOCAL_PHONE_ENDPOINT =
            new EndpointCapabilities(true, false, false, Set.of(MediaModality.AUDIO), false);

    public EndpointCapabilities {
        supportedModalities = Set.copyOf(Objects.requireNonNull(supportedModalities, "supportedModalities"));
    }

    public boolean supportsModality(@NonNull MediaModality modality) {
        return supportedModalities.contains(modality);
    }
}
