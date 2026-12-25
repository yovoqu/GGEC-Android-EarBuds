package com.ggec.iot.domain.device.model;

/**
 * 设备关于信息与版本条目的领域语义键。
 *
 * <p>各 Biz 只声明本机型支持哪些键及顺序；界面文案统一由 UI 层按本枚举映射到资源文件，
 * Biz、Provider、Domain 层均不承载任何展示文案。</p>
 */
public enum DeviceInfoKey {
    FIRMWARE,
    BUILD_NO,
    HARDWARE_VERSION,
    SERIAL_NUMBER,
    STORAGE,
    EAR_COLOR
}
