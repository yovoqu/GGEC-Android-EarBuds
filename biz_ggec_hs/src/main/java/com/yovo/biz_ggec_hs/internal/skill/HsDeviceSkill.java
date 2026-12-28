package com.yovo.biz_ggec_hs.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * HS 系列蓝牙耳机（HS02 / HS01）标准 {@link DeviceSkill} 封装：
 * <ul>
 *   <li>动态结合当前连接机型（如 HS02）的能力目录，只暴露当前机型真实支持的简单开关项与电量信息；</li>
 *   <li>提供规范化的 GET / SET 输入输出契约：电量查询、简单开关状态查询、简单开关设置与设备状态总览；</li>
 *   <li>底层 GATT 协议与异步回包全部收敛在 {@code biz_ggec_hs} 内，对外只暴露标准 {@link DeviceSkill}。</li>
 * </ul>
 */
public final class HsDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-hs-earbuds";
    public static final String OP_GET_BATTERY = "hs_get_battery";
    public static final String OP_GET_SWITCHES = "hs_get_switches";
    public static final String OP_SET_SWITCH = "hs_set_switch";
    public static final String OP_GET_DEVICE_INFO = "hs_get_device_info";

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

    public HsDeviceSkill(@NonNull Backend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    @NonNull
    @Override
    public DeviceSkillDescriptor describe() {
        String modelId = resolveModelId();
        List<SwitchEntry> supportedSwitches = resolveSupportedSwitches(modelId);
        List<String> switchKeys = new ArrayList<>(supportedSwitches.size());
        List<String> switchDescParts = new ArrayList<>(supportedSwitches.size());
        for (SwitchEntry entry : supportedSwitches) {
            switchKeys.add(entry.key());
            switchDescParts.add(entry.key() + "(" + entry.titleCn() + ")");
        }
        String joinedKeys = String.join(", ", switchDescParts);
        String getSwitchesSchema = buildGetSwitchesSchema(switchKeys);
        String setSwitchSchema = buildSetSwitchSchema(switchKeys);

        List<DeviceSkillOperation> ops = List.of(
                DeviceSkillOperation.get(
                        OP_GET_BATTERY,
                        "查询耳机电量",
                        "Get left earbud, right earbud, and charging case battery levels and charging status of the connected " + modelId + " earbuds.",
                        DeviceSkillOperation.EMPTY_OBJECT_SCHEMA),
                DeviceSkillOperation.get(
                        OP_GET_SWITCHES,
                        "查询耳机开关状态",
                        "Get current ON/OFF state of supported simple toggle switches on " + modelId + ": " + joinedKeys + ".",
                        getSwitchesSchema),
                DeviceSkillOperation.set(
                        OP_SET_SWITCH,
                        "设置耳机开关项",
                        "Turn ON or OFF a supported simple toggle switch on " + modelId + ". Supported settings: " + joinedKeys + ".",
                        setSwitchSchema),
                DeviceSkillOperation.get(
                        OP_GET_DEVICE_INFO,
                        "查询耳机设备概览",
                        "Get model, firmware version, connection status, battery levels, and all supported switch states of the connected " + modelId + " earbuds.",
                        DeviceSkillOperation.EMPTY_OBJECT_SCHEMA)
        );

        String btName = resolveDisplayName(modelId);
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "audio_earbuds",
                btName,
                modelId,
                modelId + " 智能蓝牙耳机，支持实时电量查询与常用简单开关项的状态读取（GET）和开关控制（SET）。",
                List.of(
                        "查询左耳、右耳与充电仓电量及充电状态",
                        "读取和设置简单开关项：" + joinedKeys
                ),
                List.of(
                        "查询耳机电量时调用 " + OP_GET_BATTERY + "，未知电量(-1)时明确告知暂未上报，严禁编造数字。",
                        "修改耳机开关（如打开/关闭游戏模式、佩戴检测、LDAC、双设备连接等）时调用 " + OP_SET_SWITCH + "，操作完成后用一句简短自然的话确认结果。",
                        "当前仅封装了简单开关项与电量信息；如用户要求超出此范围的高级设置，诚实告知当前暂不支持直接调节。"
                ),
                ops);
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
        if (!isAvailable()) {
            callback.accept(DeviceSkillResult.error("DEVICE_NOT_CONNECTED", "HS earbuds are not connected or ready."));
            return;
        }
        switch (operationName) {
            case OP_GET_BATTERY -> executeGetBattery(callback);
            case OP_GET_SWITCHES -> executeGetSwitches(argumentsJson, callback);
            case OP_SET_SWITCH -> executeSetSwitch(argumentsJson, callback);
            case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(callback);
            default -> callback.accept(DeviceSkillResult.error(
                    "UNSUPPORTED_OPERATION", "Unsupported HS earbuds operation: " + operationName));
        }
    }

    private void executeGetBattery(@NonNull Consumer<DeviceSkillResult> callback) {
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
        String requestedKey = parseOptionalSettingKey(argumentsJson);
        HsDevice.Snapshot snap = backend.snapshot();
        try {
            if (requestedKey != null && !requestedKey.isBlank()) {
                SwitchEntry matched = findSwitch(supported, requestedKey);
                if (matched == null) {
                    callback.accept(DeviceSkillResult.error(
                            "UNSUPPORTED_SETTING",
                            "Setting '" + requestedKey + "' is not supported on " + modelId));
                    return;
                }
                Boolean currentVal = readSwitchValue(snap, matched.capability());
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
        if (argumentsJson == null || argumentsJson.isBlank()) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS", "Fields 'setting' and 'enabled' are required."));
            return;
        }
        String settingKey;
        Boolean enabled;
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            settingKey = obj.optString("setting", "").trim().toLowerCase(Locale.ROOT);
            enabled = parseBooleanField(obj, "enabled");
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS", "Invalid JSON arguments."));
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

    private void executeGetDeviceInfo(@NonNull Consumer<DeviceSkillResult> callback) {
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
            root.put("switches", encodeAllSwitches(snap, supported));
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
            Boolean val = readSwitchValue(snap, entry.capability());
            out.put(entry.key(), val != null ? val : JSONObject.NULL);
        }
        return out;
    }

    @Nullable
    private Boolean readSwitchValue(
            @NonNull HsDevice.Snapshot snap,
            @NonNull HsDevice.Capability capability) {
        if (capability == HsDevice.Capability.DUAL_CONNECTION && snap.dualConnection().isPresent()) {
            return snap.dualConnection().get().dualEnabled();
        }
        Map<HsDevice.Capability, HsControl.Value> values = snap.values();
        if (values != null && values.get(capability) instanceof HsControl.Value.Toggle toggle) {
            return toggle.enabled();
        }
        HsControl.Outcome<HsControl.Value> read = backend.read(capability);
        if (read instanceof HsControl.Outcome.Ok<HsControl.Value> ok
                && ok.value() instanceof HsControl.Value.Toggle toggle) {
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
        return "HS02";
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
        return modelId + " 智能耳机";
    }

    @NonNull
    private List<SwitchEntry> resolveSupportedSwitches(@NonNull String modelId) {
        Set<HsDevice.Capability> caps = null;
        for (HsDevice.Product product : backend.products()) {
            if (modelId.equalsIgnoreCase(product.modelId())) {
                caps = product.capabilities();
                break;
            }
        }
        if (caps == null) {
            return ALL_SIMPLE_SWITCHES;
        }
        List<SwitchEntry> filtered = new ArrayList<>(ALL_SIMPLE_SWITCHES.size());
        for (SwitchEntry entry : ALL_SIMPLE_SWITCHES) {
            if (caps.contains(entry.capability())) {
                filtered.add(entry);
            }
        }
        return List.copyOf(filtered);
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
    private static String parseOptionalSettingKey(@Nullable String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            String s = obj.optString("setting", "").trim();
            return s.isEmpty() ? null : s.toLowerCase(Locale.ROOT);
        } catch (JSONException ignored) {
            return null;
        }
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
        } catch (JSONException ignored) {
            return DeviceSkillOperation.EMPTY_OBJECT_SCHEMA;
        }
    }

    @NonNull
    private static String buildSetSwitchSchema(@NonNull List<String> keys) {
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
        } catch (JSONException ignored) {
            return DeviceSkillOperation.EMPTY_OBJECT_SCHEMA;
        }
    }
}
