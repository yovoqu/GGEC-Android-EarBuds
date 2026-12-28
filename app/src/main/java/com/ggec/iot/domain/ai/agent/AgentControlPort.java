package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.port.Subscription;

import java.util.List;
import java.util.function.Consumer;

/**
 * 平台治理与动态模型查询专用领域端口（ISP 窄端口：供模型选择页与系统装配桥使用）。
 */
public interface AgentControlPort {

    @NonNull
    List<AgentModelOption> compatibleVoiceModels();

    boolean isGlobalEnabled();

    void setGlobalEnabled(boolean enabled);

    void refreshGlobalEnable();

    /** 当前是否有已连接终端支持设备端 AI 开关控制（纯能力声明，零设备硬编码）。 */
    boolean supportsDeviceAiSwitch();

    /** 订阅设备端 AI 开关能力可用性变化（终端连接/断连时实时推送）。 */
    @NonNull
    Subscription observeDeviceAiSwitchAvailable(@NonNull Consumer<Boolean> listener);

    /** 当前活跃连接终端是否属于穿戴陪伴类终端（决定 AI 消息时机默认值：触摸时 vs 实时对话）。 */
    default boolean isWearableCompanionConnected() {
        return supportsDeviceAiSwitch();
    }

    /** 订阅已连接终端形态画像变化（连接/断连穿戴或耳机终端时实时推送）。 */
    @NonNull
    default Subscription observeWearableProfileConnected(@NonNull Consumer<Boolean> listener) {
        return observeDeviceAiSwitchAvailable(listener);
    }

    void setNetworkAvailable(boolean online);

    @NonNull
    Subscription observeGlobalEnable(@NonNull Consumer<Boolean> listener);
}
