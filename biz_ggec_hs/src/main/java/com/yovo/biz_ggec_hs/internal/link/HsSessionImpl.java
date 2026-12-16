package com.yovo.biz_ggec_hs.internal.link;





import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDualConnectionApi;
import android.os.Handler;
import android.os.Looper;

import com.yovo.biz_ggec_hs.internal.center.protocol.ProtocolInfo;
import com.yovo.biz_ggec_hs.internal.center.protocol.ProtocolPaired;
import com.yovo.biz_ggec_hs.internal.dual.HsDualConnectionController;
import com.yovo.biz_ggec_hs.internal.dual.HsDualConnectionStore;
import com.yovo.biz_ggec_hs.internal.interact.HsModels;
import com.yovo.biz_ggec_hs.internal.center.catalog.HsCatalogImpl;
import com.yovo.biz_ggec_hs.internal.center.port.HsAudioDataLink;
import com.yovo.biz_ggec_hs.internal.center.port.HsClassicRadio;
import com.yovo.biz_ggec_hs.internal.center.port.HsConnectionEvents;
import com.yovo.biz_ggec_hs.internal.interact.HsCapabilityRouter;
import com.yovo.biz_ggec_hs.internal.interact.HsSnapshotAssembler;
import com.yovo.biz_ggec_hs.provider.lib_common.log.HsLog;
import com.yovo.biz_ggec_hs.internal.center.protocol.Command;
import com.yovo.biz_ggec_hs.internal.center.protocol.CommandCompletion;
import com.yovo.biz_ggec_hs.internal.center.HsProtocolEngine;
import com.yovo.biz_ggec_hs.internal.center.protocol.inbound.DeviceDomainStore;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 会话实现：把协议引擎的字节与事件整理成对外契约。
 *
 * <p>职责边界：能力→命令的映射在 {@link HsCapabilityRouter}，快照整理在
 * {@link HsSnapshotAssembler}，失败归一在 {@link HsFailureMapper}；本类只做编排——
 * 判定可写/已知、下发命令、按主线程派发结果与事件。</p>
 *
 * <p>就绪看门狗的计时窗口由引擎的连接事件界定：起表在 {@code onConnecting}
 * （尝试开始），撤表在 {@code onConnected} / {@code onDisconnected} / {@code onConnectFailed}
 * （尝试终态）。</p>
 */
public final class HsSessionImpl {
    private static final String TAG = "HsSessionImpl";

    /** 连接尝试从开始到链路就绪的上限，超时则断开并上报。 */
    static final long CONNECT_READY_TIMEOUT_MILLIS = 12_000L;

    private final HsProtocolEngine engine;
    private final HsClassicRadio classicRadio;
    private final DeviceDomainStore domain;
    private final HsCatalogImpl catalog;
    private final HsCapabilityRouter router = new HsCapabilityRouter();
    private final HsSnapshotAssembler assembler = new HsSnapshotAssembler(router);
    private final MainThread mainThread;
    private final HsConnectReadyTimeout readyTimeout;
    private final CopyOnWriteArrayList<HsControl.Listener> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<HsControl.EventListener> eventListeners = new CopyOnWriteArrayList<>();
    private volatile HsSessionState state = HsSessionState.idle();
    private final HsDualConnectionStore dualStore = new HsDualConnectionStore();
    private final HsDualConnectionController dualController;
    /** 当前连接目标机型声明的能力集合；机型未登记时为空集（写入/动作一律不支持）。 */
    private volatile Set<HsDevice.Capability> sessionCapabilities = Set.of();
    /** 当前连接的产品型号、广播地址和扫描名。决定协议分支，也是界面标题的唯一来源。 */
    private volatile String connectedModelId = "";
    private volatile HsDevice.Radios connectedRadios = HsDevice.Radios.none();
    private volatile List<HsControl.Recording> recordings = List.of();
    private final HsSessionIntake intake;
    /** 当前连接代次。经典回调迟到时不得再去开 GATT。 */
    private final AtomicInteger connectGeneration = new AtomicInteger();
    private final ConnectionEvents connectionEvents = new ConnectionEvents();
    private final HsAudioDataLink audioDataLink;

