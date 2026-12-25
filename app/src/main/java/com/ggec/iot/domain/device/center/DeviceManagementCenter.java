package com.ggec.iot.domain.device.center;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.center.strategy.DeviceSyncStrategyRegistry;
import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RecordMode;
import com.ggec.iot.domain.device.model.RecordOutcome;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SavedRecordItem;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.DeviceRosterRepository;
import com.ggec.iot.domain.device.port.RecordPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.record.RecordFailure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * APP 侧设备管理总控中心（纯 Java 领域核心）。
 *
 * <p>核心架构：</p>
 * <ul>
 *   <li><b>每台设备一个 {@link DeviceInfoCenter}</b>：为台账中每台设备维护独立的设备信息管理中心实例。</li>
 *   <li><b>单活跃连接仲裁</b>：同一时刻只允许一台设备占用活跃蓝牙会话；切换设备时先断开旧设备并清空其
 *       {@code DeviceInfoCenter} 的实时态，再对新设备建连。</li>
 *   <li><b>首次连接自动编排</b>：连接结算为 {@code READY} 后，立即由目标设备的 {@code DeviceInfoCenter}
 *       按机型策略（{@link DeviceSyncStrategyRegistry}）发起首次信息拉取。</li>
 *   <li><b>主动上报实时投影</b>：订阅全部驱动的实时快照流，仅将当前活跃驱动的快照路由到活跃设备的
 *       {@code DeviceInfoCenter}，自动驱动台账视图与活跃设备视图实时更新。</li>
 *   <li><b>静态台账持久化</b>：{@link DeviceRosterRepository} 仅保存设备静态身份，绝不写入实时电量或能力值。</li>
 * </ul>
 */
public final class DeviceManagementCenter implements RecordPort {

    private final DeviceRosterRepository rosterRepo;
    private final DeviceDriverRegistry drivers;
    private final DeviceSyncStrategyRegistry strategies;
    private final LongSupplier clock;

    private final Object lock = new Object();
    private final Map<DeviceId, DeviceInfoCenter> centers = new LinkedHashMap<>();
    private final Map<DeviceId, Subscription> centerSubscriptions = new LinkedHashMap<>();
    private final List<Subscription> driverSubscriptions = new ArrayList<>();

    private final CopyOnWriteArrayList<Consumer<DeviceRosterView>> rosterListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Optional<DeviceInfoSnapshot>>> activeListeners =
            new CopyOnWriteArrayList<>();

    private long sessionGeneration;
    @Nullable
    private DeviceId activeSessionId;
    @Nullable
    private DeviceDriverPort activeDriver;
    @Nullable
    private Consumer<ConnectSettlement> pendingSettlement;
    @Nullable
    private DeviceTarget pendingTarget;

    private volatile DeviceRosterView currentRosterView = DeviceRosterView.empty();
    private volatile Optional<DeviceInfoSnapshot> currentActiveSnapshot = Optional.empty();

    public DeviceManagementCenter(@NonNull DeviceRosterRepository rosterRepo,
                                  @NonNull DeviceDriverRegistry drivers,
                                  @NonNull DeviceSyncStrategyRegistry strategies,
                                  @NonNull LongSupplier clock) {
        this.rosterRepo = Objects.requireNonNull(rosterRepo, "rosterRepo");
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.strategies = Objects.requireNonNull(strategies, "strategies");
        this.clock = Objects.requireNonNull(clock, "clock");
        bootstrapFromRoster();
        subscribeDrivers();
    }

    private void bootstrapFromRoster() {
        DeviceRoster initial = rosterRepo.current();
        synchronized (lock) {
            for (DeviceRecord record : initial.records()) {
                ensureCenterLocked(record);
            }
            rebuildViewsLocked(initial);
        }
    }

    private void subscribeDrivers() {
        for (DeviceDriverPort driver : drivers.allDrivers()) {
            Subscription sub = driver.observe(snapshot -> onDriverSnapshot(driver, snapshot));
            driverSubscriptions.add(sub);
        }
    }

    @NonNull
    public DeviceRosterView currentRoster() {
        return currentRosterView;
    }

    @NonNull
    public Optional<DeviceInfoSnapshot> currentActive() {
        return currentActiveSnapshot;
    }

    @NonNull
    public Optional<DeviceInfoCenter> centerOf(@NonNull DeviceId id) {
        Objects.requireNonNull(id, "id");
        synchronized (lock) {
            return Optional.ofNullable(centers.get(id));
        }
    }

