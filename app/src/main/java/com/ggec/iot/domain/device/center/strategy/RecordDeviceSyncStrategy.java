package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;

import java.util.Set;

/**
 * Record 录播挂件（AMBIQ / CG01）同步策略：
 * <ul>
 *   <li>首次连接就绪：拉取 {@link RefreshScope#CORE}（7 项 Dev.* 基础信息查询，含 1 次重试），
 *       随后补查 {@link RefreshScope#RECORD_STATUS}。</li>
 * </ul>
 */
public final class RecordDeviceSyncStrategy implements DeviceSyncStrategy {

    private static final Set<String> MODELS = Set.of("AMBIQ");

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
            context.fetch(RefreshScope.RECORD_STATUS, recResult -> {
                if (!context.isActive()) {
                    return;
                }
                boolean recOk = recResult instanceof DeviceWriteResult.Ok;
                if (coreOk && recOk) {
                    context.markSyncPhase(SyncPhase.SYNCED);
                } else if (coreOk || recOk) {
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
            case RECORD_STATUS -> context.fetch(RefreshScope.RECORD_STATUS, res -> { });
            case DUAL_CONNECTION, RECORD_LIST -> { }
        }
    }
}
