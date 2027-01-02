package com.yovo.biz_agent.api;

/**
 * 宿主向智能体平台暴露端点拓扑与能力资源的权威契约常量。
 */
public final class EndpointContracts {

    /** 宿主向个人智能体发布全量端点拓扑（含在线可用工具与已知离线端点不可用状态）的权威资源 URI。 */
    public static final String SKILLS_RESOURCE_URI = "resource://endpoint/skills";

    private EndpointContracts() {
    }
}
