package com.yovo.lib_device_skill;

/**
 * 标准化设备能力操作类别：
 * <ul>
 *   <li>{@link #GET}：只读查询设备状态/遥测数据（如电量、设备信息、当前开关状态）；</li>
 *   <li>{@link #SET}：修改设备配置或开关项（如游戏模式、佩戴检测、霍尔检测）；</li>
 *   <li>{@link #ACTION}：执行瞬时设备动作；</li>
 *   <li>{@link #MEDIA_CAPTURE}：触发多模态采集（如穿戴摄像头实时拍照）。</li>
 * </ul>
 */
public enum DeviceSkillKind {
    GET,
    SET,
    ACTION,
    MEDIA_CAPTURE
}
