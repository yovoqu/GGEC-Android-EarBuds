package com.ggec.iot.ui.device.find;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.usecase.ObserveActiveDevice;
import com.ggec.iot.domain.device.usecase.RunDeviceAction;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.Objects;

/**
 * 查找设备页状态机：单一订阅 {@link ObserveActiveDevice}，把「左耳响铃 / 右耳响铃 / 停止响铃」
 * 交给 {@link RunDeviceAction}。
 */
public final class FindDeviceViewModel extends ViewModel {

    private final ObserveActiveDevice observeActive;
    private final RunDeviceAction runAction;

    private final MutableLiveData<FindDeviceUiState> state =
            new MutableLiveData<>(FindDeviceUiState.idle());
    private final OneShotLiveData<DeviceFailure> failures = new OneShotLiveData<>();

    @Nullable
    private volatile DeviceInfoSnapshot snapshot;
    @Nullable
    private Subscription subscription;

    public FindDeviceViewModel(@NonNull ObserveActiveDevice observeActive,
                               @NonNull RunDeviceAction runAction) {
        this.observeActive = Objects.requireNonNull(observeActive, "observeActive");
        this.runAction = Objects.requireNonNull(runAction, "runAction");
    }

    @NonNull
    public LiveData<FindDeviceUiState> state() {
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
        subscription = observeActive.execute(next -> {
            DeviceInfoSnapshot resolved = next.orElse(null);
            snapshot = resolved;
            publish(resolved);
        });
    }

    public void ringLeft() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.LEFT));
    }

    public void ringRight() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.RIGHT));
    }

    public void stop() {
        run(new DeviceAction.StopFindAlert());
    }

    private void run(@NonNull DeviceAction action) {
        DeviceInfoSnapshot current = snapshot;
        if (current == null || !current.isLive()) {
            return;
        }
        runAction.execute(action, result -> {
            if (result instanceof DeviceWriteResult.Failed failed) {
                failures.postValue(failed.failure());
            }
        });
    }

    private void publish(@Nullable DeviceInfoSnapshot current) {
        if (current == null) {
            state.postValue(FindDeviceUiState.idle());
            return;
        }
        state.postValue(new FindDeviceUiState(current.displayName(), current.isLive()));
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
