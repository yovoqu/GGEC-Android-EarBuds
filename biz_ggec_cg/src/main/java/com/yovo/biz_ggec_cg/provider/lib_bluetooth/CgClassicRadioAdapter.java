package com.yovo.biz_ggec_cg.provider.lib_bluetooth;

import android.content.Context;

import com.yovo.biz_ggec_cg.internal.center.port.CgClassicRadio;
import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.YoCbtClient;
import com.yovo.lib_bluetooth.model.classic.CbtDeviceId;
import com.yovo.lib_bluetooth.model.classic.CbtFailure;
import com.yovo.lib_bluetooth.model.classic.CbtLinkReadiness;
import com.yovo.lib_bluetooth.model.classic.CbtLinkSessionConfig;
import com.yovo.lib_bluetooth.model.classic.CbtLinkSessionHandle;
import com.yovo.lib_bluetooth.model.classic.CbtLinkSessionObserver;

/**
 * Classic (A2DP/SPP) radio readiness binding. Only reports link readiness; audio routing stays in
 * the system. Kept minimal for the CG01 custom-channel (BF) slice.
 */
public final class CgClassicRadioAdapter implements CgClassicRadio {

    private final YoCbtClient client;
    private CbtLinkSessionHandle handle;
    private volatile boolean ready;

    private CgClassicRadioAdapter(YoCbtClient client) {
        this.client = client;
    }

    public static CgClassicRadioAdapter open(Context context) {
        return new CgClassicRadioAdapter(YoBluetoothSDK.classic(context));
    }

    @Override
    public void open(String classicAddress) {
        if (classicAddress == null || classicAddress.isEmpty()) {
            return;
        }
        handle = client.openLinkSession(CbtDeviceId.fromAddress(classicAddress),
                CbtLinkSessionConfig.defaults(), new CbtLinkSessionObserver() {
                    @Override
                    public void onReadinessChanged(CbtDeviceId deviceId, CbtLinkReadiness readiness) {
                        ready = readiness.isReady();
                    }

                    @Override
                    public void onLinkFailed(CbtDeviceId deviceId, CbtFailure failure) {
                        ready = false;
                    }
                });
    }

    @Override
    public void close() {
        if (handle != null) {
            handle.cancel();
            handle = null;
        }
        ready = false;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    public void release() {
        close();
        client.release();
    }
}
