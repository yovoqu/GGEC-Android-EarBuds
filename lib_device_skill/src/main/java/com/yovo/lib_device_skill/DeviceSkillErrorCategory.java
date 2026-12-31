package com.yovo.lib_device_skill;

/**
 * 标准化设备技能错误分类，供上层 Agent Tool Engine 与大模型据此决定恢复策略与回复语义。
 */
public enum DeviceSkillErrorCategory {
    /** 调用方入参格式错误或不符合输入 JSON Schema。 */
    VALIDATION,
    /** 设备处于不满足前置条件的物理或配置状态（如镜头滑盖关闭）。 */
    PRECONDITION,
    /** 设备正忙于其他互斥任务（如会议录音、独立音频会话）。 */
    DEVICE_BUSY,
    /** 设备未连接或协议通道未就绪。 */
    DISCONNECTED,
    /** 短暂性通信或超时错误。 */
    TRANSIENT,
    /** 当前机型或固件不支持该操作或配置项。 */
    UNSUPPORTED,
    /** 内部异常、序列化失败或载荷校验失败。 */
    INTERNAL
}
