package com.yovo.biz_ggec_hs;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.api.HsDualConnectionApi;
import com.yovo.biz_ggec_hs.api.HsRecordApi;
import com.yovo.biz_ggec_hs.api.HsScan;
import com.yovo.biz_ggec_hs.internal.center.HsGraph;
import com.yovo.biz_ggec_hs.internal.skill.HsDeviceSkill;
import com.yovo.lib_device_skill.DeviceSkill;

import java.util.List;
import java.util.Optional;

/**
 * HS 的唯一入口。扫描、连接、读设备信息和按能力写入都从这里进。
 */
public final class YoHsSdk {

    private final HsGraph graph;
    private final HsDeviceSkill deviceSkill;

    private YoHsSdk(@NonNull HsGraph graph) {
        this.graph = graph;
        this.deviceSkill = new HsDeviceSkill(new HsDeviceSkill.Backend() {
            @NonNull
            @Override
            public HsControl.State connectionState() {
                return graph.link().connectionState();
            }

            @NonNull
            @Override
            public HsControl.Peer peer() {
                return graph.link().peer();
            }

            @NonNull
            @Override
            public HsDevice.Snapshot snapshot() {
                return graph.link().snapshot();
            }

            @NonNull
            @Override
            public List<HsDevice.Product> products() {
                return graph.catalog().models();
            }

            @NonNull
            @Override
            public HsControl.Outcome<HsControl.Value> read(@NonNull HsDevice.Capability capability) {
                return graph.link().read(capability);
            }

            @Override
            public void write(
                    @NonNull HsDevice.Capability capability,
                    @NonNull HsControl.Value value,
                    @NonNull HsControl.Callback callback) {
                graph.link().write(capability, value, callback);
            }
        });
    }

    @NonNull
    public DeviceSkill deviceSkill() {
        return deviceSkill;
    }

    @NonNull
    public static YoHsSdk open(@NonNull Context context) {
        return new YoHsSdk(HsGraph.open(context));
    }

    public boolean scanning() {
        return graph.scan().isScanning();
    }

    @NonNull
    public HsControl.State connection() {
        return graph.link().connectionState();
    }

    public void close() {
        graph.close();
    }

    @NonNull
    public List<HsDevice.Product> products() {
        return graph.catalog().models();
    }

    @NonNull
    public Optional<HsDevice.Product> product(@NonNull String modelId) {
        return graph.catalog().model(modelId);
    }

    /** 返回 Biz 封装的对外展示型号名（例如 {@code HS02} → {@code AIClip 1}）。 */
    @NonNull
    public String modelDisplayName(@NonNull String modelId) {
        return graph.catalog().displayName(modelId);
    }

    @NonNull
    public HsDevice.Feature feature(@NonNull String modelId, @NonNull HsDevice.Capability capability) {
        return graph.catalog().feature(modelId, capability);
    }

    public void startScan(@NonNull HsScan.Listener listener) {
        graph.scan().start(listener);
    }

    public void stopScan() {
        graph.scan().stop();
    }

    public void filter(@NonNull HsScan.Rule rule) {
        graph.scan().setFilterRule(rule);
    }

    @NonNull
    public HsScan.View scanView() {
        return graph.scan().view();
    }

    @NonNull
    public HsScan.Health scanHealth() {
        return graph.scan().health();
    }

    /**
     * 先确认 {@code radios.classicAddress()} 的经典音频链路，没有就先连经典，再对
     * {@code radios.bleAddress()} 开 GATT。两边地址都来自扫描结果，这里不重算。
     */
    public void connect(@NonNull String modelId, @NonNull HsDevice.Radios radios) {
        graph.link().connect(modelId, radios);
    }

    @NonNull
    public HsControl.Peer peer() {
        return graph.link().peer();
    }

    @NonNull
    public HsDualConnectionApi dualConnection() {
        return graph.dualConnection();
    }

    @NonNull
    public List<HsControl.Recording> recordings() {
        return graph.link().recordings();
    }

    public void disconnect() {
        graph.link().disconnect();
    }

    public void watch(@NonNull HsControl.Listener listener) {
        graph.link().observe(listener);
    }

    public void unwatch(@NonNull HsControl.Listener listener) {
        graph.link().removeObserver(listener);
    }

    /**
     * 专职订阅设备主动上报事件。
     */
    public void watchEvents(@NonNull HsControl.EventListener listener) {
        graph.link().observeEvents(listener);
    }

    public void unwatchEvents(@NonNull HsControl.EventListener listener) {
        graph.link().removeEvents(listener);
    }

    @NonNull
    public HsDevice.Snapshot snapshot() {
        return graph.link().snapshot();
    }

    @NonNull
    public HsControl.Outcome<HsControl.Value> read(@NonNull HsDevice.Capability capability) {
        return graph.link().read(capability);
    }

    public void write(@NonNull HsDevice.Capability capability, @NonNull HsControl.Value value,
                      @NonNull HsControl.Callback callback) {
        graph.link().write(capability, value, callback);
    }

    public void perform(@NonNull HsControl.Action action, @NonNull HsControl.Callback callback) {
        graph.link().perform(action, callback);
    }

    /**
     * 显式拉取设备基础状态与信息（首页聚合状态、LDAC、耳机颜色等）。
     * 由上层设备信息管理中心在连接就绪后按设备策略编排调用。
     */
    public void fetchDeviceInfo(@NonNull HsControl.Callback callback) {
        graph.link().fetchDeviceInfo(callback);
    }

    /**
     * 显式拉取双连接开关及已配对设备列表。
     */
    public void fetchDualConnection(@NonNull HsControl.Callback callback) {
        graph.link().fetchDualConnection(callback);
    }

    /**
     * 显式拉取设备端录音文件列表。
     */
    public void fetchRecordList(@NonNull HsControl.Callback callback) {
        graph.link().fetchRecordList(callback);
    }

    @NonNull
    public HsRecordApi record() {
        return graph.record();
    }
}
