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

    void setNetworkAvailable(boolean online);

    @NonNull
    Subscription observeGlobalEnable(@NonNull Consumer<Boolean> listener);
}
