package com.yovo.lib_device_skill;

import java.util.List;
import java.util.Objects;

/**
 * 设备技能描述元数据（封装设备简介、形态分类、使用指导与当前真实支持的标准化操作清单）。
 */
public record DeviceSkillDescriptor(
        String skillId,
        String deviceCategory,
        String displayName,
        String modelId,
        String summary,
        List<String> capabilityHighlights,
        List<String> usageGuidelines,
        List<DeviceSkillOperation> operations) {

    public DeviceSkillDescriptor {
        Objects.requireNonNull(skillId, "skillId");
        Objects.requireNonNull(deviceCategory, "deviceCategory");
        Objects.requireNonNull(displayName, "displayName");
        modelId = modelId == null ? "" : modelId;
        Objects.requireNonNull(summary, "summary");
        capabilityHighlights = List.copyOf(Objects.requireNonNull(capabilityHighlights, "capabilityHighlights"));
        usageGuidelines = List.copyOf(Objects.requireNonNull(usageGuidelines, "usageGuidelines"));
        operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
        if (skillId.isBlank()) {
            throw new IllegalArgumentException("skillId must not be blank");
        }
    }

    /** 渲染符合 agentskills.io 规范的 SKILL.md（含 YAML Frontmatter + 设备简介 + 操作指南）。 */
    public String toSkillMarkdown() {
        return DeviceSkillMarkdownRenderer.render(this);
    }

    /** 渲染适合实时通道系统提示词/资源注入的紧凑单段摘要。 */
    public String toCompactPromptSummary() {
        return DeviceSkillMarkdownRenderer.renderCompactSummary(this);
    }
}
