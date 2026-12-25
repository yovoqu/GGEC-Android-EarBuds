package com.yovo.biz_ggec_wy.internal.link;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.biz_ggec_wy.internal.center.catalog.WyCatalogImpl;
import com.yovo.biz_ggec_wy.internal.center.port.WyClassicRadioPort;
import com.yovo.biz_ggec_wy.internal.support.HexPreview;
import com.yovo.biz_ggec_wy.provider.lib_common.log.WyLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * WY 会话管理：管理控制通道与音频通道两条 SPP 链路的创建、连接、收发、音频路由与关闭。
 *
 * <p>规范化契约：</p>
 * <ul>
 *   <li>全部回调（连接态、快照、主动上报事件、命令回执）均在 {@link MainDispatcher} 主线程派发。</li>
 *   <li>连接就绪（READY）仅代表传输通道就绪，不静默下发业务查询；由上层调用 {@link #fetchDeviceInfo}。</li>
 *   <li>断连或非 READY 态一律清空实时数据，快照不残留旧电量或旧能力值。</li>
 *   <li>未实现的控制/动作诚实返回 {@link WyControl.Failure#UNSUPPORTED_CAPABILITY}，不做本地假写。</li>
 * </ul>
 */
public final class WySession {

    private static final String TAG = "WySession";
    /**
     * 外层兜底连接超时：必须覆盖底层两阶段预算（链路就绪 25s + 控制流 SPP 15s = 40s），
     * 避免在首次配对期间抢先于底层超时强杀连接。
     */
    private static final long CONNECT_READY_TIMEOUT_MS = 45_000L;
    private static final long BATTERY_QUERY_TIMEOUT_MS = 5_000L;

    public interface MainDispatcher {
        void post(@NonNull Runnable r);

        default void postDelayed(@NonNull Runnable r, long delayMillis) {
        }

        default void removeCallbacks(@NonNull Runnable r) {
        }
    }

    private static final class PendingBatteryQuery {
        final int partId;
        final WyControl.Callback callback;
        Runnable timeoutTask;

        PendingBatteryQuery(int partId, WyControl.Callback callback) {
            this.partId = partId;
            this.callback = callback;
        }
    }

    private final WyClassicRadioPort radio;
    private final WyCatalogImpl catalog;
    private final MainDispatcher mainDispatcher;
    private final CopyOnWriteArrayList<WyControl.Listener> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<WyControl.EventListener> eventListeners = new CopyOnWriteArrayList<>();

    private final Object batteryLock = new Object();
    private final List<PendingBatteryQuery> pendingBatteryQueries = new ArrayList<>();
    private final WyBatteryProtocol.FrameAccumulator frameAccumulator = new WyBatteryProtocol.FrameAccumulator();

    private final AtomicInteger connectGeneration = new AtomicInteger();
    @Nullable
    private volatile Runnable connectTimeoutTask;

    private volatile WySessionState sessionState = WySessionState.idle();
    private volatile WyControl.Peer peer = WyControl.Peer.none();
    private volatile WyDevice.Battery battery = WyDevice.Battery.unknown();
    private volatile WyDevice.Info deviceInfo = WyDevice.Info.unknown();
    private final Map<WyDevice.Capability, WyControl.Value> values = new LinkedHashMap<>();

    @Nullable
    private volatile Consumer<byte[]> audioChunkConsumer;
    @Nullable
    private volatile Consumer<byte[]> controlDataConsumer;

    public WySession(@NonNull WyClassicRadioPort radio,
                     @NonNull WyCatalogImpl catalog) {
        this(radio, catalog, createDefaultDispatcher());
    }

    public WySession(@NonNull WyClassicRadioPort radio,
                     @NonNull WyCatalogImpl catalog,
                     @NonNull MainDispatcher mainDispatcher) {
        this.radio = Objects.requireNonNull(radio, "radio");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");
    }

    private static MainDispatcher createDefaultDispatcher() {
        if (Looper.getMainLooper() != null) {
            Handler handler = new Handler(Looper.getMainLooper());
            return new MainDispatcher() {
                @Override
                public void post(@NonNull Runnable r) {
                    handler.post(r);
                }

                @Override
                public void postDelayed(@NonNull Runnable r, long delayMillis) {
                    handler.postDelayed(r, delayMillis);
                }

                @Override
                public void removeCallbacks(@NonNull Runnable r) {
                    handler.removeCallbacks(r);
                }
            };
        }
        return Runnable::run;
    }

    public void setAudioChunkConsumer(@Nullable Consumer<byte[]> consumer) {
        this.audioChunkConsumer = consumer;
    }

    public void setControlDataConsumer(@Nullable Consumer<byte[]> consumer) {
        this.controlDataConsumer = consumer;
    }

    @NonNull
    public WyControl.State connectionState() {
        return sessionState.state();
    }

    @NonNull
    public WyControl.Peer peer() {
        return peer;
    }

    public void observe(@NonNull WyControl.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        observers.addIfAbsent(listener);
        mainDispatcher.post(() -> {
            WySessionState current = sessionState;
            dispatchSafe(() -> listener.onConnectionChanged(current.state(), current.failure()));
            dispatchSafe(() -> listener.onSnapshotChanged(snapshot()));
        });
    }

    public void removeObserver(@NonNull WyControl.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        observers.remove(listener);
    }

    public void observeEvents(@NonNull WyControl.EventListener listener) {
        Objects.requireNonNull(listener, "listener");
        eventListeners.addIfAbsent(listener);
    }

    public void removeEvents(@NonNull WyControl.EventListener listener) {
        Objects.requireNonNull(listener, "listener");
        eventListeners.remove(listener);
    }

    @NonNull
    public WyDevice.Snapshot snapshot() {
        WyControl.State state = sessionState.state();
        if (state != WyControl.State.READY) {
            return new WyDevice.Snapshot(
                    state,
                    WyDevice.Battery.unknown(),
                    WyDevice.Info.unknown(),
                    Collections.emptyMap());
        }
        Map<WyDevice.Capability, WyControl.Value> copy;
        synchronized (values) {
            copy = new LinkedHashMap<>(values);
        }
        return new WyDevice.Snapshot(state, battery, deviceInfo, Collections.unmodifiableMap(copy));
    }

    public void connect(@NonNull String modelId, @NonNull WyDevice.Radios radios) {
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(radios, "radios");
        String address = radios.classicAddress();
        if (address == null || address.isBlank()) {
            int gen;
            synchronized (this) {
                cancelConnectTimeout();
                gen = connectGeneration.incrementAndGet();
                this.peer = WyControl.Peer.none();
                resetSessionData(WyControl.Failure.INTERNAL_ERROR);
                sessionState = WySessionState.disconnected(WyControl.Failure.INTERNAL_ERROR);
            }
            radio.disconnect();
            dispatchConnectionAndSnapshot(gen, WyControl.State.DISCONNECTED, WyControl.Failure.INTERNAL_ERROR);
            return;
        }

        final int generation;
        synchronized (this) {
            cancelConnectTimeout();
            generation = connectGeneration.incrementAndGet();
            this.peer = new WyControl.Peer(modelId, radios);
            resetSessionData(WyControl.Failure.DISCONNECTED);
            this.sessionState = WySessionState.connecting();
            armConnectTimeout(generation);
        }
        dispatchConnectionAndSnapshot(generation, WyControl.State.CONNECTING, null);
        WyLog.i(TAG, "发起双通道 SPP 连接: " + modelId + " " + address);

        radio.connect(address, new WyClassicRadioPort.SppStateListener() {
            @Override
            public void onControlStateChanged(@NonNull WyClassicRadioPort.SppState state,
                                              @Nullable WyControl.Failure failure) {
                if (generation != connectGeneration.get()) {
                    return;
                }
                WyLog.i(TAG, "控制流 SPP 状态变更: " + state + ", failure=" + failure);
                handleControlSppState(generation, state, failure);
            }

            @Override
            public void onAudioStateChanged(@NonNull WyClassicRadioPort.SppState state,
                                            @Nullable WyControl.Failure failure) {
                if (generation != connectGeneration.get()) {
                    return;
                }
                WyLog.i(TAG, "音频流 SPP 状态变更: " + state + ", failure=" + failure);
                handleAudioSppState(state, failure);
            }

            @Override
            public void onControlDataReceived(@NonNull byte[] data) {
                if (generation != connectGeneration.get()) {
                    return;
                }
                WyLog.d(TAG, "SPP接收控制命令数据: " + HexPreview.of(data, 48));
                handleControlData(data);
            }

            @Override
            public void onAudioDataReceived(@NonNull byte[] data) {
                if (generation != connectGeneration.get()) {
                    return;
                }
                WyLog.d(TAG, "SPP接收音频数据: " + HexPreview.of(data, 48));
                Consumer<byte[]> consumer = audioChunkConsumer;
                if (consumer != null && data != null && data.length > 0) {
                    consumer.accept(data);
                }
            }
        });
    }

    private void armConnectTimeout(int generation) {
        Runnable task = () -> {
            final int timeoutGen;
            synchronized (this) {
                if (generation != connectGeneration.get()) {
                    return;
                }
                if (sessionState.state() != WyControl.State.CONNECTING) {
                    return;
                }
                WyLog.w(TAG, "控制流 SPP 连接超时");
                timeoutGen = connectGeneration.incrementAndGet();
                this.peer = WyControl.Peer.none();
                sessionState = WySessionState.disconnected(WyControl.Failure.TIMEOUT);
                resetSessionData(WyControl.Failure.TIMEOUT);
            }
            radio.disconnect();
            dispatchConnectionAndSnapshot(timeoutGen, WyControl.State.DISCONNECTED, WyControl.Failure.TIMEOUT);
        };
        connectTimeoutTask = task;
        mainDispatcher.postDelayed(task, CONNECT_READY_TIMEOUT_MS);
    }

    private void cancelConnectTimeout() {
        Runnable task = connectTimeoutTask;
        connectTimeoutTask = null;
        if (task != null) {
            mainDispatcher.removeCallbacks(task);
        }
    }

    private synchronized void handleControlSppState(int generation,
                                                    @NonNull WyClassicRadioPort.SppState state,
                                                    @Nullable WyControl.Failure failure) {
        if (generation != connectGeneration.get()) {
            return;
        }
        if (state == WyClassicRadioPort.SppState.CONNECTED) {
            if (radio.isControlConnected() && sessionState.state() != WyControl.State.READY) {
                cancelConnectTimeout();
                refreshPeerClassicName();
                sessionState = WySessionState.ready();
                WyLog.i(TAG, "控制流 SPP 就绪 (Ready)");
                dispatchConnectionAndSnapshot(generation, WyControl.State.READY, null);
            }
        } else if (state == WyClassicRadioPort.SppState.DISCONNECTED
                || state == WyClassicRadioPort.SppState.FAILED) {
            cancelConnectTimeout();
            if (sessionState.state() != WyControl.State.DISCONNECTED
                    && sessionState.state() != WyControl.State.IDLE) {
                WyControl.Failure resolved = failure != null ? failure : WyControl.Failure.DISCONNECTED;
                this.peer = WyControl.Peer.none();
                sessionState = WySessionState.disconnected(resolved);
                WyLog.w(TAG, "控制流 SPP 连接断开: " + resolved);
                resetSessionData(resolved);
                radio.disconnectAudioSpp();
                dispatchConnectionAndSnapshot(generation, WyControl.State.DISCONNECTED, resolved);
            }
        }
    }

    private void handleAudioSppState(@NonNull WyClassicRadioPort.SppState state,
                                     @Nullable WyControl.Failure failure) {
        WyLog.d(TAG, "音频流 SPP 通道状态: " + state + (failure != null ? (", failure=" + failure) : ""));
    }

    /**
     * 链路就绪后从系统协议栈回读一次真实经典蓝牙名称：若扫描阶段因未配对而未解析到经典名，
     * 此刻已完成配对/ACL/SPP 握手，系统已掌握真实经典名，立即收敛 {@link #peer}。
     */
    private void refreshPeerClassicName() {
        WyControl.Peer current = this.peer;
        String address = current.radios().classicAddress();
        if (address.isEmpty()) {
            return;
        }
        String resolved = radio.resolveClassicName(address).trim();
        if (resolved.isEmpty() || resolved.equals(current.radios().classicName())) {
            return;
        }
        WyDevice.Radios prev = current.radios();
        this.peer = new WyControl.Peer(
                current.modelId(),
                new WyDevice.Radios(prev.bleAddress(), prev.bleName(), prev.classicAddress(), resolved));
        WyLog.i(TAG, "连接就绪后收敛经典蓝牙名称: " + resolved + " (" + address + ")");
    }

    private void handleControlData(@NonNull byte[] data) {
        WyLog.d(TAG, "收到控制流数据长度: " + data.length);
        List<byte[]> frames = frameAccumulator.append(data);
        for (byte[] frame : frames) {
            Optional<WyBatteryProtocol.BatteryUpdate> batteryUpdate = WyBatteryProtocol.parseFrame(frame);
            if (batteryUpdate.isPresent()) {
                handleBatteryUpdate(batteryUpdate.get());
            }
        }
        Consumer<byte[]> consumer = controlDataConsumer;
        if (consumer != null && data != null && data.length > 0) {
            consumer.accept(data);
        }
    }

    public void disconnect() {
        WyLog.i(TAG, "主动断开连接");
        final int gen;
        synchronized (this) {
            cancelConnectTimeout();
            gen = connectGeneration.incrementAndGet();
            this.peer = WyControl.Peer.none();
            sessionState = WySessionState.disconnected(null);
            resetSessionData(WyControl.Failure.DISCONNECTED);
        }
        radio.disconnect();
        dispatchConnectionAndSnapshot(gen, WyControl.State.DISCONNECTED, null);
    }

    public void close() {
        disconnect();
        radio.release();
        observers.clear();
        eventListeners.clear();
    }

    @NonNull
    public WyControl.Outcome<WyControl.Value> read(@NonNull WyDevice.Capability capability) {
        Objects.requireNonNull(capability, "capability");
        if (sessionState.state() != WyControl.State.READY) {
            return new WyControl.Outcome.Err<>(WyControl.Failure.NOT_READY);
        }
        if (!catalog.supports(peer.modelId(), capability)) {
            return new WyControl.Outcome.Err<>(WyControl.Failure.UNSUPPORTED_CAPABILITY);
        }
        synchronized (values) {
            WyControl.Value val = values.get(capability);
            if (val != null) {
                return new WyControl.Outcome.Ok<>(val);
            }
        }
        return new WyControl.Outcome.Err<>(WyControl.Failure.NOT_READY);
    }

    public void write(@NonNull WyDevice.Capability capability,
                      @NonNull WyControl.Value value,
                      @NonNull WyControl.Callback callback) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(callback, "callback");
        if (sessionState.state() != WyControl.State.READY) {
            postResult(callback, new WyControl.Outcome.Err<>(WyControl.Failure.NOT_READY));
            return;
        }
        // WY 协议当前不包含可写设置项：诚实返回 UNSUPPORTED_CAPABILITY，禁止假写本地 Map。
        postResult(callback, new WyControl.Outcome.Err<>(WyControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    public void perform(@NonNull WyControl.Action action, @NonNull WyControl.Callback callback) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(callback, "callback");
        if (sessionState.state() != WyControl.State.READY) {
            postResult(callback, new WyControl.Outcome.Err<>(WyControl.Failure.NOT_READY));
            return;
        }
        if (action instanceof WyControl.Action.SyncDeviceState) {
            fetchDeviceInfo(callback);
            return;
        }
        postResult(callback, new WyControl.Outcome.Err<>(WyControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    /**
     * 显式拉取 WY01 基础设备信息（三部分电量查询）。
     */
    public void fetchDeviceInfo(@NonNull WyControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        queryBattery(WyBatteryProtocol.PART_ALL, callback);
    }

    /**
     * 查询 WY01 电量：
     * {@code PART_ALL(0x00)} 发送 {@code 99 EC 80 00 01 00 12 34}；
     * {@code PART_LEFT(0x01)/PART_RIGHT(0x02)/PART_CASE(0x03)} 发送 {@code 99 EC 80 00 01 01/02/03 12 34}。
     */
    public void queryBattery(int partId, @Nullable WyControl.Callback callback) {
        if (sessionState.state() != WyControl.State.READY) {
            if (callback != null) {
                postResult(callback, new WyControl.Outcome.Err<>(WyControl.Failure.NOT_READY));
            }
            return;
        }
        byte[] frame = WyBatteryProtocol.queryFrame(partId);
        PendingBatteryQuery pending = callback != null ? new PendingBatteryQuery(partId, callback) : null;
        if (pending != null) {
            Runnable timeoutTask = () -> {
                boolean removed;
                synchronized (batteryLock) {
                    removed = pendingBatteryQueries.remove(pending);
                }
                if (removed) {
                    WyLog.w(TAG, "电量查询超时, partId=0x" + Integer.toHexString(partId));
                    dispatchSafe(() -> pending.callback.onResult(
                            new WyControl.Outcome.Err<>(WyControl.Failure.TIMEOUT)));
                }
            };
            pending.timeoutTask = timeoutTask;
            synchronized (batteryLock) {
                pendingBatteryQueries.add(pending);
            }
            mainDispatcher.postDelayed(timeoutTask, BATTERY_QUERY_TIMEOUT_MS);
        }

        radio.sendControl(frame, (success, failure) -> {
            if (success) {
                if (pending != null) {
                    boolean stillPending;
                    synchronized (batteryLock) {
                        stillPending = pendingBatteryQueries.contains(pending);
                    }
                    if (stillPending) {
                        mainDispatcher.post(() -> dispatchSafe(pending.callback::onStarted));
                    }
                }
                return;
            }
            if (pending != null) {
                boolean removed;
                synchronized (batteryLock) {
                    removed = pendingBatteryQueries.remove(pending);
                }
                if (removed) {
                    mainDispatcher.removeCallbacks(pending.timeoutTask);
                    WyControl.Failure resolved = failure != null ? failure : WyControl.Failure.DEVICE_ERROR;
                    postResult(pending.callback, new WyControl.Outcome.Err<>(resolved));
                }
            }
        });
    }

    private void handleBatteryUpdate(@NonNull WyBatteryProtocol.BatteryUpdate update) {
        WyDevice.Battery previous;
        WyDevice.Battery updated;
        List<PendingBatteryQuery> completed = new ArrayList<>();
        synchronized (batteryLock) {
            previous = this.battery;
            updated = WyBatteryProtocol.applyUpdate(previous, update);
            this.battery = updated;

            Iterator<PendingBatteryQuery> it = pendingBatteryQueries.iterator();
            while (it.hasNext()) {
                PendingBatteryQuery query = it.next();
                boolean matches = update instanceof WyBatteryProtocol.BatteryUpdate.All
                        || (update instanceof WyBatteryProtocol.BatteryUpdate.Single single
                        && query.partId == single.partId());
                if (matches) {
                    it.remove();
                    completed.add(query);
                }
            }
        }

        if (!updated.equals(previous)) {
            WyLog.i(TAG, "WY01 电量更新: left=" + updated.leftLevel()
                    + ", right=" + updated.rightLevel()
                    + ", case=" + updated.caseLevel());
            dispatchDeviceEvent(new WyControl.Event.BatteryChanged(updated));
            dispatchSnapshotChanged();
        }

        for (PendingBatteryQuery query : completed) {
            mainDispatcher.removeCallbacks(query.timeoutTask);
            postResult(query.callback, new WyControl.Outcome.Ok<>(null));
        }
    }

    private void resetSessionData(@NonNull WyControl.Failure failure) {
        frameAccumulator.reset();
        List<PendingBatteryQuery> cancelled;
        synchronized (batteryLock) {
            this.battery = WyDevice.Battery.unknown();
            this.deviceInfo = WyDevice.Info.unknown();
            cancelled = new ArrayList<>(pendingBatteryQueries);
            pendingBatteryQueries.clear();
        }
        synchronized (values) {
            values.clear();
        }
        for (PendingBatteryQuery query : cancelled) {
            mainDispatcher.removeCallbacks(query.timeoutTask);
            postResult(query.callback, new WyControl.Outcome.Err<>(failure));
        }
    }

    private void postResult(@NonNull WyControl.Callback callback, @NonNull WyControl.Outcome<Void> result) {
        mainDispatcher.post(() -> dispatchSafe(() -> callback.onResult(result)));
    }

    private void dispatchDeviceEvent(@NonNull WyControl.Event event) {
        mainDispatcher.post(() -> {
            for (WyControl.Listener observer : observers) {
                dispatchSafe(() -> observer.onDeviceEvent(event));
            }
            for (WyControl.EventListener listener : eventListeners) {
                dispatchSafe(() -> listener.onDeviceEvent(event));
            }
        });
    }

    private void dispatchConnectionAndSnapshot(int generation,
                                               WyControl.State state,
                                               @Nullable WyControl.Failure failure) {
        WyDevice.Snapshot snap = snapshot();
        mainDispatcher.post(() -> {
            if (generation != connectGeneration.get()) {
                return;
            }
            for (WyControl.Listener observer : observers) {
                dispatchSafe(() -> observer.onConnectionChanged(state, failure));
                dispatchSafe(() -> observer.onSnapshotChanged(snap));
            }
        });
    }

    private void dispatchSnapshotChanged() {
        WyDevice.Snapshot snap = snapshot();
        mainDispatcher.post(() -> {
            for (WyControl.Listener observer : observers) {
                dispatchSafe(() -> observer.onSnapshotChanged(snap));
            }
        });
    }

    private static void dispatchSafe(@NonNull Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            WyLog.e(TAG, "会话观察者执行失败", e);
        }
    }
}
