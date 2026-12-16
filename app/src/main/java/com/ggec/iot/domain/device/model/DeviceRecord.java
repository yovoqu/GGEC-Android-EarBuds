package com.ggec.iot.domain.device.model;

import java.util.Objects;

/**
 * 台账中一台设备的静态身份资产（持久化真源）。
 *
 * <p>严格只包含静态身份与元信息（设备 ID、双模名称/地址、用户别名、最近活跃时间）。
 * 电量、固件、佩戴、能力值等会话实时状态属于 {@link DeviceLiveState}，严禁出现在本记录中。</p>
 */
public record DeviceRecord(
        DeviceId id,
        DeviceIdentity identity,
        String alias,
        long lastSeenMillis) {

    public DeviceRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(identity, "identity");
        alias = Objects.requireNonNull(alias, "alias");
        if (lastSeenMillis < 0L) {
            throw new IllegalArgumentException("lastSeenMillis must not be negative");
        }
    }

    public static DeviceRecord create(DeviceTarget target, long nowMillis) {
        Objects.requireNonNull(target, "target");
        return new DeviceRecord(target.id(), target.identity(), "", nowMillis);
    }

    public DeviceRecord withIdentity(DeviceIdentity nextIdentity, long nowMillis) {
        Objects.requireNonNull(nextIdentity, "nextIdentity");
        DeviceIdentity merged = new DeviceIdentity(
                !nextIdentity.bleName().isEmpty() ? nextIdentity.bleName() : identity.bleName(),
                !nextIdentity.classicAddress().isEmpty() ? nextIdentity.classicAddress() : identity.classicAddress(),
                !nextIdentity.classicName().isEmpty() ? nextIdentity.classicName() : identity.classicName());
        return new DeviceRecord(id, merged, alias, nowMillis);
    }

    public DeviceRecord withAlias(String nextAlias) {
        return new DeviceRecord(id, identity, Objects.requireNonNull(nextAlias, "nextAlias").trim(), lastSeenMillis);
    }

    public DeviceRecord withLastSeen(long nowMillis) {
        return new DeviceRecord(id, identity, alias, nowMillis);
    }

    public DeviceTarget toTarget() {
        return new DeviceTarget(id, identity);
    }
}
