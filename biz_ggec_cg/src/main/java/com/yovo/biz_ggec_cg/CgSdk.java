package com.yovo.biz_ggec_cg;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgAudio;
import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.api.CgScan;
import com.yovo.biz_ggec_cg.internal.center.CgGraph;

import java.util.List;

/** CG01 single entry point: scan, connect, read capabilities, write capabilities. */
public final class CgSdk {

    private final CgGraph graph;

    private CgSdk(@NonNull CgGraph graph) {
        this.graph = graph;
    }

    @NonNull
    public static CgSdk open(@NonNull Context context) {
        return new CgSdk(CgGraph.open(context));
    }

    public void startScan(@NonNull CgScan.Listener listener) {
        graph.nearby().start(listener);
    }

    public void stopScan() {
        graph.nearby().stop();
    }

    public boolean scanning() {
        return graph.nearby().isScanning();
    }

    public void connect(@NonNull String bleAddress, @NonNull String classicAddress) {
        graph.session().connect(bleAddress, classicAddress);
    }

    public void disconnect() {
        graph.session().disconnect();
    }

    @NonNull
    public CgControl.State connection() {
        return graph.session().snapshot().connection();
    }

    @NonNull
    public CgDevice.Snapshot snapshot() {
        return graph.session().snapshot();
    }

    public void watch(@NonNull CgControl.Listener listener) {
        graph.session().observe(listener);
    }

    public void unwatch(@NonNull CgControl.Listener listener) {
        graph.session().removeObserver(listener);
    }

    public void watchAudio(@NonNull CgAudio.Listener listener) {
        graph.session().observeAudio(listener);
    }

    public void unwatchAudio(@NonNull CgAudio.Listener listener) {
        graph.session().removeAudio(listener);
    }

    @NonNull
    public List<CgDevice.Product> products() {
        return graph.catalog().models();
    }

    @NonNull
    public CgDevice.Feature feature(@NonNull String modelId, @NonNull CgDevice.Capability capability) {
        return graph.catalog().feature(modelId, capability);
    }

    public void read(@NonNull CgDevice.Capability capability, @NonNull CgControl.CommandCallback callback) {
        graph.session().read(capability, callback);
    }

    public void write(@NonNull CgDevice.Capability capability, @NonNull CgControl.Value value,
                      @NonNull CgControl.CommandCallback callback) {
        graph.session().write(capability, value, callback);
    }

    public void close() {
        graph.close();
    }
}
