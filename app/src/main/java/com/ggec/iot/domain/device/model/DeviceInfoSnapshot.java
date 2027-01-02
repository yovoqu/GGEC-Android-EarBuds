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
 *
 * <p>所有上层界面与业务用例必须统一消费本快照，不存在第二套设备信息视图。</p>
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

    /**
     * 设备型号展示名：优先取 Biz 产品目录封装的 {@link DeviceProfileView#displayName()}，
     * 目录缺失或为空白时回退至稳定机型标识 {@link DeviceId#modelId()}。
     */
    public String modelDisplayName() {
        if (profile != null && !profile.displayName().isBlank()) {
            return profile.displayName();
        }
        return id.modelId();
    }

    /**
     * 设备展示名唯一优先级：用户别名 > 经典蓝牙名 > BLE 广播名；均未获取时返回空串，由 UI 统一展示 {@code --}。
     */
    public String displayName() {
        if (!record.alias().isEmpty()) {
            return record.alias();
        }
        if (!record.identity().classicName().isEmpty()) {
            return record.identity().classicName();
        }
        return record.identity().bleName();
    }
}
