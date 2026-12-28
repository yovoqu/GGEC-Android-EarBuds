package com.yovo.lib_device_skill;

/**
 * 设备操作风险等级，供上层 Agent Tool Engine 映射至对应治理策略。
 */
public enum DeviceSkillRisk {
    /** 纯只读查询或安全媒体感知，无硬件持久状态变更。 */
    READ_ONLY,
    /** 修改可逆设备设置或开关。 */
    STATE_MUTATING,
    /** 高风险或破坏性硬件操作（如恢复出厂、清空配对）。 */
    HIGH_RISK
}
