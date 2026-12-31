package com.ggec.iot.domain.permission;

/**
 * 应用统一权限能力目录（领域层纯 Java 枚举，不暴露 Android Manifest 权限名或 SDK 版本分支）。
 */
public enum AppPermissionCapability {
    /** 添加新设备 / BLE 扫描（蓝牙权限 + 位置权限）。 */
    BLE_DEVICE_SCAN,
    /** Wi-Fi 热点扫描（精确位置 + Android 13+ 附近 Wi-Fi 设备）。 */
    WIFI_SCAN,
    /** 麦克风录音（AI 语音对话本地采集）。 */
    MICROPHONE,
    /** 公共文件目录访问（AV 流照片/音频落盘 /sdcard/GGECRecord；API 30+ 所有文件访问 / API 29 存储写权限）。 */
    FILE_STORAGE
}
