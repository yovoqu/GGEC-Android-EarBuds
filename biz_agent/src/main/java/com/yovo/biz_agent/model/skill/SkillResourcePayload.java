package com.yovo.biz_agent.model.skill;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * Level 3 附属资源懒加载载荷（受沙箱路径校验与大文件安全截断保护）。
 */
public record SkillResourcePayload(
        @NonNull String skillName,
        @NonNull String relativePath,
        @NonNull String mimeType,
        @NonNull String contentText,
        long byteSize,
        boolean truncated) {

    public SkillResourcePayload {
        Objects.requireNonNull(skillName, "skillName");
        Objects.requireNonNull(relativePath, "relativePath");
        Objects.requireNonNull(mimeType, "mimeType");
        Objects.requireNonNull(contentText, "contentText");
        if (byteSize < 0L) {
            throw new IllegalArgumentException("byteSize must be >= 0");
        }
    }
}
