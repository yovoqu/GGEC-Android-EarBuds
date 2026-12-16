package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;

import java.util.Set;

/**
 * WY 系列经典蓝牙耳机（WY01）同步策略：
 * <ul>
 *   <li>首次连接就绪：拉取 {@link RefreshScope#CORE}（三部分电量查询，含 1 次超时重试）。</li>
 *   <li>后续电量变化由设备主动上报实时合入。</li>
 * </ul>
 */
public final class WyDeviceSyncStrategy implements DeviceSyncStrategy {

    private static final Set<String> MODELS = Set.of("WY01");

    @Override
    public boolean supports(@NonNull String modelId) {
        return MODELS.contains(modelId);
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
