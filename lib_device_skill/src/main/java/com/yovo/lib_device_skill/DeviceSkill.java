package com.yovo.lib_device_skill;

import java.util.function.Consumer;

/**
 * 统一嵌入式设备技能契约（由各硬件 {@code biz_ggec_*} 模块自治实现）：
 * <ul>
 *   <li>向下封装具体蓝牙/私有协议、状态快照与异步指令回包；</li>
 *   <li>向上提供标准化的设备简介、动态能力清单（{@link #describe()}）与统一输入输出执行入口（{@link #execute}）；</li>
 *   <li>完全不依赖 {@code :biz_agent} 或 {@code :app}，零循环依赖。</li>
 * </ul>
 */
public interface DeviceSkill {

    /** 返回当前设备技能的动态描述符（包含设备简介、SKILL.md 文档与当前机型实际支持的操作列表）。 */
    DeviceSkillDescriptor describe();

    /** 设备当前是否处于可执行状态（已连接且协议就绪）。 */
    boolean isAvailable();

    /**
     * 按标准化操作名与 JSON 参数执行设备 GET / SET / ACTION / MEDIA_CAPTURE 操作，异步回传结构化结果。
     *
     * @param operationName {@link DeviceSkillOperation#name()}
     * @param argumentsJson JSON 对象字符串（空或 null 视作 {@code "{}"}）
     * @param callback      执行完成回调，保证必调一次
     */
    void execute(String operationName, String argumentsJson, Consumer<DeviceSkillResult> callback);
}
