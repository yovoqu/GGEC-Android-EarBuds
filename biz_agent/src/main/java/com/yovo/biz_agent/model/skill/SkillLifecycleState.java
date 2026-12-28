package com.yovo.biz_agent.model.skill;

/**
 * 单个技能包的全生命周期状态机（对齐 agentskills.io 三阶渐进式披露模型）。
 */
public enum SkillLifecycleState {
    /** 扫描器已发现原始 SKILL.md 文件，尚未完成解析与 Schema 校验 */
    DISCOVERED,
    /** Frontmatter 缺失必填字段、YAML 语法非法或命名不合规 */
    INVALID,
    /** Schema 校验通过，已完成 Level 1 元数据入索引 */
    INDEXED,
    /** 存在更高优先级 SkillSource 的同名技能而被遮蔽 */
    SHADOWED,
    /** 所需 required_tools 缺失或运行期能力未满足，不进入 Level 1 目录 */
    UNAVAILABLE,
    /** 被宿主或用户显式禁用 */
    DISABLED,
    /** 全部依赖满足且已启用，进入 Zone A Level 1 发现目录 */
    AVAILABLE,
    /** 已在活跃会话中通过 activate_skill 加载 Level 2 正文 */
    ACTIVATED,
    /** 已在活跃会话中通过 read_skill_resource 读取 Level 3 附属资源 */
    RESOURCE_LOADED;

    /** 是否应向模型的 Level 1 目录暴露（激活与资源加载期间保持 Zone A 稳定）。 */
    public boolean isDiscoverable() {
        return this == AVAILABLE || this == ACTIVATED || this == RESOURCE_LOADED;
    }

    /** 是否处于会话激活态（含 Level 3 资源已加载态）。 */
    public boolean isSessionActive() {
        return this == ACTIVATED || this == RESOURCE_LOADED;
    }
}
