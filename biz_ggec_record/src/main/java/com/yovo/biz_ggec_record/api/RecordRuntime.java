package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.lib_device_skill.DeviceSkill;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 一次 Record 运行时：附近扫描、音视频会话与规范化设备控制共用同一条 BLE 客户端。
 */
public final class RecordRuntime {

    private final YoRecordNearby nearby;
    private final YoRecordClient client;
    private final DeviceSkill deviceSkill;

    public RecordRuntime(
            @NonNull YoRecordNearby nearby,
            @NonNull YoRecordClient client,
            @NonNull DeviceSkill deviceSkill) {
        this.nearby = Objects.requireNonNull(nearby, "nearby");
        this.client = Objects.requireNonNull(client, "client");
        this.deviceSkill = Objects.requireNonNull(deviceSkill, "deviceSkill");
    }

    @NonNull
    public DeviceSkill deviceSkill() {
        return deviceSkill;
    }

    @NonNull
    public YoRecordNearby nearby() {
        return nearby;
    }

    @NonNull
    public YoRecordClient client() {
        return client;
    }

    @NonNull
    public List<RecordDevice.Product> products() {
        return RecordProductCatalog.deviceProducts();
    }

    @NonNull
    public Optional<RecordDevice.Feature> feature(@NonNull String modelId,
                                                  @NonNull RecordDevice.Capability capability) {
        return RecordProductCatalog.feature(modelId, capability);
    }

    @NonNull
    public RecordControl.State connection() {
        return client.connection();
    }

    @NonNull
    public RecordDevice.Snapshot snapshot() {
        return client.snapshot();
    }

    public void watch(@NonNull RecordControl.Listener listener) {
        client.watch(listener);
    }

    public void unwatch(@NonNull RecordControl.Listener listener) {
        client.unwatch(listener);
    }

    public void watchEvents(@NonNull RecordControl.EventListener listener) {
        client.watchEvents(listener);
    }

    public void unwatchEvents(@NonNull RecordControl.EventListener listener) {
        client.unwatchEvents(listener);
    }

    public void fetchDeviceInfo(@NonNull RecordControl.Callback callback) {
        client.fetchDeviceInfo(callback);
    }

    public void fetchRecordStatus(@NonNull RecordControl.Callback callback) {
        client.fetchRecordStatus(callback);
    }

    public void fetchAvStatus(@NonNull RecordControl.Callback callback) {
        client.fetchAvStatus(callback);
    }

    public void fetchWifiStatus(@NonNull RecordControl.Callback callback) {
        client.fetchWifiStatus(callback);
    }

    public void write(@NonNull RecordDevice.Capability capability,
                      @NonNull RecordControl.Value value,
                      @NonNull RecordControl.Callback callback) {
        client.write(capability, value, callback);
    }

    public void perform(@NonNull RecordControl.Action action,
                        @NonNull RecordControl.Callback callback) {
        client.perform(action, callback);
    }

    public void close() {
        nearby.stop();
        client.close();
    }
}
