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
import com.ggec.iot.domain.device.model.DeviceFailure;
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
 * 设备首页 ViewModel：单一订阅 {@link ObserveDeviceRoster}，结合连接尝试代际把台账快照映射为
 * 显式 {@link DeviceHomePhase}，确保回连中、同步中、失败可重试均有清晰可感知状态。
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

    private final Object stateLock = new Object();
    private volatile DeviceRosterView roster = DeviceRosterView.empty();
    @Nullable
    private DeviceHomeUiMapper.FailedAttempt failedAttempt;
    private long connectEpoch;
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

    /** 切换或回连台账中的某台设备。 */
    public void select(@NonNull String key) {
        DeviceInfoSnapshot target = findByKey(key);
        if (target == null) {
            events.postValue(new DeviceHomeEvent.DeviceMissing());
            return;
        }
        long epoch;
        synchronized (stateLock) {
            failedAttempt = null;
            epoch = ++connectEpoch;
        }
        publishCurrent();
        openDevice.execute(target.record().toTarget(), settlement -> onConnectSettled(epoch, key, settlement));
    }

    /** 取消正在进行的连接或回连尝试。 */
    public void cancelConnect() {
        synchronized (stateLock) {
            failedAttempt = null;
            connectEpoch++;
        }
        closeDevice.execute();
        publishCurrent();
    }

    public void disconnectActive() {
        synchronized (stateLock) {
            failedAttempt = null;
            connectEpoch++;
        }
        closeDevice.execute();
    }

    public void forget(@NonNull String key) {
        DeviceInfoSnapshot target = findByKey(key);
        if (target == null) {
            events.postValue(new DeviceHomeEvent.DeviceMissing());
            return;
        }
        synchronized (stateLock) {
            if (failedAttempt != null && failedAttempt.targetKey().equals(key)) {
                failedAttempt = null;
            }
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

    private void onConnectSettled(long epoch,
                                  @NonNull String key,
                                  @NonNull ConnectSettlement settlement) {
        synchronized (stateLock) {
            if (epoch != connectEpoch) {
                return;
            }
            if (settlement instanceof ConnectSettlement.Ready) {
                failedAttempt = null;
            } else if (settlement instanceof ConnectSettlement.Failed failed) {
                if (failed.failure() == DeviceFailure.REJECTED) {
                    failedAttempt = null;
                    return;
                }
                failedAttempt = new DeviceHomeUiMapper.FailedAttempt(key, failed.failure());
            }
        }
        publishCurrent();
        if (settlement instanceof ConnectSettlement.Ready) {
            events.postValue(new DeviceHomeEvent.OpenSucceeded());
        } else if (settlement instanceof ConnectSettlement.Failed failed) {
            events.postValue(new DeviceHomeEvent.OpenFailed(failed.failure()));
        }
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
        synchronized (stateLock) {
            roster = next;
            if (next.active().filter(d -> d.isLive() || d.isConnecting()).isPresent()) {
                failedAttempt = null;
            }
        }
        publishCurrent();
    }

    private void publishCurrent() {
        DeviceRosterView snapshot;
        DeviceHomeUiMapper.FailedAttempt failed;
        synchronized (stateLock) {
            snapshot = roster;
            failed = failedAttempt;
        }
        List<DeviceEntry> entries = snapshot.active()
                .filter(DeviceInfoSnapshot::isLive)
                .map(active -> listEntries.execute(active.id()))
                .orElseGet(List::of);
        uiState.postValue(mapper.map(snapshot, entries, failed));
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
