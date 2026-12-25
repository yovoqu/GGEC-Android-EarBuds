package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.List;
import java.util.Map;

/**
 * 统一模型池 Driven Port（由宿主配置与加密凭据库实现）：
 * 凭据仅在 {@link #resolveEndpoint} 发起调用瞬间读取，绝不泄漏至 Prompt/Snapshot/日志。
 */
public interface ModelPoolPort {

    @NonNull
    List<ModelDescriptor> listModels();

    @NonNull
    Map<ModelCapabilitySlot, ModelRef> globalDefaults();

    @NonNull
    Map<String, ModelRef> perAgentBindings();

    default void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef ref) {
    }

    @Nullable
    ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref);

    @Nullable
    String userCustomInstructions();

    boolean isMemoryEnabled();
}
