package com.ggec.iot.ui.device.wear;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.usecase.ObserveActiveDevice;
import com.ggec.iot.domain.device.usecase.WriteDeviceControl;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.Objects;
import java.util.Optional;

/**
 * 佩戴设置页状态机：单一订阅 {@link ObserveActiveDevice}，引入单调写序号防止断连/切设备后旧回执串台。
 */
public final class WearSettingsViewModel extends ViewModel {

    private final ObserveActiveDevice observeActive;
    private final WriteDeviceControl writeControl;
    private final DeviceCapabilityCatalog catalog;

    private final MutableLiveData<WearSettingsUiState> state =
            new MutableLiveData<>(WearSettingsUiState.idle());
    private final OneShotLiveData<DeviceFailure> failures = new OneShotLiveData<>();

    private final Object lock = new Object();
    @Nullable
    private DeviceInfoSnapshot snapshot;
    @Nullable
    private Subscription subscription;
    private boolean inFlight;
    private long writeSeq;
    private Optional<Boolean> pendingTarget = Optional.empty();

    public WearSettingsViewModel(@NonNull ObserveActiveDevice observeActive,
                                 @NonNull WriteDeviceControl writeControl,
                                 @NonNull DeviceCapabilityCatalog catalog) {
        this.observeActive = Objects.requireNonNull(observeActive, "observeActive");
        this.writeControl = Objects.requireNonNull(writeControl, "writeControl");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    @NonNull
    public LiveData<WearSettingsUiState> state() {
        return state;
    }

    @NonNull
    public LiveData<DeviceFailure> failures() {
        return failures;
    }

    public void start() {
        if (subscription != null) {
            return;
        }
        subscription = observeActive.execute(maybeNext -> {
            DeviceInfoSnapshot next = maybeNext.orElse(null);
            synchronized (lock) {
                boolean switched = snapshot != null && next != null && !snapshot.id().equals(next.id());
                snapshot = next;
                if (next == null || !next.isLive() || switched) {
                    writeSeq++;
                    pendingTarget = Optional.empty();
                    inFlight = false;
                }
            }
            publish();
        });
    }

    public void toggle(boolean enabled) {
        long seq;
        String capabilityId;
        synchronized (lock) {
            if (snapshot == null || !snapshot.isLive() || inFlight) {
                return;
            }
            inFlight = true;
            seq = ++writeSeq;
            pendingTarget = Optional.of(enabled);
            boolean isHall = catalog.model(snapshot.id().modelId())
                    .map(p -> p.supports(DeviceCapabilityIds.HALL_DETECTION))
                    .orElse(false);
            capabilityId = isHall ? DeviceCapabilityIds.HALL_DETECTION : DeviceCapabilityIds.WEAR_DETECT;
        }
        publish();
        writeControl.execute(capabilityId, new ControlValue.Toggle(enabled),
                result -> {
                    DeviceFailure failureToPost = null;
                    synchronized (lock) {
                        if (seq != writeSeq) {
                            return;
                        }
                        inFlight = false;
                        if (result instanceof DeviceWriteResult.Failed failed) {
                            pendingTarget = Optional.empty();
                            failureToPost = failed.failure();
                        }
                    }
                    if (failureToPost != null) {
                        failures.postValue(failureToPost);
                    }
                    publish();
                });
    }

    private void publish() {
        WearSettingsUiState next;
        synchronized (lock) {
            if (snapshot == null) {
                next = WearSettingsUiState.idle();
            } else {
                boolean ready = snapshot.isLive();
                boolean hallDetection = catalog.model(snapshot.id().modelId())
                        .map(p -> p.supports(DeviceCapabilityIds.HALL_DETECTION))
                        .orElse(false);
                String capId = hallDetection
                        ? DeviceCapabilityIds.HALL_DETECTION
                        : DeviceCapabilityIds.WEAR_DETECT;
                boolean reported = snapshot.state().value(capId)
                        .flatMap(WearSettingsViewModel::toggleValue)
                        .orElse(false);
                boolean checked = pendingTarget.orElse(reported);
                next = new WearSettingsUiState(ready, checked, ready && !inFlight, hallDetection);
            }
        }
        state.postValue(next);
    }

    @NonNull
    private static Optional<Boolean> toggleValue(@NonNull ControlValue value) {
        return value instanceof ControlValue.Toggle toggle
                ? Optional.of(toggle.enabled())
                : Optional.empty();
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
