package com.yovo.biz_agent.model.tool;

/**
 * 工具功能域正交分类（严格设备无关，取代易腐烂的自由字符串标签）。
 */
public enum ToolCategory {
    /** 核心/情景/语义记忆的检索与维护 */
    COGNITION_MEMORY,
    /** 按需媒体采集与感知（拍照、录片段、截屏、OCR 等，严格设备无关） */
    MEDIA_PERCEPTION,
    /** 挂载终端的只读遥测与状态查询（电量、连接态、传感读数） */
    ENDPOINT_TELEMETRY,
    /** 挂载终端的状态变更与控制执行（启停录音、切换模式、参数调节） */
    ENDPOINT_CONTROL,
    /** 本地个人数据访问（日程、笔记、录音摘要、文件检索） */
    PERSONAL_DATA,
    /** 外部网络、第三方 API 与 MCP 服务调用 */
    EXTERNAL_SERVICE,
    /** 智能体内部控制与协作编排（静默决策、大小脑升级、移交、例程） */
    AGENT_ORCHESTRATION
}
