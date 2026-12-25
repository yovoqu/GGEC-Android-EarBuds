package com.yovo.lib_bluetooth.api;

import androidx.annotation.NonNull;

/**
 * 双模蓝牙栈实例：在同一次会话内为经典蓝牙客户端与 BLE 客户端共享同一个射频协调器，
 * 确保 BLE 扫描、经典发现与 SPP/GATT 连接在同一硬件适配器上互斥仲裁，且不依赖进程级静态可变状态。
 */
public interface YoBluetoothStack {

    @NonNull
    YoCbtClient classic();

    @NonNull
    YoBleClient ble();

    void release();
}