    public HsSessionImpl(HsProtocolEngine engine, HsCatalogImpl catalog, HsClassicRadio classicRadio,
                         HsSessionIntake intake) {
        this(engine, catalog, new HandlerMainThread(new Handler(Looper.getMainLooper())),
                classicRadio, intake, null);
    }

    public HsSessionImpl(HsProtocolEngine engine, HsCatalogImpl catalog, HsClassicRadio classicRadio,
                         HsSessionIntake intake, HsAudioDataLink audioDataLink) {
        this(engine, catalog, new HandlerMainThread(new Handler(Looper.getMainLooper())),
                classicRadio, intake, audioDataLink);
    }

    /**
     * 包内装配入口：主线程投递与看门狗时序都由 {@code mainThread} 决定，
     * 用例注入可控实现来推进时间、观察事件顺序。
     */
    HsSessionImpl(HsProtocolEngine engine, HsCatalogImpl catalog, MainThread mainThread,
                  HsClassicRadio classicRadio, HsSessionIntake intake) {
        this(engine, catalog, mainThread, classicRadio, intake, null);
    }

    HsSessionImpl(HsProtocolEngine engine, HsCatalogImpl catalog, MainThread mainThread,
                  HsClassicRadio classicRadio, HsSessionIntake intake, HsAudioDataLink audioDataLink) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.classicRadio = Objects.requireNonNull(classicRadio, "classicRadio");
        this.domain = engine.domain();
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.intake = Objects.requireNonNull(intake, "intake");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.audioDataLink = audioDataLink;
        this.dualController = new HsDualConnectionController(dualStore, new HsDualConnectionController.Host() {
            @Override
            public void writeDualEnabled(boolean enabled, HsControl.Callback callback) {
                write(HsDevice.Capability.DUAL_CONNECTION, new HsControl.Value.Toggle(enabled), callback);
            }

            @Override
            public void performDualAction(HsControl.Action action, HsControl.Callback callback) {
                perform(action, callback);
            }
        });
        engine.applySessionIntake(intake.acceptDeviceReports(), intake.probeEarColorOnReady());
        this.readyTimeout = new HsConnectReadyTimeout(
                mainThread, CONNECT_READY_TIMEOUT_MILLIS, engine::onConnectAttemptTimedOut);
        // 连接事件恒挂在本类上：看门狗属于这次连接尝试，不取决于此刻有没有观察者。
        engine.setConnectionEvents(connectionEvents);
        engine.setDeviceObserver(new DomainEvents());
        engine.setRemoteStreamStop(this::onRemoteStreamStop);
    }

    public void connect(String modelId, HsDevice.Radios radios) {
        if (radios == null || radios.bleAddress() == null || radios.bleAddress().isBlank()) {
            throw new IllegalArgumentException("连接目标缺少 BLE 地址");
        }
        if (radios.classicAddress() == null || radios.classicAddress().isBlank()) {
            throw new IllegalArgumentException("连接目标缺少经典蓝牙地址");
        }
        connectedModelId = Objects.requireNonNull(modelId, "modelId");
        connectedRadios = radios;
        sessionCapabilities = capabilitiesOf(connectedModelId);
        if (audioDataLink != null) {
            audioDataLink.bindDevice(null);
        }
        dualStore.clear();
        recordings = List.of();
        readyTimeout.cancel();
        int current = connectGeneration.incrementAndGet();
        String bleAddress = radios.bleAddress().trim();
        classicRadio.cancel();
        classicRadio.open(radios.classicAddress().trim(), new HsClassicRadio.Callback() {
            @Override
            public void onReady() {
                if (current != connectGeneration.get()) {
                    return;
                }
                if (audioDataLink != null) {
                    audioDataLink.bindDevice(bleAddress);
                }
                engine.connect(bleAddress);
            }

            @Override
            public void onFailed(HsControl.Failure failure) {
                if (current != connectGeneration.get()) {
                    return;
                }
                connectionEvents.failBeforeLink(failure);
            }

            @Override
            public void onLost() {
                if (current != connectGeneration.get()) {
                    return;
                }
                if (engine.isReady()) {
                    engine.disconnect();
                } else {
                    connectionEvents.failBeforeLink(HsControl.Failure.DEVICE_ERROR);
                }
            }
        });
    }

    public HsControl.Peer peer() {
        return new HsControl.Peer(connectedModelId, connectedRadios);
    }

    public HsDualConnectionApi dualConnection() {
        return dualController;
    }

    public HsControl.Dual dual() {
        return dualStore.current().orElse(null);
    }

    public List<HsControl.Recording> recordings() {
        return recordings;
    }

    public void disconnect() {
        connectGeneration.incrementAndGet();
        readyTimeout.cancel();
        classicRadio.cancel();
        engine.disconnect();
    }

    private void clearPeer() {
        connectedModelId = "";
        connectedRadios = HsDevice.Radios.none();
        sessionCapabilities = Set.of();
        dualStore.clear();
        recordings = List.of();
        if (audioDataLink != null) {
            audioDataLink.bindDevice(null);
        }
    }

    public boolean isReady() {
        return engine.isReady();
    }

    public HsControl.State connectionState() {
        return state.connection();
    }

    public HsDevice.Snapshot snapshot() {
        return assembler.assemble(state, domain, dualStore.current());
    }

    public void observe(HsControl.Listener observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        mainThread.post(() -> {
            HsSessionState current = state;
            dispatch(() -> observer.onConnectionChanged(current.connection(), current.failure()));
            dispatch(() -> observer.onSnapshotChanged(snapshot()));
        });
    }

    public void removeObserver(HsControl.Listener observer) {
        observers.remove(observer);
    }

    public void observeEvents(HsControl.EventListener listener) {
        Objects.requireNonNull(listener, "listener");
        eventListeners.addIfAbsent(listener);
    }

    public void removeEvents(HsControl.EventListener listener) {
        eventListeners.remove(listener);
    }

    public HsControl.Outcome<HsControl.Value> read(HsDevice.Capability capability) {
        if (capability == null) {
            throw new IllegalArgumentException("能力不能为空");
        }
        if (!isReady()) {
            return new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY);
        }
        if (!isSupported(capability)) {
            return new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY);
        }
        HsControl.Value value = router.value(capability, domain, dualStore.current().orElse(null));
        if (value == null) {
            // 设备还没上报过该项：契约里没有「未知值」分类，用 NOT_READY 表达「尚不可读」。
            return new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY);
        }
        return new HsControl.Outcome.Ok<>(value);
    }

    public void write(HsDevice.Capability capability, HsControl.Value value, HsControl.Callback callback) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(callback, "callback");
        if (!isReady()) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY));
            return;
        }
        if (!isSupported(capability) || !HsCapabilityRouter.supportsWrite(capability)) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY));
            return;
        }
        // 能力与值不匹配属于调用方编程错误：当场抛出，不静默降级成一条失败回执。
        Command command = router.write(connectedModelId, capability, value);
        if (capability == HsDevice.Capability.DUAL_CONNECTION
                && value instanceof HsControl.Value.Toggle toggle) {
            submit(command, new HsControl.Callback() {
                @Override
                public void onStarted() {
                    callback.onStarted();
                }

                @Override
                public void onResult(HsControl.Outcome<Void> result) {
                    if (result instanceof HsControl.Outcome.Ok<?>) {
                        HsControl.Dual merged = dualStore.applyEnabled(toggle.enabled());
                        dispatchEvent(new HsControl.Event.DualConnectionChanged(merged));
                        dispatchSnapshot();
                    }
                    callback.onResult(result);
                }
            });
            return;
        }
        submit(command, new HsControl.Callback() {
            @Override
            public void onStarted() {
                callback.onStarted();
            }

            @Override
            public void onResult(HsControl.Outcome<Void> result) {
                if (result instanceof HsControl.Outcome.Ok<?>) {
                    // DeviceDomainStore 变更会自动经 DomainEvents 触发单次 dispatchSnapshot()，避免重复推送。
                    engine.applyConfirmedWrite(capability, value);
                }
                callback.onResult(result);
            }
        });
    }

    public void perform(HsControl.Action action, HsControl.Callback callback) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(callback, "callback");
        if (!isReady()) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY));
            return;
        }
        if (!isSupported(router.capabilityOf(action))) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY));
            return;
        }
        // 动作参数不合法同样属于调用方编程错误：当场抛出。
        List<Command> commands = router.commands(action, connectedModelId);
        if (commands.isEmpty()) {
            // 命令层不下发的动作（如 STREAM 录音，改由事件驱动承载）：立即给出终态，避免空命令导致回调永不触发。
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY));
            return;
        }
        if (action instanceof HsControl.Action.ResetControl) {
            submit(commands, new HsControl.Callback() {
                @Override
                public void onStarted() {
                    callback.onStarted();
                }

                @Override
                public void onResult(HsControl.Outcome<Void> result) {
                    if (result instanceof HsControl.Outcome.Ok<?>) {
                        engine.clearGestureSlots();
                        // 恢复出厂手势后立即向耳机重拉核心状态，同步默认手势配置。
                        fetchDeviceInfo(ignored -> { });
                    }
                    callback.onResult(result);
                }
            });
            return;
        }
        submit(commands, callback);
    }

    public void fetchDeviceInfo(HsControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady()) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY));
            return;
        }
        List<Command> coreQueries = router.sessionBootstrapQueries(connectedModelId);
        if (coreQueries.isEmpty()) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY));
            return;
        }
        // 核心首页聚合 + LDAC 作为必选批次决定回调结果；耳机颜色等附加探测尽力拉取，不拖垮整次同步。
        submit(coreQueries, callback);
        List<Command> allIntake = intake.readyQueries(connectedModelId);
        for (int i = coreQueries.size(); i < allIntake.size(); i++) {
            engine.submit(allIntake.get(i), null);
        }
    }

    public void fetchDualConnection(HsControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady()) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY));
            return;
        }
        if (!isSupported(HsDevice.Capability.DUAL_CONNECTION_DEVICES)) {
            postResult(callback, new HsControl.Outcome.Err<>(HsControl.Failure.UNSUPPORTED_CAPABILITY));
            return;
        }
        dualController.refresh(callback);
    }

    public void fetchRecordList(HsControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        perform(new HsControl.Action.ReadRecordList(), callback);
    }

    public void close() {
        connectGeneration.incrementAndGet();
        readyTimeout.cancel();
        clearPeer();
        observers.clear();
        eventListeners.clear();
        classicRadio.release();
        engine.release();
    }

    /** 一次写入/动作可能下发一条或多条命令，全部完成才给出唯一结果。 */
    private void submit(List<Command> commands, HsControl.Callback callback) {
        if (commands.size() == 1) {
            submit(commands.get(0), callback);
            return;
        }
        AtomicInteger remaining = new AtomicInteger(commands.size());
        AtomicReference<HsControl.Failure> firstFailure = new AtomicReference<>();
        AtomicBoolean startedForwarded = new AtomicBoolean(false);
        HsControl.Callback aggregator = new HsControl.Callback() {
            @Override
            public void onStarted() {
                // 多命令写入：首个命令进入处理中时向上转发一次 onStarted，语义与单命令一致。
                if (startedForwarded.compareAndSet(false, true)) {
                    callback.onStarted();
                }
            }

            @Override
            public void onResult(HsControl.Outcome<Void> result) {
                if (result instanceof HsControl.Outcome.Err<Void> failed) {
                    firstFailure.compareAndSet(null, failed.failure());
                }
                if (remaining.decrementAndGet() == 0) {
                    HsControl.Failure failure = firstFailure.get();
                    callback.onResult(failure == null
                            ? new HsControl.Outcome.Ok<>(null)
                            : new HsControl.Outcome.Err<>(failure));
                }
            }
        };
        for (Command command : commands) {
            submit(command, aggregator);
        }
    }

    private void submit(Command command, HsControl.Callback callback) {
        // 阶段映射：命令写入链路完成（SENT）→ 设备已受理「处理中」，回调一次 onStarted；
        // 终态仍只走 onResult。onStarted 至多一次，且不会晚于终态之后重复触发。
        AtomicBoolean started = new AtomicBoolean(false);
        Command.StateListener startedListener = (cmd, state) -> {
            if (state == Command.State.SENT && started.compareAndSet(false, true)) {
                mainThread.post(callback::onStarted);
            }
        };
        command.addStateListener(startedListener);
        engine.submit(command, (submitted, completion) -> mainThread.post(() -> {
            command.removeStateListener(startedListener);
            applyCompletionOnMain(submitted, completion);
            callback.onResult(HsFailureMapper.writeResult(completion));
        }));
    }

    /**
     * 命令回包里除「成功/失败」以外的结果落地：双连接页与录音列表由事件端口给出。
     * 判定只看回包形状，不按命令类型分支。
     */
    public void applyCompletion(Command command, CommandCompletion completion) {
        mainThread.post(() -> applyCompletionOnMain(command, completion));
    }

    private void applyCompletionOnMain(Command command, CommandCompletion completion) {
        Optional<HsControl.Event> event = router.deviceEvent(command, completion);
        if (event.isEmpty()) {
            return;
        }
        HsControl.Event applied = event.get();
        if (applied instanceof HsControl.Event.DualConnectionChanged changed) {
            HsControl.Dual merged = dualStore.applyPage(changed.state());
            applied = new HsControl.Event.DualConnectionChanged(merged);
        } else if (applied instanceof HsControl.Event.RecordFilesChanged changed) {
            recordings = changed.files();
        }
        dispatchEvent(applied);
        dispatchSnapshot();
    }

    private void postResult(HsControl.Callback callback, HsControl.Outcome<Void> result) {
        mainThread.post(() -> callback.onResult(result));
    }

    /** 当前机型是否声明了该能力。目录未登记机型时集合为空，因此一律不支持。 */
    private boolean isSupported(HsDevice.Capability capability) {
        return capability != null && sessionCapabilities.contains(capability);
    }

    private Set<HsDevice.Capability> capabilitiesOf(String modelId) {
        return catalog.model(modelId)
                .map(HsDevice.Product::capabilities)
                .map(Set::copyOf)
                .orElseGet(Set::of);
    }

    private void dispatchEvent(HsControl.Event event) {
        mainThread.post(() -> {
            for (HsControl.Listener observer : observers) {
                dispatch(() -> observer.onDeviceEvent(event));
            }
            for (HsControl.EventListener listener : eventListeners) {
                dispatch(() -> listener.onDeviceEvent(event));
            }
        });
    }

    private void dispatchSnapshot() {
        mainThread.post(() -> {
            HsDevice.Snapshot snapshot = snapshot();
            for (HsControl.Listener observer : observers) {
                dispatch(() -> observer.onSnapshotChanged(snapshot));
            }
        });
    }

    private void onRemoteStreamStop() {
        dispatchEvent(new HsControl.Event.RemoteStreamStop());
    }

    private static void dispatch(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            HsLog.e(TAG, "会话观察者执行失败", e);
        }
    }

    /**
     * 引擎连接事件的唯一入口：看门狗按「尝试开始 / 尝试终态」起表与撤表，
     * 同一事件再迁到会话状态并派发给观察者。
     */
    private final class ConnectionEvents implements HsConnectionEvents {

        @Override
        public void onConnecting(String macAddress) {
            readyTimeout.arm();
            publish(HsSessionState.connecting());
        }

        @Override
        public void onConnected(String macAddress) {
            readyTimeout.cancel();
            publish(HsSessionState.ready());
        }

        @Override
        public void onDisconnected(String reason) {
            readyTimeout.cancel();
            // 换目标时 connect() 已经写好新的双模身份，这里清掉会把新目标抹掉。
            if (!HsProtocolEngine.REASON_TARGET_SWITCHED.equals(reason)) {
                clearPeer();
            }
            publish(HsSessionState.disconnected(HsFailureMapper.ofDisconnectReason(reason)));
        }

        void failBeforeLink(HsControl.Failure failure) {
            readyTimeout.cancel();
            clearPeer();
            publish(HsSessionState.disconnected(failure));
        }

        @Override
        public void onConnectFailed(String reason) {
            readyTimeout.cancel();
            clearPeer();
            publish(HsSessionState.disconnected(HsFailureMapper.ofConnectFailure(reason)));
        }

        private void publish(HsSessionState next) {
            state = next;
            HsControl.Failure failure = next.failure();
            HsControl.State connection = next.connection();
            HsDevice.Snapshot snap = snapshot();
            mainThread.post(() -> {
                for (HsControl.Listener observer : observers) {
                    dispatch(() -> observer.onConnectionChanged(connection, failure));
                    dispatch(() -> observer.onSnapshotChanged(snap));
                }
            });
        }
    }

    /** 设备域事件到对外事件的翻译：会话层之外没有任何地方认识 {@link HsControl.Event}。 */
    private final class DomainEvents implements DeviceDomainStore.Observer {

        @Override
        public void onBatteryChanged(DeviceDomainStore.BatterySnapshot snapshot,
                                     int fields,
                                     int code) {
            HsDevice.Battery battery = HsSnapshotAssembler.toBattery(snapshot);
            dispatchEvent(new HsControl.Event.BatteryChanged(battery));
            dispatchSnapshot();
        }

        @Override
        public void onEqModeChanged(int mode) {
            dispatchSnapshot();
        }

        @Override
        public void onGameModeChanged(boolean enabled) {
            dispatchSnapshot();
        }

        @Override
        public void onLdacChanged(boolean enabled) {
            dispatchSnapshot();
        }

        @Override
        public void onFindAlertChanged(int status) {
            dispatchEvent(new HsControl.Event.FindAlertChanged(
                    Command.ResultCode.SUCCESS, status));
        }

        @Override
        public void onVoiceAssistantChanged(int code) {
            dispatchEvent(new HsControl.Event.VoiceAssistantChanged(
                    Command.ResultCode.SUCCESS, code));
        }

        @Override
        public void onBeginnerModeChanged(int earType, int actionType) {
            dispatchEvent(new HsControl.Event.BeginnerModeChanged(earType, actionType));
        }

        @Override
        public void onBeginnerModeEnabledChanged(boolean enabled) {
            dispatchSnapshot();
        }

        @Override
        public void onLeftAndRightEarExchangeChanged(int earType) {
            dispatchEvent(new HsControl.Event.EarExchangeChanged(earType));
        }

        @Override
        public void onServiceStatusChanged(Map<String, String> status) {
            dispatchEvent(new HsControl.Event.ServiceStatusChanged(status));
        }

        @Override
        public void onPairedDevicesChanged(List<ProtocolPaired> devices) {
            List<HsControl.Paired> mapped = HsModels.paired(devices);
            HsControl.Dual merged = dualStore.applyPairedDevices(mapped);
            dispatchEvent(new HsControl.Event.PairedDevicesChanged(mapped));
            dispatchEvent(new HsControl.Event.DualConnectionChanged(merged));
            dispatchSnapshot();
        }

        @Override
        public void onDeviceInfoChanged(ProtocolInfo info) {
            HsDevice.Info mapped = HsModels.info(info);
            if (mapped != null) {
                dispatchEvent(new HsControl.Event.DeviceInfoChanged(mapped));
            }
            dispatchSnapshot();
        }

        @Override
        public void onControlSettingsChanged() {
            dispatchSnapshot();
        }
    }

    /**
     * 主线程投递与看门狗计时共用的唯一调度出口。生产实现是主 {@link Handler}。
     */
    interface MainThread extends HsConnectReadyTimeout.Scheduler {

        void post(Runnable task);
    }

    private static final class HandlerMainThread implements MainThread {
        private final Handler handler;

        private HandlerMainThread(Handler handler) {
            this.handler = handler;
        }

        @Override
        public void post(Runnable task) {
            handler.post(task);
        }

        @Override
        public void postDelayed(Runnable task, long delayMillis) {
            handler.postDelayed(task, delayMillis);
        }

        @Override
        public void removeCallbacks(Runnable task) {
            handler.removeCallbacks(task);
        }
    }
}
