package com.yovo.biz_ggec_wy.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * WY 系列蓝牙耳机（WY01）标准 {@link DeviceSkill} 实现：
 * <ul>
 *   <li>封装设备简介与标准化只读查询接口：电量查询（{@value #OP_GET_BATTERY}）与设备信息查询（{@value #OP_GET_DEVICE_INFO}）；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛与单次回调，并对 JSON 参数做严格校验；</li>
 *   <li>底层经典蓝牙/BLE 协议与快照逻辑完全收敛在 {@code biz_ggec_wy} 内。</li>
 * </ul>
 */
public final class WyDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-wy-earbuds";
    public static final String OP_GET_BATTERY = "wy_get_battery";
    public static final String OP_GET_DEVICE_INFO = "wy_get_device_info";

    public interface Backend {
        @NonNull
        WyControl.State connectionState();

        @NonNull
        WyControl.Peer peer();

        @NonNull
        WyDevice.Snapshot snapshot();
    }

    private static final List<DeviceSkillOperation> OPERATIONS = List.of(
            DeviceSkillOperation.get(
                    OP_GET_BATTERY,
                    "查询 WY 耳机电量",
                    "Get left earbud, right earbud, and charging case battery levels and charging status of the connected WY earbuds.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA),
            DeviceSkillOperation.get(
                    OP_GET_DEVICE_INFO,
                    "查询 WY 耳机设备信息",
                    "Get model, firmware version, hardware version, connection state, and battery levels of the connected WY earbuds.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA)
    );

    private final Backend backend;
    private final DeviceSkillExecutionGuard executionGuard;

    public WyDeviceSkill(@NonNull Backend backend) {
        this(backend, DeviceSkillExecutionGuard.shared());
    }

    public WyDeviceSkill(
            @NonNull Backend backend,
            @NonNull DeviceSkillExecutionGuard executionGuard) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.executionGuard = Objects.requireNonNull(executionGuard, "executionGuard");
    }

    @NonNull
    @Override
    public DeviceSkillDescriptor describe() {
        String modelId = resolveModelId();
        String displayName = resolveDisplayName(modelId);
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "audio_earbuds",
                displayName,
                modelId,
                modelId + " 智能蓝牙语音耳机，支持实时语音交互、左/右耳及充电仓电量查询与版本信息读取。",
                List.of(
                        "查询左耳、右耳与充电仓电量及充电状态",
                        "查询耳机固件与硬件版本信息"
                ),
                List.of(
                        "用户询问电量或设备版本信息时直接调用 " + OP_GET_BATTERY + " 或 " + OP_GET_DEVICE_INFO + "，不要猜测未上报的数据。"
                ),
                OPERATIONS);
    }

    @Override
    public boolean isAvailable() {
        return backend.connectionState() == WyControl.State.READY;
    }

    @Override
    public void execute(
            @NonNull String operationName,
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        Objects.requireNonNull(operationName, "operationName");
        Objects.requireNonNull(callback, "callback");
        long timeoutMs = DeviceSkillExecutionGuard.resolveTimeoutMs(
                OPERATIONS, operationName, DeviceSkillExecutionGuard.DEFAULT_TIMEOUT_MS);
        executionGuard.run(operationName, timeoutMs, callback, guarded -> {
            if (!isAvailable()) {
                guarded.accept(DeviceSkillResult.error(
                        "DEVICE_NOT_CONNECTED", "WY earbuds are not connected or ready."));
                return;
            }
            switch (operationName) {
                case OP_GET_BATTERY -> executeGetBattery(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(
                        "UNSUPPORTED_OPERATION", "Unsupported WY earbuds operation: " + operationName));
            }
        });
    }

    private void executeGetBattery(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_BATTERY, argumentsJson, callback)) {
            return;
        }
        WyDevice.Snapshot snap = backend.snapshot();
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("model", resolveModelId());
            root.put("battery", encodeBattery(snap.battery()));
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize WY battery"));
        }
    }

    private void executeGetDeviceInfo(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_DEVICE_INFO, argumentsJson, callback)) {
            return;
        }
        String modelId = resolveModelId();
        WyDevice.Snapshot snap = backend.snapshot();
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("deviceType", "wy_earbuds");
            root.put("model", modelId);
            root.put("displayName", resolveDisplayName(modelId));
            root.put("connected", isAvailable());
            root.put("firmware", snap.deviceInfo() != null ? snap.deviceInfo().firmware() : "");
            root.put("hardwareVersion", snap.deviceInfo() != null ? snap.deviceInfo().hardwareVersion() : "");
            root.put("battery", encodeBattery(snap.battery()));
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize WY device info"));
        }
    }

    private static boolean validateEmptyArguments(
            @NonNull String operationName,
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return true;
        }
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            if (obj.length() > 0) {
                callback.accept(DeviceSkillResult.error(
                        "INVALID_ARGUMENTS",
                        "Operation '" + operationName + "' does not accept arguments."));
                return false;
            }
            return true;
        } catch (JSONException ex) {
            String message = ex.getMessage();
            callback.accept(DeviceSkillResult.error(
                    "INVALID_ARGUMENTS",
                    "Malformed JSON arguments: "
                            + ((message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message)));
            return false;
        }
    }

    @NonNull
    private JSONObject encodeBattery(@Nullable WyDevice.Battery battery) throws JSONException {
        JSONObject b = new JSONObject();
        if (battery == null) {
            b.put("leftPercent", JSONObject.NULL);
            b.put("rightPercent", JSONObject.NULL);
            b.put("casePercent", JSONObject.NULL);
            b.put("caseCharging", JSONObject.NULL);
            return b;
        }
        b.put("leftPercent", battery.leftLevel() >= 0 ? battery.leftLevel() : JSONObject.NULL);
        b.put("rightPercent", battery.rightLevel() >= 0 ? battery.rightLevel() : JSONObject.NULL);
        b.put("casePercent", battery.caseLevel() >= 0 ? battery.caseLevel() : JSONObject.NULL);
        b.put("caseCharging", battery.caseCharging());
        return b;
    }

    @NonNull
    private String resolveModelId() {
        WyControl.Peer peer = backend.peer();
        if (peer != null && peer.modelId() != null && !peer.modelId().isBlank()) {
            return peer.modelId().trim();
        }
        return "WY01";
    }

    @NonNull
    private String resolveDisplayName(@NonNull String modelId) {
        WyControl.Peer peer = backend.peer();
        if (peer != null && peer.radios() != null) {
            String classic = peer.radios().classicName();
            if (classic != null && !classic.isBlank()) {
                return classic.trim();
            }
            String ble = peer.radios().bleName();
            if (ble != null && !ble.isBlank()) {
                return ble.trim();
            }
        }
        return modelId + " 智能耳机";
    }
}