    @NonNull
    public Subscription observeRoster(@NonNull Consumer<DeviceRosterView> listener) {
        Objects.requireNonNull(listener, "listener");
        rosterListeners.addIfAbsent(listener);
        listener.accept(currentRosterView);
        return () -> rosterListeners.remove(listener);
    }

    @NonNull
    public Subscription observeActive(@NonNull Consumer<Optional<DeviceInfoSnapshot>> listener) {
        Objects.requireNonNull(listener, "listener");
        activeListeners.addIfAbsent(listener);
        listener.accept(currentActiveSnapshot);
        return () -> activeListeners.remove(listener);
    }

    @NonNull
    public Subscription observeDevice(@NonNull DeviceId id,
                                      @NonNull Consumer<DeviceInfoSnapshot> listener) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(listener, "listener");
        DeviceInfoCenter center;
        synchronized (lock) {
            center = centers.get(id);
        }
        if (center == null) {
            return () -> { };
        }
        return center.observe(listener);
    }

    /**
     * 打开并连接一台设备（仅在连接成功结算为 {@code READY} 后才纳入台账并设为活跃设备）。
     */
    public void open(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(onSettled, "onSettled");

        Optional<DeviceDriverPort> maybeDriver = drivers.driverForModel(target.id().modelId());
        if (maybeDriver.isEmpty()) {
            onSettled.accept(new ConnectSettlement.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        DeviceDriverPort targetDriver = maybeDriver.get();

        DeviceDriverPort driverToDisconnect = null;
        DeviceInfoCenter previousCenter = null;
        Consumer<ConnectSettlement> superseded = null;
        DeviceInfoCenter existingCenter;
        long generation;
        DeviceTarget resolvedTarget;

        synchronized (lock) {
            // 若已经是当前 READY 设备，直接结算就绪。
            if (target.id().equals(activeSessionId)
                    && activeDriver == targetDriver
                    && centers.get(target.id()) != null
                    && centers.get(target.id()).current().isLive()) {
                onSettled.accept(new ConnectSettlement.Ready());
                return;
            }

            generation = ++sessionGeneration;
            superseded = pendingSettlement;
            pendingSettlement = onSettled;

            if (activeDriver != null) {
                driverToDisconnect = activeDriver;
            }
            if (activeSessionId != null && !activeSessionId.equals(target.id())) {
                previousCenter = centers.get(activeSessionId);
            }

            long now = clock.getAsLong();
            Optional<DeviceRecord> existingRecord = rosterRepo.current().find(target.id());
            resolvedTarget = existingRecord
                    .map(r -> r.withIdentity(target.identity(), now).toTarget())
                    .orElse(target);
            existingCenter = centers.get(target.id());

            pendingTarget = resolvedTarget;
            activeSessionId = target.id();
            activeDriver = targetDriver;
        }

        if (superseded != null) {
            superseded.accept(new ConnectSettlement.Failed(DeviceFailure.REJECTED));
        }
        if (driverToDisconnect != null) {
            driverToDisconnect.disconnect();
        }
        if (previousCenter != null) {
            previousCenter.onDisconnected();
        }

        if (existingCenter != null) {
            existingCenter.onConnecting();
        }
        publishViews();

        final long expectedGen = generation;
        targetDriver.connect(resolvedTarget, settlement -> onConnectSettled(expectedGen, target.id(), targetDriver, settlement));
    }

    /**
     * 主动断开当前活跃设备（保留台账记录，仅清空实时态）。
     */
    public void closeActive() {
        DeviceDriverPort driverToDisconnect;
        DeviceInfoCenter centerToClear;
        Consumer<ConnectSettlement> superseded;
        synchronized (lock) {
            sessionGeneration++;
            driverToDisconnect = activeDriver;
            centerToClear = activeSessionId != null ? centers.get(activeSessionId) : null;
            superseded = pendingSettlement;
            activeDriver = null;
            activeSessionId = null;
            pendingSettlement = null;
            pendingTarget = null;
        }
        if (superseded != null) {
            superseded.accept(new ConnectSettlement.Failed(DeviceFailure.REJECTED));
        }
        if (driverToDisconnect != null) {
            driverToDisconnect.disconnect();
        }
        if (centerToClear != null) {
            centerToClear.onDisconnected();
        }
        publishViews();
    }

    /**
     * 遗忘一台设备：原子校验并摘除活跃连接、台账与中心注册表，随后在锁外断开驱动并通知观察者。
     */
    public void forget(@NonNull DeviceId id) {
        Objects.requireNonNull(id, "id");
        DeviceDriverPort driverToDisconnect = null;
        DeviceInfoCenter centerToClear = null;
        Consumer<ConnectSettlement> superseded = null;
        Subscription removedSub;
        synchronized (lock) {
            if (id.equals(activeSessionId)) {
                sessionGeneration++;
                driverToDisconnect = activeDriver;
                centerToClear = centers.get(id);
                superseded = pendingSettlement;
                activeDriver = null;
                activeSessionId = null;
                pendingSettlement = null;
                pendingTarget = null;
            }
            centers.remove(id);
            removedSub = centerSubscriptions.remove(id);
            rosterRepo.update(roster -> roster.remove(id));
        }
        if (superseded != null) {
            superseded.accept(new ConnectSettlement.Failed(DeviceFailure.REJECTED));
        }
        if (driverToDisconnect != null) {
            driverToDisconnect.disconnect();
        }
        if (centerToClear != null) {
            centerToClear.onDisconnected();
        }
        if (removedSub != null) {
            removedSub.unsubscribe();
        }
        publishViews();
    }

    /**
     * 修改设备本地别名（纯静态身份更新，不触发连接变化）。
     */
    public void rename(@NonNull DeviceId id, @NonNull String alias) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(alias, "alias");
        DeviceInfoCenter center;
        DeviceRecord updated;
        synchronized (lock) {
            rosterRepo.update(roster -> roster.rename(id, alias));
            updated = rosterRepo.current().find(id).orElse(null);
            center = centers.get(id);
        }
        if (center != null && updated != null) {
            center.updateRecord(updated);
        }
        publishViews();
    }

    /**
     * 按指定作用域刷新当前活跃设备的信息。
     */
    public void refreshActive(@NonNull RefreshScope scope) {
        Objects.requireNonNull(scope, "scope");
        DeviceInfoCenter center;
        synchronized (lock) {
            center = activeSessionId != null ? centers.get(activeSessionId) : null;
        }
        if (center != null) {
            center.refresh(scope);
        }
    }

    /**
     * 写入当前活跃设备的控制项。
     */
    public void writeControl(@NonNull String capabilityId,
                             @NonNull ControlValue value,
                             @NonNull Runnable onStarted,
                             @NonNull Consumer<DeviceWriteResult> callback) {
        Objects.requireNonNull(capabilityId, "capabilityId");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(onStarted, "onStarted");
        Objects.requireNonNull(callback, "callback");
        DeviceDriverPort driver;
        synchronized (lock) {
            DeviceInfoCenter center = activeSessionId != null ? centers.get(activeSessionId) : null;
            driver = (center != null && center.current().isLive()) ? activeDriver : null;
        }
        if (driver == null) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.NOT_READY));
            return;
        }
        driver.writeWithProgress(capabilityId, value, onStarted, callback);
    }

    /**
     * 对当前活跃设备执行类型化动作。
     */
    public void performAction(@NonNull DeviceAction action,
                              @NonNull Consumer<DeviceWriteResult> callback) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(callback, "callback");
        DeviceDriverPort driver;
        synchronized (lock) {
            DeviceInfoCenter center = activeSessionId != null ? centers.get(activeSessionId) : null;
            driver = (center != null && center.current().isLive()) ? activeDriver : null;
        }
        if (driver == null) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.NOT_READY));
            return;
        }
        driver.perform(action, callback);
    }

    public void close() {
        closeActive();
        for (Subscription sub : driverSubscriptions) {
            sub.unsubscribe();
        }
        driverSubscriptions.clear();
        List<Subscription> subs;
        synchronized (lock) {
            subs = new ArrayList<>(centerSubscriptions.values());
            centerSubscriptions.clear();
            centers.clear();
        }
        for (Subscription sub : subs) {
            sub.unsubscribe();
        }
    }

    // -------------------------------------------------------------------------
    // RecordPort 代理：始终路由至当前活跃驱动的 RecordPort
    // -------------------------------------------------------------------------

    @Nullable
    private RecordPort activeRecordPort() {
        synchronized (lock) {
            return activeDriver != null ? activeDriver.recordPort() : null;
        }
    }

    @Override
    public void startStreamRecord(@NonNull StreamRecordObserver observer) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            observer.onError(RecordFailure.NOT_CONNECTED);
            return;
        }
        port.startStreamRecord(observer);
    }

    @Override
    public void stopStreamRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.stopStreamRecord(onComplete);
    }

    @Override
    public boolean isStreamRecording() {
        RecordPort port = activeRecordPort();
        return port != null && port.isStreamRecording();
    }

    @Override
    public void startDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.startDeviceRecord(onComplete);
    }

    @Override
    public void stopDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.stopDeviceRecord(onComplete);
    }

    @Override
    public void refreshDeviceRecords(@NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.refreshDeviceRecords(onComplete);
    }

    @Override
    public void syncDeviceRecord(@NonNull String fileId, @NonNull SyncProgressObserver observer) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            observer.onError(RecordFailure.NOT_CONNECTED);
            return;
        }
        port.syncDeviceRecord(fileId, observer);
    }

    @Override
    public void cancelSyncDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.cancelSyncDeviceRecord(onComplete);
    }

    @Override
    public void deleteDeviceRecord(@NonNull String fileId, @NonNull Consumer<RecordOutcome> onComplete) {
        RecordPort port = activeRecordPort();
        if (port == null) {
            onComplete.accept(new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED));
            return;
        }
        port.deleteDeviceRecord(fileId, onComplete);
    }

    @Override
    public List<SavedRecordItem> listLocalSavedFiles() {
        RecordPort port = activeRecordPort();
        if (port != null) {
            return port.listLocalSavedFiles();
        }
        List<SavedRecordItem> merged = new ArrayList<>();
        for (DeviceDriverPort driver : drivers.allDrivers()) {
            RecordPort rp = driver.recordPort();
            if (rp != null) {
                merged.addAll(rp.listLocalSavedFiles());
            }
        }
        return List.copyOf(merged);
    }

    @Override
    public RecordOutcome deleteLocalSavedFile(@NonNull String filePath) {
        RecordPort port = activeRecordPort();
        if (port != null) {
            return port.deleteLocalSavedFile(filePath);
        }
        for (DeviceDriverPort driver : drivers.allDrivers()) {
            RecordPort rp = driver.recordPort();
            if (rp != null) {
                RecordOutcome out = rp.deleteLocalSavedFile(filePath);
                if (out instanceof RecordOutcome.Ok) {
                    return out;
                }
            }
        }
        return new RecordOutcome.Failed(RecordFailure.NOT_CONNECTED);
    }

    @NonNull
    @Override
    public Set<RecordMode> supportedModes() {
        RecordPort port = activeRecordPort();
        return port != null ? port.supportedModes() : Set.of();
    }

    // -------------------------------------------------------------------------
    // 内部路由与事件处理
    // -------------------------------------------------------------------------

    private void onConnectSettled(long expectedGen,
                                  DeviceId targetId,
                                  DeviceDriverPort driver,
                                  ConnectSettlement settlement) {
        Consumer<ConnectSettlement> callback;
        DeviceInfoCenter center;
        DeviceRecord mergedRecord = null;
        synchronized (lock) {
            if (expectedGen != sessionGeneration) {
                return;
            }
            callback = pendingSettlement;
            pendingSettlement = null;
            DeviceTarget settledTarget = pendingTarget;
            pendingTarget = null;
            if (settlement instanceof ConnectSettlement.Ready) {
                DeviceTarget commitTarget = settledTarget != null
                        ? settledTarget
                        : new DeviceTarget(targetId, DeviceIdentity.unknown());
                DeviceSnapshot liveSnap = driver.snapshot();
                if (liveSnap != null) {
                    DeviceIdentity liveIdentity = new DeviceIdentity(
                            liveSnap.bleName(), liveSnap.classicAddress(), liveSnap.classicName());
                    DeviceIdentity mergedId = mergeIdentity(commitTarget.identity(), liveIdentity);
                    commitTarget = new DeviceTarget(commitTarget.id(), mergedId);
                }
                mergedRecord = upsertRosterRecord(commitTarget, clock.getAsLong(), true);
                center = ensureCenterLocked(mergedRecord);
            } else {
                activeDriver = null;
                activeSessionId = null;
                center = centers.get(targetId);
            }
        }

        if (settlement instanceof ConnectSettlement.Ready && center != null) {
            if (mergedRecord != null) {
                center.updateRecord(mergedRecord);
            }
            center.onReady(driver);
        } else if (center != null) {
            center.onDisconnected();
        }
        publishViews();
        if (callback != null) {
            callback.accept(settlement);
        }
    }

    private void onDriverSnapshot(DeviceDriverPort driver, DeviceSnapshot snapshot) {
        DeviceInfoCenter center;
        boolean dropped;
        synchronized (lock) {
            if (driver != activeDriver || activeSessionId == null) {
                return;
            }
            center = centers.get(activeSessionId);
            dropped = snapshot.connection() == ConnectionState.DISCONNECTED
                    && center != null
                    && center.current().isLive();
            if (dropped) {
                activeDriver = null;
                activeSessionId = null;
            }
        }
        if (center == null) {
            return;
        }
        if (dropped) {
            center.onDisconnected();
            publishViews();
        } else if (snapshot.connection() == ConnectionState.READY) {
            syncLiveIdentityIfImproved(center.deviceId(), center, snapshot);
            center.onDriverSnapshot(snapshot);
        }
    }

    private void syncLiveIdentityIfImproved(DeviceId id,
                                            DeviceInfoCenter center,
                                            DeviceSnapshot snapshot) {
        String liveClassicName = snapshot.classicName();
        String liveClassicAddr = snapshot.classicAddress();
        String liveBleName = snapshot.bleName();
        if (liveClassicName.isEmpty() && liveClassicAddr.isEmpty() && liveBleName.isEmpty()) {
            return;
        }
        DeviceRecord currentRecord = center.current().record();
        DeviceIdentity prev = currentRecord.identity();
        DeviceIdentity merged = mergeIdentity(prev, new DeviceIdentity(liveBleName, liveClassicAddr, liveClassicName));
        if (merged.equals(prev)) {
            return;
        }
        DeviceRecord updated;
        synchronized (lock) {
            long now = clock.getAsLong();
            rosterRepo.update(roster -> roster.find(id)
                    .map(r -> roster.upsert(r.withIdentity(merged, now), false))
                    .orElse(roster));
            updated = rosterRepo.current().find(id).orElse(null);
        }
        if (updated != null) {
            center.updateRecord(updated);
            publishViews();
        }
    }

    @NonNull
    private static DeviceIdentity mergeIdentity(@NonNull DeviceIdentity base, @NonNull DeviceIdentity live) {
        return new DeviceIdentity(
                !live.bleName().isEmpty() ? live.bleName() : base.bleName(),
                !live.classicAddress().isEmpty() ? live.classicAddress() : base.classicAddress(),
                !live.classicName().isEmpty() ? live.classicName() : base.classicName());
    }

    private DeviceRecord upsertRosterRecord(DeviceTarget target, long now, boolean makeActive) {
        rosterRepo.update(roster -> {
            Optional<DeviceRecord> existing = roster.find(target.id());
            DeviceRecord record = existing
                    .map(r -> r.withIdentity(target.identity(), now))
                    .orElseGet(() -> DeviceRecord.create(target, now));
            return roster.upsert(record, makeActive);
        });
        return rosterRepo.current().find(target.id())
                .orElseGet(() -> DeviceRecord.create(target, now));
    }

    private DeviceInfoCenter ensureCenterLocked(DeviceRecord record) {
        DeviceInfoCenter existing = centers.get(record.id());
        if (existing != null) {
            return existing;
        }
        DeviceProfileView profile = drivers.model(record.id().modelId()).orElse(null);
        DeviceInfoCenter created = new DeviceInfoCenter(
                record,
                profile,
                strategies.resolve(record.id().modelId()));
        centers.put(record.id(), created);
        Subscription sub = created.observeChanges(snapshot -> publishViews());
        centerSubscriptions.put(record.id(), sub);
        return created;
    }

    private void publishViews() {
        DeviceRosterView nextRoster;
        Optional<DeviceInfoSnapshot> nextActive;
        boolean rosterChanged;
        boolean activeChanged;
        synchronized (lock) {
            DeviceRosterView prevRoster = currentRosterView;
            Optional<DeviceInfoSnapshot> prevActive = currentActiveSnapshot;
            rebuildViewsLocked(rosterRepo.current());
            nextRoster = currentRosterView;
            nextActive = currentActiveSnapshot;
            rosterChanged = !Objects.equals(prevRoster, nextRoster);
            activeChanged = !Objects.equals(prevActive, nextActive);
        }
        if (rosterChanged) {
            for (Consumer<DeviceRosterView> listener : rosterListeners) {
                listener.accept(nextRoster);
            }
        }
        if (activeChanged) {
            for (Consumer<Optional<DeviceInfoSnapshot>> listener : activeListeners) {
                listener.accept(nextActive);
            }
        }
    }

    private void rebuildViewsLocked(DeviceRoster staticRoster) {
        List<DeviceInfoSnapshot> items = new ArrayList<>(staticRoster.records().size());
        for (DeviceRecord record : staticRoster.records()) {
            DeviceInfoCenter center = ensureCenterLocked(record);
            items.add(center.current());
        }
        DeviceId selectedId = staticRoster.activeId();
        DeviceRosterView view = new DeviceRosterView(items, selectedId);
        currentRosterView = view;
        currentActiveSnapshot = view.active();
    }
}
