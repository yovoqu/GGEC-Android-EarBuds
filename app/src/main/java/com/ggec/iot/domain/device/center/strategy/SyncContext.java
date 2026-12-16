package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;

import java.util.function.Consumer;

/**
 * 提供给 {@link DeviceSyncStrategy} 的安全同步上下文。
 *
 * <p>上下文绑定到单次会话代际（generation）：若设备中途断连或切换，所有过期的异步回调
 * 与状态写入都会自动被丢弃，策略实现无需自行处理竞态。</p>
 */
public interface SyncContext {

    @NonNull
    DeviceId deviceId();

    @Nullable
    DeviceProfileView profile();

    boolean supportsCapability(@NonNull String capabilityId);

    boolean isActive();

    void markSyncPhase(@NonNull SyncPhase phase);

    void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback);

    void fetchWithRetry(@NonNull RefreshScope scope,
                        int maxRetries,
                        @NonNull Consumer<DeviceWriteResult> callback);
}
