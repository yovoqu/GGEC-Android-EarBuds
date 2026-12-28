package com.yovo.biz_agent.model.tool;

/**
 * MCP 风格工具行为语义注解（指导重试策略、HITL 风险提示与数据防外泄护栏）。
 *
 * @param readOnly    是否严格只读、无状态副作用
 * @param destructive 若有写副作用，是否为破坏性变更（删除/覆盖/不可逆动作）
 * @param idempotent  同参数重复调用是否幂等（允许调度器在瞬态错误时安全自动重试）
 * @param openWorld   是否触达外部不可控开放世界（公网/第三方服务）
 */
public record ToolAnnotations(
        boolean readOnly,
        boolean destructive,
        boolean idempotent,
        boolean openWorld) {

    public static final ToolAnnotations READ_ONLY_LOCAL =
            new ToolAnnotations(true, false, true, false);
    public static final ToolAnnotations STATE_MUTATING_LOCAL =
            new ToolAnnotations(false, false, false, false);
    public static final ToolAnnotations DESTRUCTIVE_LOCAL =
            new ToolAnnotations(false, true, false, false);
    public static final ToolAnnotations READ_ONLY_OPEN_WORLD =
            new ToolAnnotations(true, false, true, true);
    public static final ToolAnnotations ACTION_OPEN_WORLD =
            new ToolAnnotations(false, true, false, true);
}
