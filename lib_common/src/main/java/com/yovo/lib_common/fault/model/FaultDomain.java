package com.yovo.lib_common.fault.model;

/**
 * 统一异常领域划分，覆盖底层链路、硬件协议、音视频感知、Agent 内核与宿主系统。
 */
public enum FaultDomain {
    BLE,
    PROTOCOL,
    WIFI,
    RTSP,
    MEDIA,
    AUDIO,
    AI,
    AGENT,
    SKILL,
    STORAGE,
    NETWORK,
    UI,
    SYSTEM
}
