package com.yovo.biz_agent.internal.android.service;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.KeepAlivePort;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 引用计数保活租约宿主：仅当活跃租约 > 0 时保活，最后一个租约释放瞬间立刻关闭前台服务。 */
public final class AndroidKeepAliveHost implements KeepAlivePort {

    private record Lease(@NonNull String summary, boolean usesMic) {
    }

    private final Context appContext;
    private final Map<String, Lease> activeLeases = new LinkedHashMap<>();

    public AndroidKeepAliveHost(@NonNull Context context) {
        this.appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        AgentForegroundService.setOnDestroyedCallback(this::clearAllLeases);
    }

    @Override
    public synchronized void acquire(@NonNull String leaseId, @NonNull String statusSummary, boolean usesLocalMicrophone) {
        activeLeases.put(leaseId, new Lease(statusSummary, usesLocalMicrophone));
        AgentForegroundService.startOrUpdate(appContext, statusSummary, anyUsesMic());
    }

    @Override
    public synchronized void update(@NonNull String leaseId, @NonNull String statusSummary) {
        Lease existing = activeLeases.get(leaseId);
        if (existing != null) {
            activeLeases.put(leaseId, new Lease(statusSummary, existing.usesMic()));
            AgentForegroundService.startOrUpdate(appContext, statusSummary, anyUsesMic());
        }
    }

    @Override
    public synchronized void release(@NonNull String leaseId) {
        if (activeLeases.remove(leaseId) == null) {
            return;
        }
        if (activeLeases.isEmpty()) {
            AgentForegroundService.stop(appContext);
        } else {
            Lease next = activeLeases.values().iterator().next();
            AgentForegroundService.startOrUpdate(appContext, next.summary(), anyUsesMic());
        }
    }

    private synchronized void clearAllLeases() {
        activeLeases.clear();
    }

    private boolean anyUsesMic() {
        for (Lease lease : activeLeases.values()) {
            if (lease.usesMic()) {
                return true;
            }
        }
        return false;
    }
}
