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
 * 交给 {@link RunDeviceAction}，并显式维护 {@link FindDevicePhase} 响铃状态。
 */
public final class FindDeviceViewModel extends ViewModel {

    private final ObserveActiveDevice observeActive;
    private final RunDeviceAction runAction;

    private final MutableLiveData<FindDeviceUiState> state =
            new MutableLiveData<>(FindDeviceUiState.idle());
    private final OneShotLiveData<DeviceFailure> failures = new OneShotLiveData<>();

    private final Object lock = new Object();
    @Nullable
    private DeviceInfoSnapshot snapshot;
    @Nullable
    private FindDevicePhase.RingSide ringingSide;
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
            synchronized (lock) {
                snapshot = resolved;
                if (resolved == null || !resolved.isLive()) {
                    ringingSide = null;
                }
            }
            publishCurrent();
        });
    }

    public void ringLeft() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.LEFT), FindDevicePhase.RingSide.LEFT);
    }

    public void ringRight() {
        run(new DeviceAction.FindEar(DeviceAction.FindEar.Side.RIGHT), FindDevicePhase.RingSide.RIGHT);
    }

    public void stop() {
        run(new DeviceAction.StopFindAlert(), null);
    }

    private void run(@NonNull DeviceAction action, @Nullable FindDevicePhase.RingSide targetSide) {
        DeviceInfoSnapshot current;
        synchronized (lock) {
            current = snapshot;
        }
        if (current == null || !current.isLive()) {
            return;
        }
        runAction.execute(action, result -> {
            if (result instanceof DeviceWriteResult.Failed failed) {
                failures.postValue(failed.failure());
                return;
            }
            synchronized (lock) {
                if (snapshot != null && snapshot.isLive()) {
                    ringingSide = targetSide;
                }
            }
            publishCurrent();
        });
    }

    private void publishCurrent() {
        DeviceInfoSnapshot current;
        FindDevicePhase.RingSide side;
        synchronized (lock) {
            current = snapshot;
            side = ringingSide;
        }
        if (current == null || !current.isLive()) {
            String name = current == null ? "" : current.displayName();
            state.postValue(new FindDeviceUiState(name, new FindDevicePhase.Disconnected()));
            return;
        }
        FindDevicePhase phase = side != null
                ? new FindDevicePhase.Ringing(side)
                : new FindDevicePhase.Idle();
        state.postValue(new FindDeviceUiState(current.displayName(), phase));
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
