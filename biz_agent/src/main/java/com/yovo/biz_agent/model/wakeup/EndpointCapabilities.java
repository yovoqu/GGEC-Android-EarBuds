package com.yovo.biz_agent.model.wakeup;

/**
 * 终端能力契约（Meta Muse Gadget 范式，零具体硬件产品名称）：
 * 描述任意物理终端或本地 UI 通道所具备的感知、唤醒与工具能力。
 */
public record EndpointCapabilities(
        boolean explicitCommandTrigger,
        boolean continuousAmbientStream,
        boolean hardwareVad,
        boolean visionCapture,
        boolean deviceTools) {

    /** 标准显式语音交互终端（如标准蓝牙音频外设）。 */
    public static final EndpointCapabilities EXPLICIT_AUDIO_ENDPOINT =
            new EndpointCapabilities(true, false, false, false, false);

    /** 多模态持续感知穿戴终端。 */
    public static final EndpointCapabilities MULTIMODAL_AMBIENT_ENDPOINT =
            new EndpointCapabilities(true, true, false, true, true);

    /** 本地手机端。 */
    public static final EndpointCapabilities LOCAL_PHONE_ENDPOINT =
            new EndpointCapabilities(true, false, false, false, false);
}
