package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;

/**
 * 兜底设备同步策略：适用于尚未配置专属策略的新机型，仅拉取核心设备信息。
 */
public final class DefaultDeviceSyncStrategy implements DeviceSyncStrategy {

    @Override
    public boolean supports(@NonNull String modelId) {
        return true;
    }

    @Override
    public void onConnected(@NonNull SyncContext context) {
        context.markSyncPhase(SyncPhase.SYNCING);
        context.fetchWithRetry(RefreshScope.CORE, 1, result -> {
            if (!context.isActive()) {
                return;
            }
            context.markSyncPhase(result instanceof DeviceWriteResult.Ok
                    ? SyncPhase.SYNCED : SyncPhase.FAILED);
        });
    }

    @Override
    public void onRefresh(@NonNull RefreshScope scope, @NonNull SyncContext context) {
        if (!context.isActive()) {
            return;
        }
        if (scope == RefreshScope.CORE || scope == RefreshScope.ALL) {
            onConnected(context);
        }
    }
}
