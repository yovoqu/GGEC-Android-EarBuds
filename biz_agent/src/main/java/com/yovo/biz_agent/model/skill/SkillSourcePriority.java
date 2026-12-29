package com.yovo.biz_agent.model.skill;

/**
 * 多根技能源优先级（数值越大优先级越高，同名技能高优先级自动覆写低优先级并标记 {@link SkillLifecycleState#SHADOWED}）。
 */
public enum SkillSourcePriority {
    BUILTIN_ASSETS(10),
    AGENT_PLUGIN(20),
    MCP_PROMPT_BRIDGE(30),
    USER_LOCAL(40),
    HOST_WORKSPACE(50),
    HOST_DYNAMIC_NODE(60);

    public final int rank;

    SkillSourcePriority(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }
}
