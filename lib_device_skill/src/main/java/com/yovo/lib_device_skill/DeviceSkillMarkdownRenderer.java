package com.yovo.lib_device_skill;

import java.util.List;
import java.util.Objects;

/**
 * 标准 Device Skill 文档渲染器：
 * 将任意硬件 Biz 模块声明的 {@link DeviceSkillDescriptor} 渲染为兼容 {@code agentskills.io} 的
 * {@code SKILL.md}（供 Skill Engine 三阶渐进式披露）与紧凑设备上下文摘要（供实时语音通道直注）。
 */
public final class DeviceSkillMarkdownRenderer {

    private DeviceSkillMarkdownRenderer() {
    }

    public static String render(DeviceSkillDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        StringBuilder sb = new StringBuilder(512);
        sb.append("---\n");
        sb.append("name: ").append(normalizeKebab(descriptor.skillId())).append('\n');
        sb.append("description: \"").append(escapeYaml(buildFrontmatterDescription(descriptor))).append("\"\n");
        sb.append("version: \"1.0.0\"\n");
        if (!descriptor.operations().isEmpty()) {
            sb.append("required_tools:\n");
            for (DeviceSkillOperation op : descriptor.operations()) {
                sb.append("  - ").append(op.name()).append('\n');
            }
        }
        sb.append("tags: [device, ").append(normalizeKebab(descriptor.deviceCategory())).append("]\n");
        sb.append("---\n\n");

        sb.append("# ").append(headerLabel(descriptor)).append("\n\n");
        sb.append(descriptor.summary().trim()).append("\n\n");

        List<String> highlights = descriptor.capabilityHighlights();
        if (!highlights.isEmpty()) {
            sb.append("## Supported Capabilities\n");
            for (String item : highlights) {
                if (item != null && !item.isBlank()) {
                    sb.append("- ").append(item.trim()).append('\n');
                }
            }
            sb.append('\n');
        }

        if (!descriptor.operations().isEmpty()) {
            sb.append("## Operations\n");
            for (DeviceSkillOperation op : descriptor.operations()) {
                sb.append("- `").append(op.name()).append("` [").append(op.kind().name()).append("]: ")
                        .append(op.description()).append('\n');
                if (!op.compactUsageHint().isBlank()) {
                    sb.append("  - Usage hint: ").append(op.compactUsageHint()).append('\n');
                }
                if (!op.outputSchemaJson().isBlank()) {
                    sb.append("  - Output schema: `").append(op.outputSchemaJson()).append("`\n");
                }
            }
            sb.append('\n');
        }

        List<String> guidelines = descriptor.usageGuidelines();
        if (!guidelines.isEmpty()) {
            sb.append("## Guidelines\n");
            for (String g : guidelines) {
                if (g != null && !g.isBlank()) {
                    sb.append("- ").append(g.trim()).append('\n');
                }
            }
        }
        return sb.toString().trim();
    }

    public static String renderCompactSummary(DeviceSkillDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        StringBuilder sb = new StringBuilder(256);
        sb.append("- ").append(headerLabel(descriptor));
        sb.append(": ").append(descriptor.summary().trim());
        if (!descriptor.operations().isEmpty()) {
            sb.append(" Tools: ");
            for (int i = 0; i < descriptor.operations().size(); i++) {
                DeviceSkillOperation op = descriptor.operations().get(i);
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(op.name()).append('(').append(op.kind().name()).append(')');
            }
            sb.append('.');
            for (DeviceSkillOperation op : descriptor.operations()) {
                if (!op.compactUsageHint().isBlank()) {
                    sb.append("\n  * ").append(op.name()).append(": ").append(op.compactUsageHint());
                }
            }
        }
        return sb.toString();
    }

    private static String headerLabel(DeviceSkillDescriptor d) {
        String name = d.displayName().trim();
        String model = d.modelId().trim();
        if (!name.isEmpty()) {
            if (!model.isEmpty() && !name.contains(model)) {
                return name + " (" + model + ")";
            }
            return name;
        }
        return !model.isEmpty() ? model : d.skillId();
    }

    private static String buildFrontmatterDescription(DeviceSkillDescriptor d) {
        String name = d.displayName().trim();
        String summary = d.summary().trim();
        String base = name.isEmpty() ? summary : (name + " — " + summary);
        return base.length() > 900 ? base.substring(0, 900) : base;
    }

    private static String normalizeKebab(String raw) {
        String lower = raw.trim().toLowerCase(java.util.Locale.ROOT);
        String replaced = lower.replaceAll("[^a-z0-9-]+", "-").replaceAll("^-+|-+$", "");
        return replaced.isEmpty() ? "device-skill" : replaced;
    }

    private static String escapeYaml(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }
}
