package com.ggec.iot.domain.device.model;

import java.util.Locale;
import java.util.Objects;

/**
 * 扫描发现的设备结果：完整保留 BLE 与经典蓝牙身份（不丢弃 classicAddress / classicName），
 * 彻底消除上层伪造地址或 Provider 旁路缓存。
 */
public record ScanResult(
        String modelId,
        String name,
        String address,
        int rssi,
        String productId,
        String classicAddress,
        String classicName
) {

    public ScanResult {
        Objects.requireNonNull(modelId, "modelId");
        name = name != null ? name.trim() : "";
        address = address != null ? address.trim().toUpperCase(Locale.ROOT) : "";
        productId = productId != null ? productId.trim() : "";
        classicAddress = classicAddress != null ? classicAddress.trim().toUpperCase(Locale.ROOT) : "";
        classicName = classicName != null ? classicName.trim() : "";
        if (modelId.isEmpty() || address.isEmpty()) {
            throw new IllegalArgumentException("ScanResult requires modelId and address");
        }
    }

    public ScanResult(String modelId, String name, String address, int rssi) {
        this(modelId, name, address, rssi, "", "", "");
    }

    public ScanResult(String modelId, String name, String address, int rssi, String productId) {
        this(modelId, name, address, rssi, productId, "", "");
    }

    public DeviceId deviceId() {
        return new DeviceId(modelId, address);
    }

    public DeviceTarget toDeviceTarget() {
        return new DeviceTarget(
                deviceId(),
                new DeviceIdentity(name, classicAddress, classicName));
    }

    public String displayName() {
        if (!classicName.isEmpty()) {
            return classicName;
        }
        return !name.isEmpty() ? name : modelId;
    }

    public String displayAddress() {
        return address.replace('-', ':');
    }

    public boolean sameDevice(ScanResult other) {
        return other != null
                && modelId.equals(other.modelId)
                && address.equalsIgnoreCase(other.address);
    }
}
