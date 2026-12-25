package com.ggec.iot.domain.device.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 驱动层（{@code DeviceDriverPort}）上报给 {@code DeviceInfoCenter} 的单向输入快照 DTO。
 *
 * <p>只用于驱动向设备信息管理中心投递事实与能力状态；上层业务与界面统一消费
 * {@link DeviceInfoSnapshot}，严禁绕过中心或反向投影回本记录。</p>
 *
 * <p><b>契约：</b>除 {@code modelId} 外所有字段非 null；缺失语义由调用方写成显式值
 * （{@link DeviceFacts#unknown()}、{@code ""}、空的 {@link DeviceState}、
 * {@code Optional#empty()}、{@code List#of()}）。
 * {@code modelId} 只在未连接（{@link #idle()}）时为 null，已连接状态下由端口实现保证非空。</p>
 */
public record DeviceSnapshot(
        ConnectionState connection,
        String modelId,
        DeviceFacts facts,
        String bleAddress,
        String bleName,
        String classicAddress,
        String classicName,
        DeviceState state,
        Optional<DualConnectionView> dualConnection,
        List<RecordFileView> recordFiles
) {

    public DeviceSnapshot {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(bleAddress, "bleAddress");
        Objects.requireNonNull(bleName, "bleName");
        Objects.requireNonNull(classicAddress, "classicAddress");
        Objects.requireNonNull(classicName, "classicName");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(dualConnection, "dualConnection");
        recordFiles = List.copyOf(Objects.requireNonNull(recordFiles, "recordFiles"));
    }

    /** 无设备快照：未知值全部在此显式写出。 */
    public static DeviceSnapshot idle() {
        return new DeviceSnapshot(
                ConnectionState.IDLE,
                null,
                DeviceFacts.unknown(),
                "",
                "",
                "",
                "",
                new DeviceState(Map.of()),
                Optional.empty(),
                List.of());
    }

    public boolean isConnected() {
        return connection.isConnected();
    }

    public String address() {
        return !bleAddress.isEmpty() ? bleAddress : classicAddress;
    }

    public String displayName() {
        if (!bleName.isEmpty()) return bleName;
        if (!classicName.isEmpty()) return classicName;
        return modelId != null ? modelId : "";
    }
}
