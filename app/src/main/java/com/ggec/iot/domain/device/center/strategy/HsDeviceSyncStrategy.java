package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;

import java.util.Set;

/**
 * HS 系列双模耳机（HS01 / HS02）同步策略：
 * <ul>
 *   <li>首次连接就绪：先拉取 {@link RefreshScope#CORE}（含 1 次超时重试），再视机型能力拉取
 *       {@link RefreshScope#DUAL_CONNECTION}。</li>
 *   <li>按需刷新：支持 {@code CORE} / {@code DUAL_CONNECTION} / {@code RECORD_LIST} / {@code ALL}。</li>
 * </ul>
 */
public final class HsDeviceSyncStrategy implements DeviceSyncStrategy {

    private static final Set<String> MODELS = Set.of("HS01", "HS02");
    private static final String CAP_DUAL_DEVICES = "DUAL_CONNECTION_DEVICES";

    @Override
    public boolean supports(@NonNull String modelId) {
        return MODELS.contains(modelId);
    }

    @Override
    public void onConnected(@NonNull SyncContext context) {
        context.markSyncPhase(SyncPhase.SYNCING);
        context.fetchWithRetry(RefreshScope.CORE, 1, coreResult -> {
            if (!context.isActive()) {
                return;
            }
            boolean coreOk = coreResult instanceof DeviceWriteResult.Ok;
            if (!context.supportsCapability(CAP_DUAL_DEVICES)) {
                context.markSyncPhase(coreOk ? SyncPhase.SYNCED : SyncPhase.FAILED);
                return;
            }
            context.fetch(RefreshScope.DUAL_CONNECTION, dualResult -> {
                if (!context.isActive()) {
                    return;
                }
                boolean dualOk = dualResult instanceof DeviceWriteResult.Ok;
                if (coreOk && dualOk) {
                    context.markSyncPhase(SyncPhase.SYNCED);
                } else if (coreOk || dualOk) {
                    context.markSyncPhase(SyncPhase.PARTIAL);
                } else {
                    context.markSyncPhase(SyncPhase.FAILED);
                }
            });
        });
    }

    @Override
    public void onRefresh(@NonNull RefreshScope scope, @NonNull SyncContext context) {
        if (!context.isActive()) {
            return;
        }
        switch (scope) {
            case ALL -> onConnected(context);
            case CORE -> {
                context.markSyncPhase(SyncPhase.SYNCING);
                context.fetchWithRetry(RefreshScope.CORE, 1, res -> {
                    if (context.isActive()) {
                        context.markSyncPhase(res instanceof DeviceWriteResult.Ok
                                ? SyncPhase.SYNCED : SyncPhase.FAILED);
                    }
                });
            }
            case DUAL_CONNECTION -> {
                if (context.supportsCapability(CAP_DUAL_DEVICES)) {
                    context.fetch(RefreshScope.DUAL_CONNECTION, res -> { });
                }
            }
            case RECORD_LIST -> context.fetch(RefreshScope.RECORD_LIST, res -> { });
            case RECORD_STATUS -> { }
        }
    }
}
