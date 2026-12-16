package com.ggec.iot.domain.device.model;

/**
 * 单台设备的信息同步阶段。
 *
 * <p>由每台设备的 {@code DeviceInfoCenter} 维护：连接就绪后进入 {@link #SYNCING}，
 * 首次同步策略执行完成后进入 {@link #SYNCED} / {@link #PARTIAL} / {@link #FAILED}；
 * 断连或空闲时重置为 {@link #IDLE}。</p>
 */
public enum SyncPhase {
    IDLE,
    SYNCING,
    SYNCED,
    PARTIAL,
    FAILED
}
