package com.ggec.iot.ui.device.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RecordFileView;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.usecase.ForgetDevice;
import com.ggec.iot.domain.device.usecase.ObserveActiveDevice;
import com.ggec.iot.domain.device.usecase.RunDeviceAction;
import com.ggec.iot.domain.device.usecase.SyncDeviceInfo;
import com.ggec.iot.domain.device.usecase.WriteDeviceControl;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.WriteState;
import com.ggec.iot.ui.device.settings.section.SettingsInteractionListener;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 设置页状态机：订阅快照、从能力目录取描述、把界面的类型化意图交给用例。
 *
 * <p>写入只走 {@link WriteDeviceControl}（{@code DevicePort.write}），动作只走
 * {@link RunDeviceAction}（{@code DevicePort.perform}）。本类不拼协议字节、不推导值域、
 * 不吞失败：失败分类经 {@link #events()} 交给宿主播文案。</p>
 *
 * <p><b>写入状态的唯一来源</b>是 {@link #writes}：每次写入先落 {@code SENDING}（带本次值），
 * 链路写完成转 {@code PROCESSING}，端口结果落 {@code CONFIRMED}（保留本次值，设备不回读也能显示）
 * 或 {@code FAILED}（丢弃本次值 → 呈现自动回退到设备上报值）。视图层不再保存任何「未确认」副本。</p>
 */
public final class DeviceSettingsViewModel extends ViewModel implements SettingsInteractionListener {

    private final DeviceCapabilityGroup group;
    private final DeviceCapabilityCatalog catalog;
    private final ObserveActiveDevice observeActive;
    private final WriteDeviceControl writeControl;
    private final RunDeviceAction runAction;
    private final SyncDeviceInfo syncDeviceInfo;
    private final ForgetDevice forgetDevice;
    private final DeviceSettingsUiMapper mapper;

    private final MutableLiveData<DeviceSettingsUiState> uiState = new MutableLiveData<>();
    private final OneShotLiveData<DeviceSettingsEvent> events = new OneShotLiveData<>();

    /** 本次连接内的写入槽，按能力 id 索引。 */
    private final Map<String, DeviceSettingsUiState.WriteSlot> writes = new LinkedHashMap<>();
    private final AtomicLong writeSeq = new AtomicLong();
    private final Map<String, Long> activeSeq = new LinkedHashMap<>();

    @Nullable
    private DeviceInfoSnapshot activeInfo;
    private DeviceSnapshot snapshot = DeviceSnapshot.idle();
    private Subscription subscription;
    private boolean listDataRequested;

    public DeviceSettingsViewModel(@NonNull DeviceCapabilityGroup group,
                                   @NonNull DeviceCapabilityCatalog catalog,
                                   @NonNull ObserveActiveDevice observeActive,
                                   @NonNull WriteDeviceControl writeControl,
                                   @NonNull RunDeviceAction runAction,
                                   @NonNull SyncDeviceInfo syncDeviceInfo,
                                   @NonNull ForgetDevice forgetDevice,
                                   @NonNull DeviceSettingsUiMapper mapper) {
        this.group = Objects.requireNonNull(group, "group");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.observeActive = Objects.requireNonNull(observeActive, "observeActive");
        this.writeControl = Objects.requireNonNull(writeControl, "writeControl");
        this.runAction = Objects.requireNonNull(runAction, "runAction");
        this.syncDeviceInfo = Objects.requireNonNull(syncDeviceInfo, "syncDeviceInfo");
        this.forgetDevice = Objects.requireNonNull(forgetDevice, "forgetDevice");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @NonNull
    public LiveData<DeviceSettingsUiState> uiState() {
        return uiState;
    }

    /** 写入失败、动作结果与页面级通知：一次性事件，页面消费后立即清空。 */
    @NonNull
    public LiveData<DeviceSettingsEvent> events() {
        return events;
    }

    @NonNull
    public DeviceCapabilityGroup group() {
        return group;
    }

    public void start() {
        if (subscription != null) {
            return;
        }
        subscription = observeActive.execute(this::onDeviceInfo);
    }

    /** 控件写入：只看连接是否可写，值域与协议全部在域层。 */
    public void write(@NonNull String capabilityId, @NonNull ControlValue value) {
        if (!isWritable()) {
            return;
        }
        final long seq;
        synchronized (this) {
            DeviceSettingsUiState.WriteSlot existing = writes.get(capabilityId);
            if (existing != null && existing.state().inFlight()) {
                // 同一能力已有一次写入在途：忽略重复下发（重绘前双击/无障碍重复触发/程序化重复调用）。
                return;
            }
            seq = writeSeq.incrementAndGet();
            activeSeq.put(capabilityId, seq);
            // 点击即先切换：立即落 SENDING 并带本次目标值，视图据此先翻到目标位置并禁用重复点击。
            writes.put(capabilityId, new DeviceSettingsUiState.WriteSlot(
                    WriteState.SENDING, Optional.of(value)));
        }
        publish();
        writeControl.execute(capabilityId, value,
                () -> onWriteStarted(capabilityId, value, seq),
                result -> onWriteResult(capabilityId, value, seq, result));
    }

    /**
     * 链路写完成 / 设备已受理：SENDING → PROCESSING（仍在途，仍禁用点击）。
     * 只认领“本次写入序号且槽仍为 SENDING”的信号，避免旧写入/同值迟到信号覆盖新写入或终态。
     */
    private void onWriteStarted(@NonNull String capabilityId, @NonNull ControlValue value, long seq) {
        synchronized (this) {
            if (!isActiveSeq(capabilityId, seq)) {
                return;
            }
            DeviceSettingsUiState.WriteSlot slot = writes.get(capabilityId);
            if (slot == null || slot.state() != WriteState.SENDING) {
                return;
            }
            writes.put(capabilityId, new DeviceSettingsUiState.WriteSlot(
                    WriteState.PROCESSING, Optional.of(value)));
        }
        publish();
    }

    /** 类型化动作：重启、清除配对、查找耳机、录音等。 */
    public void run(@NonNull DeviceAction action) {
        if (!isWritable()) {
            return;
        }
        runAction.execute(action, this::onActionResult);
    }

    @Override
    public void onToggle(@NonNull String capabilityId, boolean enabled) {
        write(capabilityId, new ControlValue.Toggle(enabled));
    }

    @Override
    public void onChoice(@NonNull String capabilityId, @NonNull String optionId) {
        write(capabilityId, new ControlValue.Choice(optionId));
    }

    @Override
    public void onLevel(@NonNull String capabilityId, int level) {
        write(capabilityId, new ControlValue.Level(level));
    }

    @Override
    public void onCurve(@NonNull String capabilityId, @NonNull String name,
                        @NonNull List<Integer> points) {
        write(capabilityId, new ControlValue.Curve(name, points));
    }

    /**
     * 行级动作。穷尽 {@link DeviceSettingRow.ActionKind}，没有 {@code default} 空分支：
     *
     * <ul>
     *   <li>无载荷的动作直接路由到对应的 {@link DeviceAction}；</li>
     *   <li>{@code RENAME} / {@code RECORD_LOCAL} / {@code RECORD_STREAM} 必须带载荷
     *       （名称、开始或结束），行级通道无法表达，落成显式
     *       {@link DeviceSettingsEvent.ActionUnsupported}，由宿主提示；载荷版本分别由
     *       {@link #onRename} / {@link #onStartRecordLocal} / {@link #onStopRecordLocal} /
     *       {@link #onStartRecordStream} / {@link #onStopRecordStream} 承担。</li>
     * </ul>
     */
    @Override
    public void onAction(@NonNull DeviceSettingRow.ActionKind kind) {
        switch (kind) {
            case REBOOT -> run(new DeviceAction.Reboot());
            case CLEAR_PAIRING -> run(new DeviceAction.ClearPairing());
            case RESET_CONTROL -> run(new DeviceAction.ResetControl());
            case DEVICE_MANAGEMENT -> forgetActive();
            case FIND_EAR -> run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.BOTH));
            case RECORD_TRANSFER -> transferNewestRecord();
            case RENAME, RECORD_LOCAL, RECORD_STREAM ->
                    events.postValue(new DeviceSettingsEvent.ActionUnsupported(kind));
        }
    }

    @Override
    public void onFindEarLeft() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.LEFT));
    }

    @Override
    public void onFindEarRight() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.RIGHT));
    }

    @Override
    public void onStopFindAlert() {
        run(new DeviceAction.StopFindAlert());
    }

    @Override
    public void onRename(@NonNull String newName) {
        run(new DeviceAction.Rename(newName));
    }

    @Override
    public void onReboot() {
        run(new DeviceAction.Reboot());
    }

    @Override
    public void onClearPairing() {
        run(new DeviceAction.ClearPairing());
    }

    @Override
    public void onResetControl() {
        run(new DeviceAction.ResetControl());
    }

    @Override
    public void onStartRecordLocal() {
        run(new DeviceAction.StartRecord(DeviceAction.RecordMode.LOCAL));
    }

    @Override
    public void onStopRecordLocal() {
        run(new DeviceAction.StopRecord(DeviceAction.RecordMode.LOCAL));
    }

    @Override
    public void onStartRecordStream() {
        run(new DeviceAction.StartRecord(DeviceAction.RecordMode.STREAM));
    }

    @Override
    public void onStopRecordStream() {
        run(new DeviceAction.StopRecord(DeviceAction.RecordMode.STREAM));
    }

    @Override
    public void onFileTransfer(@NonNull String fileId) {
        run(new DeviceAction.TransferRecord(fileId, true));
    }

    @Override
    public void onRefreshPairedDevices() {
        run(new DeviceAction.ReadPairedDevices());
    }

    @Override
    public void onForgetActive() {
        forgetActive();
    }

    @Override
    public void onConnectPairedDevice(@NonNull String address) {
        run(new DeviceAction.ConnectPairedDevice(address));
    }

    @Override
    public void onDisconnectPairedDevice(@NonNull String address) {
        run(new DeviceAction.DisconnectPairedDevice(address));
    }

    @Override
    public void onSetPriorityPairedDevice(@NonNull String address) {
        run(new DeviceAction.SetPriorityPairedDevice(address));
    }

    @Override
    public void onForgetPairedDevice(@NonNull String address) {
        run(new DeviceAction.ForgetPairedDevice(address));
    }

    /** 设备管理：忘记设备（先断开活动会话、再从台账移除）；成功后由宿主关闭本页。 */
    public void forgetActive() {
        DeviceId id = activeId();
        if (id == null) {
            events.postValue(new DeviceSettingsEvent.RosterMissing());
            return;
        }
        forgetDevice.execute(id);
        events.postValue(new DeviceSettingsEvent.Closed());
    }

    @Nullable
    private synchronized DeviceId activeId() {
        return activeInfo != null ? activeInfo.id() : null;
    }

    private boolean isWritable() {
        return currentSnapshot().connection() == ConnectionState.READY;
    }

    /** 行级「同步最后一条」：载荷取当前快照里的第一条录音；没有录音时显式拒绝，不发空指令。 */
    private void transferNewestRecord() {
        List<RecordFileView> files = currentSnapshot().recordFiles();
        if (files.isEmpty()) {
            events.postValue(
                    new DeviceSettingsEvent.ActionUnsupported(
                            DeviceSettingRow.ActionKind.RECORD_TRANSFER));
            return;
        }
        run(new DeviceAction.TransferRecord(files.get(0).fileId(), true));
    }

    /**
     * 写入落地：成功保留本次值（设备不回读时界面仍有确定呈现），失败丢弃本次值。
     *
     * <p>守卫：只认领“本次写入序号 且 槽仍在途（SENDING/PROCESSING）”的结果，迟到/乱序、
     * 掉线清空、被新写入替换的旧结果一律丢弃（同值旧回调也不会被误认领）。外部事件在锁外投递。</p>
     */
    private void onWriteResult(@NonNull String capabilityId, @NonNull ControlValue value,
                               long seq, @NonNull DeviceWriteResult result) {
        DeviceFailure failureToPost = null;
        synchronized (this) {
            if (!isActiveSeq(capabilityId, seq)) {
                return;
            }
            DeviceSettingsUiState.WriteSlot current = writes.get(capabilityId);
            if (current == null || !current.state().inFlight()) {
                return;
            }
            activeSeq.remove(capabilityId);
            DeviceSettingsUiState.WriteSlot slot = switch (result) {
                case DeviceWriteResult.Ok ignored -> new DeviceSettingsUiState.WriteSlot(
                        WriteState.CONFIRMED, Optional.of(value));
                case DeviceWriteResult.Failed failed -> new DeviceSettingsUiState.WriteSlot(
                        WriteState.FAILED, Optional.empty());
            };
            writes.put(capabilityId, slot);
            if (result instanceof DeviceWriteResult.Failed failed) {
                failureToPost = failed.failure();
            }
        }
        if (failureToPost != null) {
            events.postValue(new DeviceSettingsEvent.Failure(failureToPost));
        }
        publish();
    }

    private void onActionResult(@NonNull DeviceWriteResult result) {
        switch (result) {
            case DeviceWriteResult.Ok ignored -> {
            }
            case DeviceWriteResult.Failed failed ->
                    events.postValue(new DeviceSettingsEvent.Failure(failed.failure()));
        }
    }

    /** 该能力的当前在途写入是否就是 seq 这一次。 */
    private boolean isActiveSeq(@NonNull String capabilityId, long seq) {
        Long active = activeSeq.get(capabilityId);
        return active != null && active == seq;
    }

    private synchronized Map<String, DeviceSettingsUiState.WriteSlot> currentWrites() {
        return Map.copyOf(writes);
    }

    private synchronized DeviceSnapshot currentSnapshot() {
        return snapshot;
    }

    private void onDeviceInfo(@NonNull Optional<DeviceInfoSnapshot> maybeNext) {
        DeviceInfoSnapshot nextInfo = maybeNext.orElse(null);
        DeviceSnapshot next = nextInfo != null ? nextInfo.toDeviceSnapshot() : DeviceSnapshot.idle();
        synchronized (this) {
            boolean switched = activeInfo != null && nextInfo != null
                    && !activeInfo.id().equals(nextInfo.id());
            activeInfo = nextInfo;
            snapshot = next;
            if (next.connection() != ConnectionState.READY || switched) {
                writes.clear();
                activeSeq.clear();
                listDataRequested = false;
            }
        }
        publish();
    }

    private void publish() {
        DeviceSnapshot current = currentSnapshot();
        Optional<DeviceProfileView> profile = current.modelId() == null
                ? Optional.empty()
                : catalog.model(current.modelId());
        uiState.postValue(mapper.map(group, profile, current, currentWrites()));
        requestListData(profile, current);
    }

    /**
     * 列表类组件进页按需刷新：经 {@link SyncDeviceInfo} 交由该设备对应的策略执行。
     */
    private void requestListData(@NonNull Optional<DeviceProfileView> profile,
                                 @NonNull DeviceSnapshot current) {
        synchronized (this) {
            if (profile.isEmpty() || current.connection() != ConnectionState.READY) {
                listDataRequested = false;
                return;
            }
            if (listDataRequested) {
                return;
            }
            listDataRequested = true;
        }
        switch (group) {
            case DUAL_CONNECTION -> {
                if (profile.get().supports(DeviceCapabilityIds.DUAL_CONNECTION_DEVICES)) {
                    syncDeviceInfo.execute(RefreshScope.DUAL_CONNECTION);
                }
            }
            case RECORD -> {
                if (profile.get().supports(DeviceCapabilityIds.RECORD_LIST)) {
                    syncDeviceInfo.execute(RefreshScope.RECORD_LIST);
                }
            }
            case MUSIC, CONTROL, FUNCTION, ABOUT -> {
            }
        }
    }

    @Override
    protected void onCleared() {
        if (subscription != null) {
            subscription.unsubscribe();
            subscription = null;
        }
        super.onCleared();
    }
}
