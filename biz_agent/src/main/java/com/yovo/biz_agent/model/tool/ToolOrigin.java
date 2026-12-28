package com.yovo.biz_agent.model.tool;

/**
 * 工具来源归属（用于安全信任边界与命名空间隔离）。
 */
public enum ToolOrigin {
    /** 平台基座内置基础工具（如记忆工具） */
    BUILTIN_CORE,
    /** 具体 Agent 插件私有工具（仅对该插件可见） */
    AGENT_PRIVATE,
    /** 宿主或物理终端通过 ExtensionApi 注册的能力工具 */
    HOST_ENDPOINT,
    /** 外部 MCP 服务或远程插件工具 */
    EXTERNAL_MCP
}
