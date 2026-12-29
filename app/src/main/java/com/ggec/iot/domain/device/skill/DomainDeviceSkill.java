package com.ggec.iot.domain.device.skill;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 应用领域侧纯 Java 设备技能抽象（隔离 {@code :lib_device_skill} 与具体硬件 Biz 模块）：
 * 封装设备简介、{@code SKILL.md}、紧凑提示词摘要、四维工具契约与统一执行回调。
 */
public interface DomainDeviceSkill {

    record Snapshot(
            @NonNull String skillId,
            @NonNull String deviceCategory,
            @NonNull String displayName,
            @NonNull String modelId,
            @NonNull String summary,
            @NonNull String skillMarkdown,
            @NonNull String compactPromptSummary,
            @NonNull String contentHash,
            @NonNull List<AiToolSpec> operations) {

        public Snapshot {
            Objects.requireNonNull(skillId, "skillId");
            Objects.requireNonNull(deviceCategory, "deviceCategory");
            Objects.requireNonNull(displayName, "displayName");
            modelId = modelId == null ? "" : modelId;
            Objects.requireNonNull(summary, "summary");
            Objects.requireNonNull(skillMarkdown, "skillMarkdown");
            Objects.requireNonNull(compactPromptSummary, "compactPromptSummary");
            contentHash = contentHash == null ? "" : contentHash;
            operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
        }
    }

    @NonNull
    Snapshot describe();

    boolean isAvailable();

    void execute(
            @NonNull String operationName,
            @NonNull String argumentsJson,
            @NonNull Consumer<AiToolResult> callback);
}
