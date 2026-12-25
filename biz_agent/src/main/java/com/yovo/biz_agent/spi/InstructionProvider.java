package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 能力感知的动态提示词提供端口。 */
@FunctionalInterface
public interface InstructionProvider {
    @NonNull
    String resolve(@NonNull Set<ModelCapability> activeModelCapabilities);
}
