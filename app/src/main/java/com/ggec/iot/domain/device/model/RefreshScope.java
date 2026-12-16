package com.ggec.iot.domain.device.model;

/**
 * 设备信息显式拉取域：由 {@code DeviceSyncStrategy} 编排，由 {@code DeviceDriverPort} 翻译为各 Biz 拉取调用。
 */
public enum RefreshScope {
    /** 核心设备基础信息（电量、固件、首页聚合状态、基础开关等）。 */
    CORE,
    /** 双连接开关与已配对设备列表。 */
    DUAL_CONNECTION,
    /** 设备端本地录音文件列表。 */
    RECORD_LIST,
    /** 设备端录音状态（如录播挂件）。 */
    RECORD_STATUS,
    /** 策略定义的全量刷新。 */
    ALL
}
