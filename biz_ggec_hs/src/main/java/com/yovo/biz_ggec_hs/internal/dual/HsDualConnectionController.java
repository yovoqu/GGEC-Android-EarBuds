package com.yovo.biz_ggec_hs.internal.dual;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.api.HsDualConnectionApi;

import java.util.Objects;
import java.util.Optional;

/**
 * 双连接子模块控制器：实现 {@link HsDualConnectionApi}，编排查询、控制与操作后自动回读闭环。
 *
 * <p>通过窄接口 {@link Host} 与会话解耦，不直接依赖蓝牙链路或线程细节，可独立单测。</p>
 */
public final class HsDualConnectionController implements HsDualConnectionApi {

    /** 会话向双连接子模块提供的最小宿主能力。 */
    public interface Host {
        void writeDualEnabled(boolean enabled, @NonNull HsControl.Callback callback);

        void performDualAction(@NonNull HsControl.Action action, @NonNull HsControl.Callback callback);
    }

    private static final HsControl.Callback NOOP_CALLBACK = result -> {
    };

    private final HsDualConnectionStore store;
    private final Host host;

    public HsDualConnectionController(@NonNull HsDualConnectionStore store, @NonNull Host host) {
        this.store = Objects.requireNonNull(store, "store");
        this.host = Objects.requireNonNull(host, "host");
    }

    @NonNull
    @Override
    public Optional<HsControl.Dual> current() {
        return store.current();
    }

    @Override
    public void refresh(@NonNull HsControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        host.performDualAction(new HsControl.Action.ReadPairedDevices(), callback);
    }

    @Override
    public void setEnabled(boolean enabled, @NonNull HsControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        host.writeDualEnabled(enabled, callback);
    }

    @Override
    public void connectDevice(@NonNull String address, @NonNull HsControl.Callback callback) {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(callback, "callback");
        performAndRefresh(new HsControl.Action.ConnectPairedDevice(address), callback);
    }

    @Override
    public void disconnectDevice(@NonNull String address, @NonNull HsControl.Callback callback) {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(callback, "callback");
        performAndRefresh(new HsControl.Action.DisconnectPairedDevice(address), callback);
    }

    @Override
    public void setPriorityDevice(@NonNull String address, @NonNull HsControl.Callback callback) {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(callback, "callback");
        performAndRefresh(new HsControl.Action.SetPriorityPairedDevice(address), callback);
    }

    @Override
    public void forgetDevice(@NonNull String address, @NonNull HsControl.Callback callback) {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(callback, "callback");
        performAndRefresh(new HsControl.Action.ForgetPairedDevice(address), callback);
    }

    /** 连接获取设备信息后触发一次静默同步；失败不打断主连接。 */
    public void syncSilently() {
        host.performDualAction(new HsControl.Action.ReadPairedDevices(), NOOP_CALLBACK);
    }

    private void performAndRefresh(@NonNull HsControl.Action action,
                                   @NonNull HsControl.Callback callback) {
        host.performDualAction(action, new HsControl.Callback() {
            @Override
            public void onStarted() {
                callback.onStarted();
            }

            @Override
            public void onResult(HsControl.Outcome<Void> result) {
                callback.onResult(result);
                if (result instanceof HsControl.Outcome.Ok<?>) {
                    syncSilently();
                }
            }
        });
    }
}
