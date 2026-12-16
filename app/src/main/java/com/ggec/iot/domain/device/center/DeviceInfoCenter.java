package com.ggec.iot.domain.device.center;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.center.strategy.DeviceSyncStrategy;
import com.ggec.iot.domain.device.center.strategy.SyncContext;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceLiveState;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 单台设备的「设备信息管理中心」（每台设备唯一一个实例）。
 *
 * <p>核心职责：</p>
 * <ol>
 *   <li>持有该设备的静态身份记录（{@link DeviceRecord}）与实时会话状态（{@link DeviceLiveState}）。</li>
 *   <li>在连接就绪（{@link #onReady}）时，驱动该机型对应的 {@link DeviceSyncStrategy} 执行首次设备信息拉取。</li>
 *   <li>实时接收设备主动上报（{@link #onDriverSnapshot}），合入实时态并推送最新 {@link DeviceInfoSnapshot}。</li>
 *   <li>在断连（{@link #onDisconnected}）时立即作废在途同步代次并清空全部实时态，对外输出干净的 {@code ARCHIVED} 快照。</li>
 *   <li>全部观察者通知均在锁外执行，避免死锁，且自动去重。</li>
 * </ol>
 */
public final class DeviceInfoCenter {

    private final DeviceId deviceId;
    @Nullable
    private final DeviceProfileView profile;
    private final DeviceSyncStrategy strategy;
    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<DeviceInfoSnapshot>> listeners = new CopyOnWriteArrayList<>();

    private DeviceRecord record;
    private RecordOrigin origin = RecordOrigin.ARCHIVED;
    private DeviceLiveState live = DeviceLiveState.empty(ConnectionState.DISCONNECTED);
    private int syncGeneration;
    @Nullable
    private DeviceDriverPort activeDriver;
    private volatile DeviceInfoSnapshot currentSnapshot;

    public DeviceInfoCenter(@NonNull DeviceRecord initialRecord,
                            @Nullable DeviceProfileView profile,
                            @NonNull DeviceSyncStrategy strategy) {
        this.record = Objects.requireNonNull(initialRecord, "initialRecord");
        this.deviceId = initialRecord.id();
        this.profile = profile;
        this.strategy = Objects.requireNonNull(strategy, "strategy");
        this.currentSnapshot = DeviceInfoSnapshot.archived(initialRecord, profile);
    }

    @NonNull
    public DeviceId deviceId() {
        return deviceId;
    }

    @NonNull
    public DeviceInfoSnapshot current() {
        return currentSnapshot;
    }

    @NonNull
    public Subscription observe(@NonNull Consumer<DeviceInfoSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        listener.accept(currentSnapshot);
        return () -> listeners.remove(listener);
    }

    /** 仅订阅后续变化（不立即同步重放），供外层协调器在持锁建表时安全挂载。 */
    @NonNull
    Subscription observeChanges(@NonNull Consumer<DeviceInfoSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        return () -> listeners.remove(listener);
    }

    public void updateRecord(@NonNull DeviceRecord nextRecord) {
        Objects.requireNonNull(nextRecord, "nextRecord");
        DeviceInfoSnapshot emitted;
        synchronized (stateLock) {
            if (record.equals(nextRecord)) {
                return;
            }
            this.record = nextRecord;
            emitted = rebuildLocked();
        }
        notifyIfChanged(emitted);
    }

    public void onConnecting() {
        DeviceInfoSnapshot emitted;
        synchronized (stateLock) {
            syncGeneration++;
            activeDriver = null;
            origin = RecordOrigin.ARCHIVED;
            live = DeviceLiveState.empty(ConnectionState.CONNECTING);
            emitted = rebuildLocked();
        }
        notifyIfChanged(emitted);
    }

    /**
     * 连接已就绪（READY）：切换到 LIVE 态，并立即触发该机型的首次信息拉取策略。
     */
    public void onReady(@NonNull DeviceDriverPort driver) {
        Objects.requireNonNull(driver, "driver");
        int generation;
        DeviceInfoSnapshot emitted;
        synchronized (stateLock) {
            generation = ++syncGeneration;
            activeDriver = driver;
            origin = RecordOrigin.LIVE;
            DeviceSnapshot driverSnap = driver.snapshot();
            live = driverSnap.connection() == ConnectionState.READY
                    ? DeviceLiveState.empty(ConnectionState.READY).mergeFrom(driverSnap)
                    : DeviceLiveState.empty(ConnectionState.READY);
            emitted = rebuildLocked();
        }
        notifyIfChanged(emitted);
        strategy.onConnected(new CenterSyncContext(generation, driver));
    }

    /**
     * 合入驱动上报的实时快照（含主动上报与拉取回包）。
     */
    public void onDriverSnapshot(@NonNull DeviceSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        DeviceInfoSnapshot emitted = null;
        int generation = 0;
        DeviceDriverPort driver = null;
        synchronized (stateLock) {
            if (origin != RecordOrigin.LIVE || activeDriver == null) {
                return;
            }
            if (snapshot.connection() != ConnectionState.READY) {
                return;
            }
            DeviceLiveState nextLive = live.mergeFrom(snapshot);
            if (nextLive.equals(live)) {
                return;
            }
            live = nextLive;
            emitted = rebuildLocked();
            generation = syncGeneration;
            driver = activeDriver;
        }
        notifyIfChanged(emitted);
        if (driver != null) {
            strategy.onSnapshotUpdated(emitted, new CenterSyncContext(generation, driver));
        }
    }

    /**
     * 断连：作废在途同步任务，清空全部实时状态，回到干净的 ARCHIVED 态。
     */
    public void onDisconnected() {
        DeviceInfoSnapshot emitted;
        synchronized (stateLock) {
            syncGeneration++;
            activeDriver = null;
            origin = RecordOrigin.ARCHIVED;
            live = DeviceLiveState.empty(ConnectionState.DISCONNECTED);
            emitted = rebuildLocked();
        }
        notifyIfChanged(emitted);
    }

    /**
     * 按指定作用域显式触发设备信息刷新（交由该机型策略执行）。
     */
    public void refresh(@NonNull RefreshScope scope) {
        Objects.requireNonNull(scope, "scope");
        int generation;
        DeviceDriverPort driver;
        synchronized (stateLock) {
            if (origin != RecordOrigin.LIVE || activeDriver == null) {
                return;
            }
            generation = syncGeneration;
            driver = activeDriver;
        }
        strategy.onRefresh(scope, new CenterSyncContext(generation, driver));
    }

    private void setSyncPhase(int generation, @NonNull SyncPhase nextPhase) {
        DeviceInfoSnapshot emitted = null;
        synchronized (stateLock) {
            if (generation != syncGeneration || origin != RecordOrigin.LIVE) {
                return;
            }
            DeviceLiveState nextLive = live.withSyncPhase(nextPhase);
            if (nextLive.equals(live)) {
                return;
            }
            live = nextLive;
            emitted = rebuildLocked();
        }
        notifyIfChanged(emitted);
    }

    @Nullable
    private DeviceInfoSnapshot rebuildLocked() {
        DeviceInfoSnapshot next = new DeviceInfoSnapshot(deviceId, record, profile, origin, live);
        if (next.equals(currentSnapshot)) {
            return null;
        }
        currentSnapshot = next;
        return next;
    }

    private void notifyIfChanged(@Nullable DeviceInfoSnapshot emitted) {
        if (emitted == null) {
            return;
        }
        for (Consumer<DeviceInfoSnapshot> listener : listeners) {
            listener.accept(emitted);
        }
    }

    private final class CenterSyncContext implements SyncContext {
        private final int generation;
        private final DeviceDriverPort driver;

        CenterSyncContext(int generation, DeviceDriverPort driver) {
            this.generation = generation;
            this.driver = driver;
        }

        @NonNull
        @Override
        public DeviceId deviceId() {
            return deviceId;
        }

        @Nullable
        @Override
        public DeviceProfileView profile() {
            return profile;
        }

        @Override
        public boolean supportsCapability(@NonNull String capabilityId) {
            return profile != null && profile.supports(capabilityId);
        }

        @Override
        public boolean isActive() {
            synchronized (stateLock) {
                return generation == syncGeneration && origin == RecordOrigin.LIVE && activeDriver == driver;
            }
        }

        @Override
        public void markSyncPhase(@NonNull SyncPhase phase) {
            setSyncPhase(generation, phase);
        }

        @Override
        public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(callback, "callback");
            if (!isActive()) {
                callback.accept(new DeviceWriteResult.Failed(DeviceFailure.NOT_READY));
                return;
            }
            driver.fetch(scope, result -> {
                if (!isActive()) {
                    return;
                }
                callback.accept(result);
            });
        }

        @Override
        public void fetchWithRetry(@NonNull RefreshScope scope,
                                   int maxRetries,
                                   @NonNull Consumer<DeviceWriteResult> callback) {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(callback, "callback");
            attemptFetch(scope, Math.max(0, maxRetries), callback);
        }

        private void attemptFetch(RefreshScope scope,
                                  int remainingRetries,
                                  Consumer<DeviceWriteResult> callback) {
            fetch(scope, result -> {
                if (!isActive()) {
                    return;
                }
                if (result instanceof DeviceWriteResult.Failed failed
                        && failed.failure() == DeviceFailure.TIMEOUT
                        && remainingRetries > 0) {
                    attemptFetch(scope, remainingRetries - 1, callback);
                    return;
                }
                callback.accept(result);
            });
        }
    }
}
