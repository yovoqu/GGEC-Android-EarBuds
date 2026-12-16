package com.ggec.iot.domain.device.model;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 单台设备信息管理中心（{@code DeviceInfoCenter}）对外输出的单一真相源快照。
 *
 * <p>聚合该设备的静态身份记录（{@link DeviceRecord}）、机型能力目录（{@link DeviceProfileView}）、
 * 来源标记（{@link RecordOrigin}）与会话实时状态（{@link DeviceLiveState}）。
 * 当 {@code origin != RecordOrigin.LIVE} 时，{@code live} 必然为空态。</p>
 */
public record DeviceInfoSnapshot(
        DeviceId id,
        DeviceRecord record,
        @Nullable DeviceProfileView profile,
        RecordOrigin origin,
        DeviceLiveState live) {

    public DeviceInfoSnapshot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(live, "live");
    }

    public static DeviceInfoSnapshot archived(DeviceRecord record, @Nullable DeviceProfileView profile) {
        return new DeviceInfoSnapshot(
                record.id(),
                record,
                profile,
                RecordOrigin.ARCHIVED,
                DeviceLiveState.empty(ConnectionState.DISCONNECTED));
    }

    public boolean isLive() {
        return origin == RecordOrigin.LIVE && live.connection() == ConnectionState.READY;
    }

    public boolean isConnecting() {
        return live.connection() == ConnectionState.CONNECTING;
    }

    public boolean isArchived() {
        return origin == RecordOrigin.ARCHIVED;
    }

    public ConnectionState connection() {
        return live.connection();
    }

    public SyncPhase syncPhase() {
        return live.syncPhase();
    }

    public DeviceIdentity identity() {
        return record.identity();
    }

    public String alias() {
        return record.alias();
    }

    public long lastSeenMillis() {
        return record.lastSeenMillis();
    }

    public DeviceFacts facts() {
        return live.facts();
    }

    public DeviceState state() {
        return live.capabilities();
    }

    public Optional<DualConnectionView> dualConnection() {
        return live.dualConnection();
    }

    public List<RecordFileView> recordFiles() {
        return live.recordFiles();
    }

    public DeviceExtras extras() {
        return live.extras();
    }

    /**
     * 设备展示名唯一优先级：用户别名 > 经典蓝牙名 > BLE 广播名 > 产品展示名 > 机型 ID。
     */
    public String displayName() {
        if (!record.alias().isEmpty()) {
            return record.alias();
        }
        if (!record.identity().classicName().isEmpty()) {
            return record.identity().classicName();
        }
        if (!record.identity().bleName().isEmpty()) {
            return record.identity().bleName();
        }
        if (profile != null && !profile.displayName().isEmpty()) {
            return profile.displayName();
        }
        return id.modelId();
    }

    /**
     * 投影为标准 {@link DeviceSnapshot}（用于兼容音频桥或底层快照消费方）。
     */
    public DeviceSnapshot toDeviceSnapshot() {
        return new DeviceSnapshot(
                live.connection(),
                id.modelId(),
                live.facts().battery(),
                live.facts().wearState(),
                live.facts().firmware(),
                id.address(),
                record.identity().bleName(),
                record.identity().classicAddress(),
                record.identity().classicName(),
                live.facts().earColor(),
                live.capabilities(),
                live.dualConnection(),
                live.recordFiles(),
                live.extras());
    }
}
