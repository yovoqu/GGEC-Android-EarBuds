package com.yovo.biz_ggec_wy.provider.lib_bluetooth;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.YoBluetoothStack;

import java.util.Objects;

/**
 * {@code lib_bluetooth} 双模栈装配器：在同一次会话内为 {@link WyClassicRadio} 与
 * {@link WyBleScanner} 共享同一个底层射频协调器，避免 BLE 扫描与经典连接/发现各自为政。
 */
public final class WyBluetoothProviders {

    private final YoBluetoothStack stack;
    private final WyClassicRadio classicRadio;
    private final WyBleScanner bleScanner;

    private WyBluetoothProviders(@NonNull YoBluetoothStack stack,
                                 @NonNull WyClassicRadio classicRadio,
                                 @NonNull WyBleScanner bleScanner) {
        this.stack = Objects.requireNonNull(stack, "stack");
        this.classicRadio = Objects.requireNonNull(classicRadio, "classicRadio");
        this.bleScanner = Objects.requireNonNull(bleScanner, "bleScanner");
    }

    @NonNull
    public static WyBluetoothProviders open(@NonNull Context context) {
        Context app = context.getApplicationContext();
        Context target = app != null ? app : context;
        YoBluetoothStack stack = YoBluetoothSDK.open(target);
        return new WyBluetoothProviders(
                stack,
                new WyClassicRadio(stack.classic()),
                new WyBleScanner(stack.ble()));
    }

    @NonNull
    public WyClassicRadio classicRadio() {
        return classicRadio;
    }

    @NonNull
    public WyBleScanner bleScanner() {
        return bleScanner;
    }

    public void close() {
        bleScanner.stop();
        classicRadio.disconnect();
        classicRadio.stopDiscovery();
        stack.release();
    }
}
