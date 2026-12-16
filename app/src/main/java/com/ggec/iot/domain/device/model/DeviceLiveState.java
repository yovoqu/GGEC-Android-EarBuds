package com.ggec.iot.domain.device.model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 单台设备的会话级实时状态（纯内存态，断连即清空，严禁持久化到磁盘）。
 */
public record DeviceLiveState(
        ConnectionState connection,
        SyncPhase syncPhase,
        DeviceFacts facts,
        DeviceState capabilities,
        Optional<DualConnectionView> dualConnection,
        List<RecordFileView> recordFiles,
        DeviceExtras extras) {

    public DeviceLiveState {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(syncPhase, "syncPhase");
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(dualConnection, "dualConnection");
        recordFiles = List.copyOf(Objects.requireNonNull(recordFiles, "recordFiles"));
        Objects.requireNonNull(extras, "extras");
    }

    public static DeviceLiveState empty(ConnectionState connection) {
        return new DeviceLiveState(
                Objects.requireNonNull(connection, "connection"),
                SyncPhase.IDLE,
                DeviceFacts.unknown(),
                DeviceState.empty(),
                Optional.empty(),
                List.of(),
                DeviceExtras.empty());
    }

    public DeviceLiveState withSyncPhase(SyncPhase nextPhase) {
        return new DeviceLiveState(
                connection,
                Objects.requireNonNull(nextPhase, "nextPhase"),
                facts,
                capabilities,
                dualConnection,
                recordFiles,
                extras);
    }

    /**
     * 将驱动上报的实时快照合入当前实时态（仅在 READY 时保留业务数据）。
     */
    public DeviceLiveState mergeFrom(DeviceSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.connection() != ConnectionState.READY) {
            return empty(snapshot.connection());
        }
        DeviceExtras nextExtras = snapshot.extras();
        DeviceFacts nextFacts = new DeviceFacts(
                snapshot.battery(),
                snapshot.firmware(),
                snapshot.wearState(),
                snapshot.earColor(),
                nextExtras.temperatureStatus());
        return new DeviceLiveState(
                ConnectionState.READY,
                syncPhase,
                nextFacts,
                snapshot.state(),
                snapshot.dualConnection(),
                snapshot.recordFiles(),
                nextExtras);
    }
}
