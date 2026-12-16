package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.usecase.CloseDevice;
import com.ggec.iot.domain.device.usecase.ForgetDevice;
import com.ggec.iot.domain.device.usecase.ListDeviceEntries;
import com.ggec.iot.domain.device.usecase.ObserveDeviceRoster;
import com.ggec.iot.domain.device.usecase.OpenDevice;
import com.ggec.iot.domain.device.usecase.RunDeviceAction;
import com.ggec.iot.domain.device.usecase.SyncDeviceInfo;
import com.ggec.iot.domain.device.usecase.WriteDeviceControl;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.List;
import java.util.Objects;

/**
 * 设备首页 ViewModel：单一订阅 {@link ObserveDeviceRoster}，完全由每台设备的
 * {@code DeviceInfoCenter} 实时快照驱动 UI 渲染，彻底消除双订阅与冗余本地状态。
 */
public final class DeviceHomeViewModel extends ViewModel {

    private final ObserveDeviceRoster observeRoster;
    private final ListDeviceEntries listEntries;
    private final OpenDevice openDevice;
    private final CloseDevice closeDevice;
    private final SyncDeviceInfo syncDeviceInfo;
    private final ForgetDevice forgetDevice;
    private final RunDeviceAction runAction;
    private final WriteDeviceControl writeControl;
    private final DeviceHomeUiMapper mapper;

    private final MutableLiveData<DeviceHomeUiState> uiState = new MutableLiveData<>();
    private final OneShotLiveData<DeviceHomeEvent> events = new OneShotLiveData<>();

    private volatile DeviceRosterView roster = DeviceRosterView.empty();
    @Nullable
    private Subscription rosterSubscription;

    public DeviceHomeViewModel(@NonNull ObserveDeviceRoster observeRoster,
                               @NonNull ListDeviceEntries listEntries,
                               @NonNull OpenDevice openDevice,
                               @NonNull CloseDevice closeDevice,
                               @NonNull SyncDeviceInfo syncDeviceInfo,
                               @NonNull ForgetDevice forgetDevice,
                               @NonNull RunDeviceAction runAction,
                               @NonNull WriteDeviceControl writeControl,
                               @NonNull DeviceHomeUiMapper mapper) {
        this.observeRoster = Objects.requireNonNull(observeRoster, "observeRoster");
        this.listEntries = Objects.requireNonNull(listEntries, "listEntries");
        this.openDevice = Objects.requireNonNull(openDevice, "openDevice");
        this.closeDevice = Objects.requireNonNull(closeDevice, "closeDevice");
        this.syncDeviceInfo = Objects.requireNonNull(syncDeviceInfo, "syncDeviceInfo");
        this.forgetDevice = Objects.requireNonNull(forgetDevice, "forgetDevice");
        this.runAction = Objects.requireNonNull(runAction, "runAction");
        this.writeControl = Objects.requireNonNull(writeControl, "writeControl");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @NonNull
    public LiveData<DeviceHomeUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<DeviceHomeEvent> events() {
        return events;
    }

    public void start() {
        if (rosterSubscription != null) {
            return;
        }
        rosterSubscription = observeRoster.execute(this::onRoster);
    }

    /** 切换/重连台账中的某台设备。 */
    public void select(@NonNull String key) {
        DeviceInfoSnapshot target = findByKey(key);
        if (target == null) {
            events.postValue(new DeviceHomeEvent.DeviceMissing());
            return;
        }
        openDevice.execute(target.record().toTarget(), settlement -> {
            if (settlement instanceof ConnectSettlement.Ready) {
                events.postValue(new DeviceHomeEvent.OpenSucceeded());
            } else if (settlement instanceof ConnectSettlement.Failed failed) {
                events.postValue(new DeviceHomeEvent.OpenFailed(failed.failure()));
            }
        });
    }

    public void disconnectActive() {
        closeDevice.execute();
    }

    public void forget(@NonNull String key) {
        DeviceInfoSnapshot target = findByKey(key);
        if (target == null) {
            events.postValue(new DeviceHomeEvent.DeviceMissing());
            return;
        }
        forgetDevice.execute(target.id());
    }

    public void syncState() {
        syncDeviceInfo.executeAll();
    }

    public void toggle(@NonNull String capabilityId, boolean enabled) {
        writeControl.execute(capabilityId, new ControlValue.Toggle(enabled), result -> {
            if (result instanceof DeviceWriteResult.Failed failed) {
                events.postValue(new DeviceHomeEvent.WriteFailed(failed.failure()));
            }
        });
    }

    public void refreshPairedDevices() {
        syncDeviceInfo.execute(RefreshScope.DUAL_CONNECTION);
    }

    public void connectPairedDevice(@NonNull String address) {
        runDualAction(new DeviceAction.ConnectPairedDevice(address));
    }

    public void disconnectPairedDevice(@NonNull String address) {
        runDualAction(new DeviceAction.DisconnectPairedDevice(address));
    }

    public void setPriorityPairedDevice(@NonNull String address) {
        runDualAction(new DeviceAction.SetPriorityPairedDevice(address));
    }

    public void forgetPairedDevice(@NonNull String address) {
        runDualAction(new DeviceAction.ForgetPairedDevice(address));
    }

    private void runDualAction(@NonNull DeviceAction action) {
        DeviceInfoSnapshot active = roster.active().orElse(null);
        if (active == null || !active.isLive()) {
            return;
        }
        runAction.execute(action, result -> {
            if (result instanceof DeviceWriteResult.Failed failed) {
                events.postValue(new DeviceHomeEvent.WriteFailed(failed.failure()));
            }
        });
    }

    private void onRoster(@NonNull DeviceRosterView next) {
        roster = next;
        List<DeviceEntry> entries = next.active()
                .filter(DeviceInfoSnapshot::isLive)
                .map(active -> listEntries.execute(active.id()))
                .orElseGet(List::of);
        uiState.postValue(mapper.map(next, entries));
    }

    @Nullable
    private DeviceInfoSnapshot findByKey(@NonNull String key) {
        for (DeviceInfoSnapshot device : roster.devices()) {
            if (device.id().key().equals(key)) {
                return device;
            }
        }
        return null;
    }

    @Override
    protected void onCleared() {
        if (rosterSubscription != null) {
            rosterSubscription.unsubscribe();
            rosterSubscription = null;
        }
        super.onCleared();
    }
}
