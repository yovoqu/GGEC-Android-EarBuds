package com.yovo.biz_agent.model.tool;

/**
 * 单工具熔断器状态（CLOSED -> OPEN -> HALF_OPEN）。
 */
public enum ToolCircuitState {
    /** 正常放行，按滑动窗口统计健康度 */
    CLOSED,
    /** 熔断打开，冷却期内快速失败 */
    OPEN,
    /** 冷却到期，放行单个探测请求以验证恢复 */
    HALF_OPEN
}
