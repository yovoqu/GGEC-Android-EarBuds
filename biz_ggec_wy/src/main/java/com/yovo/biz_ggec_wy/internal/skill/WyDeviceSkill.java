package com.yovo.biz_ggec_wy.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillError;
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
 *   <li>声明严格输入/输出 JSON Schema、紧凑约束提示、人类可读摘要与结构化错误码；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛与单次回调，并对 JSON 参数做严格校验；</li>
 *   <li>底层经典蓝牙/BLE 协议与快照逻辑完全收敛在 {@code biz_ggec_wy} 内。</li>
 * </ul>
 */
public final class WyDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-wy-earbuds";
    public static final String OP_GET_BATTERY = "wy_get_battery";
    public static final String OP_GET_DEVICE_INFO = "wy_get_device_info";

    private static final String GET_BATTERY_HINT =
            "查询 WY 耳机左耳、右耳与充电仓电量；字段为 null 表示设备暂未上报，严禁猜测或编造电量数值。";

    private static final String GET_DEVICE_INFO_HINT =
            "查询 WY 耳机型号、固件版本、硬件版本、连接状态与电量；字段为 null 或空字符串表示暂未上报，严禁编造。";

    private static final String BATTERY_SCHEMA_FRAGMENT =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"leftPercent\":{\"type\":[\"integer\",\"null\"],\"minimum\":0,\"maximum\":100,\"description\":\"Left earbud battery percentage (0-100), or null when not reported.\"},"
                    + "\"rightPercent\":{\"type\":[\"integer\",\"null\"],\"minimum\":0,\"maximum\":100,\"description\":\"Right earbud battery percentage (0-100), or null when not reported.\"},"
                    + "\"casePercent\":{\"type\":[\"integer\",\"null\"],\"minimum\":0,\"maximum\":100,\"description\":\"Charging case battery percentage (0-100), or null when not reported.\"},"
                    + "\"caseCharging\":{\"type\":[\"boolean\",\"null\"],\"description\":\"Whether the charging case is charging, or null when unavailable.\"}"
                    + "},\"required\":[\"leftPercent\",\"rightPercent\",\"casePercent\",\"caseCharging\"],\"additionalProperties\":false}";

    private static final String GET_BATTERY_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"model\":{\"type\":\"string\",\"description\":\"Connected WY earbuds model identifier (e.g. WY01).\"},"
                    + "\"battery\":" + BATTERY_SCHEMA_FRAGMENT
                    + "},\"required\":[\"model\",\"battery\"],\"additionalProperties\":false}";

    private static final String GET_DEVICE_INFO_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"deviceType\":{\"type\":\"string\",\"const\":\"wy_earbuds\",\"description\":\"Fixed device type identifier.\"},"
                    + "\"model\":{\"type\":\"string\",\"description\":\"Connected WY earbuds model identifier.\"},"
                    + "\"displayName\":{\"type\":\"string\",\"description\":\"Display or Bluetooth name of the earbuds.\"},"
                    + "\"connected\":{\"type\":\"boolean\",\"description\":\"Whether the WY earbuds connection is currently ready.\"},"
                    + "\"firmware\":{\"type\":\"string\",\"description\":\"Firmware version string; empty string if not reported.\"},"
                    + "\"hardwareVersion\":{\"type\":\"string\",\"description\":\"Hardware version string; empty string if not reported.\"},"
                    + "\"battery\":" + BATTERY_SCHEMA_FRAGMENT
                    + "},\"required\":[\"deviceType\",\"model\",\"displayName\",\"connected\",\"firmware\",\"hardwareVersion\",\"battery\"],\"additionalProperties\":false}";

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
                    "查询耳机电量",
                    "Get left earbud, right earbud, and charging case battery levels and charging status of the connected WY earbuds. Nullable fields are null when not yet reported.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                    GET_BATTERY_OUTPUT_SCHEMA,
                    GET_BATTERY_HINT),
            DeviceSkillOperation.get(
                    OP_GET_DEVICE_INFO,
                    "查询耳机信息",
                    "Get model, firmware version, hardware version, connection state, and battery levels of the connected WY earbuds.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                    GET_DEVICE_INFO_OUTPUT_SCHEMA,
                    GET_DEVICE_INFO_HINT)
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
                        "用户询问电量或设备版本信息时直接调用 " + OP_GET_BATTERY + " 或 " + OP_GET_DEVICE_INFO + "，字段为 null 时明确说明暂未上报，不要猜测。"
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
                guarded.accept(DeviceSkillResult.error(DeviceSkillError.disconnected(
                        "DEVICE_NOT_CONNECTED",
                        "WY earbuds are not connected or ready.",
                        "Tell the user the WY earbuds are disconnected and ask them to reconnect before trying again.")));
                return;
            }
            switch (operationName) {
                case OP_GET_BATTERY -> executeGetBattery(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                        "UNSUPPORTED_OPERATION",
                        "Unsupported WY earbuds operation: " + operationName,
                        "Inform the user that WY earbuds do not support this operation and do not retry.")));
            }
        });
    }

    private void executeGetBattery(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_BATTERY, argumentsJson, callback)) {
            return;
        }
        String modelId = resolveModelId();
        WyDevice.Snapshot snap = backend.snapshot();
        try {
            JSONObject root = new JSONObject();
            root.put("model", modelId);
            root.put("battery", encodeBattery(snap.battery()));
            callback.accept(DeviceSkillResult.ok(
                    root.toString(),
                    "Report only the non-null battery levels returned. If leftPercent, rightPercent, or casePercent is null, state that it has not been reported yet.",
                    formatBatterySummary(modelId, snap.battery())));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                    "INTERNAL",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize WY battery",
                    "Inform the user that WY earbuds battery data could not be formatted right now.")));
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
            root.put("deviceType", "wy_earbuds");
            root.put("model", modelId);
            root.put("displayName", resolveDisplayName(modelId));
            root.put("connected", isAvailable());
            String firmware = snap.deviceInfo() != null ? snap.deviceInfo().firmware() : "";
            root.put("firmware", firmware);
            root.put("hardwareVersion", snap.deviceInfo() != null ? snap.deviceInfo().hardwareVersion() : "");
            root.put("battery", encodeBattery(snap.battery()));
            String fwSummary = firmware.isBlank() ? "固件未知" : ("固件 " + firmware);
            callback.accept(DeviceSkillResult.ok(
                    root.toString(),
                    "Report only the actual non-null device info fields returned. Never fabricate missing battery or version values.",
                    modelId + " 耳机信息（" + fwSummary + "）"));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                    "INTERNAL",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize WY device info",
                    "Inform the user that WY earbuds device info could not be formatted right now.")));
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
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Operation '" + operationName + "' does not accept arguments.")));
                return false;
            }
            return true;
        } catch (JSONException ex) {
            String message = ex.getMessage();
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Malformed JSON arguments: "
                            + ((message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message))));
            return false;
        }
    }

    @NonNull
    private static String formatBatterySummary(@NonNull String modelId, @Nullable WyDevice.Battery battery) {
        if (battery == null) {
            return modelId + " 电量暂未上报";
        }
        String left = battery.leftLevel() >= 0 ? (battery.leftLevel() + "%") : "未知";
        String right = battery.rightLevel() >= 0 ? (battery.rightLevel() + "%") : "未知";
        String box = battery.caseLevel() >= 0 ? (battery.caseLevel() + "%") : "未知";
        return modelId + " 电量：左耳 " + left + "，右耳 " + right + "，充电仓 " + box;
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
            String ble = peer.radios().bleName();
            if (ble != null && !ble.isBlank()) {
                return ble.trim();
            }
        }
        return modelId + " 智能耳机";
    }
}
