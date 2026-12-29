package com.yovo.biz_ggec_hs.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * HS 系列蓝牙耳机（HS02 / HS01）标准 {@link DeviceSkill} 实现：
 * <ul>
 *   <li>动态结合当前连接机型（如 HS02）的能力目录，只暴露当前机型真实支持的简单开关项与电量信息；</li>
 *   <li>未知/未匹配机型或空开关集合时仅暴露只读电量与设备概览，省略开关读写工具，绝不生成空 {@code enum} Schema；</li>
 *   <li>开关快照全部从缓存 {@link HsDevice.Snapshot} 读取，避免在调用线程上串行阻塞读取；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛与单次回调；</li>
 *   <li>底层 GATT 协议与异步回包全部收敛在 {@code biz_ggec_hs} 内，对外只暴露标准 {@link DeviceSkill}。</li>
 * </ul>
 */
public final class HsDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-hs-earbuds";
    public static final String OP_GET_BATTERY = "hs_get_battery";
    public static final String OP_GET_SWITCHES = "hs_get_switches";
    public static final String OP_SET_SWITCH = "hs_set_switch";
    public static final String OP_GET_DEVICE_INFO = "hs_get_device_info";

    private static final String UNKNOWN_MODEL_ID = "UNKNOWN";
    private static final long GET_TIMEOUT_MS = 6_000L;
    private static final long SET_TIMEOUT_MS = 8_000L;

    /** 抽象数据源端口（方便 SDK 接入与纯 JVM 单元测试）。 */
    public interface Backend {
        @NonNull
        HsControl.State connectionState();

        @NonNull
        HsControl.Peer peer();

        @NonNull
        HsDevice.Snapshot snapshot();

        @NonNull
        List<HsDevice.Product> products();

        @NonNull
        HsControl.Outcome<HsControl.Value> read(@NonNull HsDevice.Capability capability);

        void write(
                @NonNull HsDevice.Capability capability,
                @NonNull HsControl.Value value,
                @NonNull HsControl.Callback callback);
    }

    private record SwitchEntry(
            @NonNull String key,
            @NonNull HsDevice.Capability capability,
            @NonNull String titleCn,
            @NonNull String description) {
    }

    /** HS 系列支持的简单开关项清单（按当前机型 Product.capabilities 动态裁剪）。 */
    private static final List<SwitchEntry> ALL_SIMPLE_SWITCHES = List.of(
            new SwitchEntry("game_mode", HsDevice.Capability.GAME_MODE, "游戏模式", "低延迟游戏模式开关"),
            new SwitchEntry("wear_detect", HsDevice.Capability.WEAR_DETECT, "佩戴检测", "入耳佩戴检测开关"),
            new SwitchEntry("ldac", HsDevice.Capability.LDAC, "LDAC 高清音频", "LDAC 高解析蓝牙编码开关"),
            new SwitchEntry("dual_connection", HsDevice.Capability.DUAL_CONNECTION, "双设备连接", "同时连接两台设备开关"),
            new SwitchEntry("voice_wakeup", HsDevice.Capability.VOICE_WAKEUP, "语音唤醒", "耳机本地语音唤醒开关"),
            new SwitchEntry("fall_alert", HsDevice.Capability.FALL_ALERT, "跌落提醒", "耳机跌落提醒开关"),
            new SwitchEntry("volume_adaptive", HsDevice.Capability.VOLUME_ADAPTIVE, "音量自适应", "环境音量自适应开关"),
            new SwitchEntry("volume_remind", HsDevice.Capability.VOLUME_REMIND, "音量提醒", "过高音量保护提醒开关"),
            new SwitchEntry("beginner_mode", HsDevice.Capability.BEGINNER_MODE, "新手模式", "耳机新手引导模式开关")
    );

    private final Backend backend;
    private final DeviceSkillExecutionGuard executionGuard;

    public HsDeviceSkill(@NonNull Backend backend) {
        this(backend, DeviceSkillExecutionGuard.shared());
    }

    public HsDeviceSkill(
            @NonNull Backend backend,
            @NonNull DeviceSkillExecutionGuard executionGuard) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.executionGuard = Objects.requireNonNull(executionGuard, "executionGuard");
    }

    @NonNull
    @Override
    public DeviceSkillDescriptor describe() {
        String modelId = resolveModelId();
        List<SwitchEntry> supportedSwitches = resolveSupportedSwitches(modelId);
        List<DeviceSkillOperation> ops = new ArrayList<>(4);
        ops.add(DeviceSkillOperation.get(
                OP_GET_BATTERY,
                "查询耳机电量",
                "Get left earbud, right earbud, and charging case battery levels and charging status of the connected " + modelId + " earbuds.",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA));

        List<String> highlights = new ArrayList<>(2);
        highlights.add("查询左耳、右耳与充电仓电量及充电状态");

        List<String> guidelines = new ArrayList<>(3);
        guidelines.add("查询耳机电量时调用 " + OP_GET_BATTERY + "，未知电量(-1)时明确告知暂未上报，严禁编造数字。");

        String summary;
        if (!supportedSwitches.isEmpty()) {
            List<String> switchKeys = new ArrayList<>(supportedSwitches.size());
            List<String> switchDescParts = new ArrayList<>(supportedSwitches.size());
            for (SwitchEntry entry : supportedSwitches) {
                switchKeys.add(entry.key());
                switchDescParts.add(entry.key() + "(" + entry.titleCn() + ")");
            }
            String joinedKeys = String.join(", ", switchDescParts);
            ops.add(DeviceSkillOperation.get(
                    OP_GET_SWITCHES,
                    "查询耳机开关状态",
                    "Get current ON/OFF state of supported simple toggle switches on " + modelId + ": " + joinedKeys + ".",
                    buildGetSwitchesSchema(switchKeys)));
            ops.add(DeviceSkillOperation.set(
                    OP_SET_SWITCH,
                    "设置耳机开关项",
                    "Turn ON or OFF a supported simple toggle switch on " + modelId + ". Supported settings: " + joinedKeys + ".",
                    buildSetSwitchSchema(switchKeys)));
            highlights.add("读取和设置简单开关项：" + joinedKeys);
            guidelines.add("修改耳机开关（如打开/关闭游戏模式、佩戴检测、LDAC、双设备连接等）时调用 "
                    + OP_SET_SWITCH + "，操作完成后用一句简短自然的话确认结果。");
            guidelines.add("当前仅封装了简单开关项与电量信息；如用户要求超出此范围的高级设置，诚实告知当前暂不支持直接调节。");
            summary = modelId + " 智能蓝牙耳机，支持实时电量查询与常用简单开关项的状态读取（GET）和开关控制（SET）。";
        } else {
            highlights.add("查询耳机型号、固件版本与连接状态（当前仅开放只读信息）");
            guidelines.add("当前机型未匹配到可写开关能力目录，仅支持查询电量与设备基础信息。");
            summary = modelId + " 智能蓝牙耳机，当前提供只读电量与设备基础信息查询。";
        }

        ops.add(DeviceSkillOperation.get(
                OP_GET_DEVICE_INFO,
                "查询耳机设备概览",
                supportedSwitches.isEmpty()
                        ? "Get model, firmware version, connection status, and battery levels of the connected " + modelId + " earbuds."
                        : "Get model, firmware version, connection status, battery levels, and all supported switch states of the connected " + modelId + " earbuds.",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA));

        String btName = resolveDisplayName(modelId);
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "audio_earbuds",
                btName,
                modelId,
                summary,
                List.copyOf(highlights),
                List.copyOf(guidelines),
                List.copyOf(ops));
    }

    @Override
    public boolean isAvailable() {
        return backend.connectionState() == HsControl.State.READY;
    }

    @Override
    public void execute(
            @NonNull String operationName,
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        Objects.requireNonNull(operationName, "operationName");
        Objects.requireNonNull(callback, "callback");
        long timeoutMs = timeoutForOperation(operationName);
        executionGuard.run(operationName, timeoutMs, callback, guarded -> {
            if (!isAvailable()) {
                guarded.accept(DeviceSkillResult.error(
                        "DEVICE_NOT_CONNECTED", "HS earbuds are not connected or ready."));
                return;
            }
            switch (operationName) {
                case OP_GET_BATTERY -> executeGetBattery(argumentsJson, guarded);
                case OP_GET_SWITCHES -> executeGetSwitches(argumentsJson, guarded);
                case OP_SET_SWITCH -> executeSetSwitch(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(
                        "UNSUPPORTED_OPERATION", "Unsupported HS earbuds operation: " + operationName));
            }
        });
    }

    private void executeGetBattery(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_BATTERY, argumentsJson, callback)) {
            return;
        }
        HsDevice.Snapshot snap = backend.snapshot();
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("model", resolveModelId());
            root.put("battery", encodeBattery(snap.battery()));
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize battery"));
        }
    }

    private void executeGetSwitches(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        String modelId = resolveModelId();
        List<SwitchEntry> supported = resolveSupportedSwitches(modelId);
        if (supported.isEmpty()) {
            callback.accept(DeviceSkillResult.error(
                    "UNSUPPORTED_OPERATION",
                    "Operation '" + OP_GET_SWITCHES + "' is not supported for model " + modelId + "."));
            return;
        }
        String requestedKey = null;
        if (argumentsJson != null && !argumentsJson.isBlank()) {
            JSONObject obj;
            try {
                obj = new JSONObject(argumentsJson);
            } catch (JSONException ex) {
                callback.accept(DeviceSkillResult.error(
                        "INVALID_ARGUMENTS", "Malformed JSON arguments: " + safeMessage(ex)));
                return;
            }
            if (obj.has("setting") && !obj.isNull("setting")) {
                Object rawSetting = obj.opt("setting");
                if (!(rawSetting instanceof String rawText) || rawText.trim().isEmpty()) {
                    callback.accept(DeviceSkillResult.error(
                            "INVALID_ARGUMENTS", "Field 'setting' must be a non-empty string when provided."));
                    return;
                }
                requestedKey = rawText.trim().toLowerCase(Locale.ROOT);
            }
        }
        HsDevice.Snapshot snap = backend.snapshot();
        try {
            if (requestedKey != null) {
                SwitchEntry matched = findSwitch(supported, requestedKey);
                if (matched == null) {
                    callback.accept(DeviceSkillResult.error(
                            "UNSUPPORTED_SETTING",
                            "Setting '" + requestedKey + "' is not supported on " + modelId));
                    return;
                }
                Boolean currentVal = readSwitchFromSnapshot(snap, matched.capability());
                JSONObject root = new JSONObject()
                        .put("ok", true)
                        .put("model", modelId)
                        .put("setting", matched.key())
                        .put("title", matched.titleCn())
                        .put("enabled", currentVal != null ? currentVal : JSONObject.NULL);
                callback.accept(DeviceSkillResult.ok(root.toString()));
                return;
            }
            JSONObject switchesObj = encodeAllSwitches(snap, supported);
            JSONObject root = new JSONObject()
                    .put("ok", true)
                    .put("model", modelId)
                    .put("switches", switchesObj);
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize switches"));
        }
    }

    private void executeSetSwitch(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        String modelId = resolveModelId();
        List<SwitchEntry> supported = resolveSupportedSwitches(modelId);
        if (supported.isEmpty()) {
            callback.accept(DeviceSkillResult.error(
                    "UNSUPPORTED_OPERATION",
                    "Operation '" + OP_SET_SWITCH + "' is not supported for model " + modelId + "."));
            return;
        }
        if (argumentsJson == null || argumentsJson.isBlank()) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS", "Fields 'setting' and 'enabled' are required."));
            return;
        }
        String settingKey;
        Boolean enabled;
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            Object rawSetting = obj.has("setting") && !obj.isNull("setting") ? obj.opt("setting") : null;
            settingKey = (rawSetting instanceof String s) ? s.trim().toLowerCase(Locale.ROOT) : "";
            enabled = parseBooleanField(obj, "enabled");
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(
                    "INVALID_ARGUMENTS", "Malformed JSON arguments: " + safeMessage(ex)));
            return;
        }
        if (settingKey.isEmpty() || enabled == null) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS",
                    "Both 'setting' (string) and 'enabled' (boolean) are required."));
            return;
        }
        SwitchEntry target = findSwitch(supported, settingKey);
        if (target == null) {
            callback.accept(DeviceSkillResult.error("UNSUPPORTED_SETTING",
                    "Setting '" + settingKey + "' is not supported on " + modelId));
            return;
        }
        boolean desired = enabled;
        backend.write(target.capability(), new HsControl.Value.Toggle(desired), result -> {
            if (result instanceof HsControl.Outcome.Ok<Void>) {
                try {
                    String json = new JSONObject()
                            .put("ok", true)
                            .put("model", modelId)
                            .put("setting", target.key())
                            .put("title", target.titleCn())
                            .put("enabled", desired)
                            .toString();
                    callback.accept(DeviceSkillResult.ok(json));
                } catch (JSONException ex) {
                    callback.accept(DeviceSkillResult.ok(
                            "{\"ok\":true,\"setting\":\"" + target.key() + "\",\"enabled\":" + desired + "}"));
                }
            } else if (result instanceof HsControl.Outcome.Err<Void> err) {
                callback.accept(DeviceSkillResult.error(
                        err.failure().name(),
                        "Failed to set " + target.key() + ": " + err.failure().name()));
            }
        });
    }

    private void executeGetDeviceInfo(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_DEVICE_INFO, argumentsJson, callback)) {
            return;
        }
        String modelId = resolveModelId();
        List<SwitchEntry> supported = resolveSupportedSwitches(modelId);
        HsDevice.Snapshot snap = backend.snapshot();
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("deviceType", "hs_earbuds");
            root.put("model", modelId);
            root.put("displayName", resolveDisplayName(modelId));
            root.put("connected", isAvailable());
            root.put("firmware", snap.deviceInfo() != null ? snap.deviceInfo().firmware() : "");
            root.put("earInCase", snap.deviceInfo() != null && snap.deviceInfo().earInCase() != null
                    ? snap.deviceInfo().earInCase().name() : HsDevice.Ear.UNKNOWN.name());
            root.put("battery", encodeBattery(snap.battery()));
            if (!supported.isEmpty()) {
                root.put("switches", encodeAllSwitches(snap, supported));
            }
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize HS device info"));
        }
    }

    @NonNull
    private JSONObject encodeBattery(@Nullable HsDevice.Battery battery) throws JSONException {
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
        b.put("earInCaseStatus", battery.earInCaseStatus());
        return b;
    }

    @NonNull
    private JSONObject encodeAllSwitches(
            @NonNull HsDevice.Snapshot snap,
            @NonNull List<SwitchEntry> supported) throws JSONException {
        JSONObject out = new JSONObject();
        for (SwitchEntry entry : supported) {
            Boolean val = readSwitchFromSnapshot(snap, entry.capability());
            out.put(entry.key(), val != null ? val : JSONObject.NULL);
        }
        return out;
    }

    @Nullable
    private static Boolean readSwitchFromSnapshot(
            @NonNull HsDevice.Snapshot snap,
            @NonNull HsDevice.Capability capability) {
        if (capability == HsDevice.Capability.DUAL_CONNECTION && snap.dualConnection().isPresent()) {
            return snap.dualConnection().get().dualEnabled();
        }
        Map<HsDevice.Capability, HsControl.Value> values = snap.values();
        if (values != null && values.get(capability) instanceof HsControl.Value.Toggle toggle) {
            return toggle.enabled();
        }
        return null;
    }

    @NonNull
    private String resolveModelId() {
        HsControl.Peer peer = backend.peer();
        if (peer != null && peer.modelId() != null && !peer.modelId().isBlank()) {
            return peer.modelId().trim();
        }
        return UNKNOWN_MODEL_ID;
    }

    @NonNull
    private String resolveDisplayName(@NonNull String modelId) {
        HsControl.Peer peer = backend.peer();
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
        return UNKNOWN_MODEL_ID.equals(modelId) ? "智能耳机" : (modelId + " 智能耳机");
    }

    @NonNull
    private List<SwitchEntry> resolveSupportedSwitches(@NonNull String modelId) {
        if (UNKNOWN_MODEL_ID.equals(modelId)) {
            return List.of();
        }
        Set<HsDevice.Capability> caps = null;
        for (HsDevice.Product product : backend.products()) {
            if (modelId.equalsIgnoreCase(product.modelId())) {
                caps = product.capabilities();
                break;
            }
        }
        if (caps == null || caps.isEmpty()) {
            return List.of();
        }
        List<SwitchEntry> filtered = new ArrayList<>(ALL_SIMPLE_SWITCHES.size());
        for (SwitchEntry entry : ALL_SIMPLE_SWITCHES) {
            if (caps.contains(entry.capability())) {
                filtered.add(entry);
            }
        }
        return List.copyOf(filtered);
    }

    private static long timeoutForOperation(@NonNull String operationName) {
        return switch (operationName) {
            case OP_GET_BATTERY, OP_GET_SWITCHES, OP_GET_DEVICE_INFO -> GET_TIMEOUT_MS;
            case OP_SET_SWITCH -> SET_TIMEOUT_MS;
            default -> DeviceSkillExecutionGuard.DEFAULT_TIMEOUT_MS;
        };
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
            callback.accept(DeviceSkillResult.error(
                    "INVALID_ARGUMENTS", "Malformed JSON arguments: " + safeMessage(ex)));
            return false;
        }
    }

    @Nullable
    private static SwitchEntry findSwitch(@NonNull List<SwitchEntry> list, @NonNull String key) {
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        for (SwitchEntry entry : list) {
            if (entry.key().equals(normalized)) {
                return entry;
            }
        }
        return null;
    }

    @Nullable
    private static Boolean parseBooleanField(@NonNull JSONObject obj, @NonNull String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        Object raw = obj.opt(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    @NonNull
    private static String buildGetSwitchesSchema(@NonNull List<String> keys) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Switch keys must not be empty when building schema");
        }
        try {
            JSONArray enumArr = new JSONArray();
            for (String k : keys) {
                enumArr.put(k);
            }
            JSONObject settingProp = new JSONObject()
                    .put("type", "string")
                    .put("enum", enumArr)
                    .put("description", "Optional single switch name to query; omit to return all supported switches.");
            JSONObject props = new JSONObject().put("setting", settingProp);
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build get switches schema", ex);
        }
    }

    @NonNull
    private static String buildSetSwitchSchema(@NonNull List<String> keys) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Switch keys must not be empty when building schema");
        }
        try {
            JSONArray enumArr = new JSONArray();
            for (String k : keys) {
                enumArr.put(k);
            }
            JSONObject settingProp = new JSONObject()
                    .put("type", "string")
                    .put("enum", enumArr)
                    .put("description", "Switch key to update.");
            JSONObject enabledProp = new JSONObject()
                    .put("type", "boolean")
                    .put("description", "true to turn ON, false to turn OFF.");
            JSONObject props = new JSONObject()
                    .put("setting", settingProp)
                    .put("enabled", enabledProp);
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("required", new JSONArray().put("setting").put("enabled"))
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build set switch schema", ex);
        }
    }

    @NonNull
    private static String safeMessage(@NonNull Throwable error) {
        String message = error.getMessage();
        return (message == null || message.isBlank()) ? error.getClass().getSimpleName() : message;
    }
}
