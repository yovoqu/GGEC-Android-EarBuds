package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;

import java.util.List;
import java.util.Objects;

/**
 * 多根技能源 SPI：负责扫描发现 {@code SKILL.md}、按需加载 Level 2 正文以及沙箱读取 Level 3 附属资源。
 */
public interface SkillSource {

    /**
     * 扫描阶段发现的原始技能条目句柄（仅用于解析元数据、计算哈希与索引，引擎不缓存完整正文）。
     */
    record SkillEntryHandle(
            @NonNull String entryId,
            @NonNull String rawSkillMarkdown,
            @NonNull List<String> resourcePaths,
            long lastModifiedMs) {

        public SkillEntryHandle {
            Objects.requireNonNull(entryId, "entryId");
            Objects.requireNonNull(rawSkillMarkdown, "rawSkillMarkdown");
            resourcePaths = List.copyOf(Objects.requireNonNull(resourcePaths, "resourcePaths"));
        }

        public SkillEntryHandle(
                @NonNull String entryId,
                @NonNull String rawSkillMarkdown,
                @NonNull List<String> resourcePaths) {
            this(entryId, rawSkillMarkdown, resourcePaths, 0L);
        }
    }

    /** 技能源全局唯一标识（如 {@code builtin:assets}、{@code user:local-dir}）。 */
    @NonNull
    String sourceId();

    /** 技能源优先级，决定同名技能冲突时的覆写顺序。 */
    @NonNull
    SkillSourcePriority priority();

    /** 扫描当前源下的全部候选技能条目。 */
    @NonNull
    List<SkillEntryHandle> scan();

    /** Level 2 懒加载指定技能的 Markdown 正文（不含 Frontmatter）；未找到返回 {@code null}。 */
    @Nullable
    String loadBody(@NonNull String skillName);

    /**
     * Level 3 沙箱加载指定技能的附属资源字节（仅允许 {@code references/} 与 {@code assets/} 下路径）；
     * 不存在返回 {@code null}。
     */
    @Nullable
    byte[] loadResource(@NonNull String skillName, @NonNull String relativePath);

    /**
     * 订阅源内容变更通知（如动态节点新增/更新/移除技能导致 {@code contentHash} 变化时触发热重载）。
     */
    @NonNull
    default AgentSubscription onChanged(@NonNull Runnable listener) {
        return AgentSubscription.NO_OP;
    }
}
