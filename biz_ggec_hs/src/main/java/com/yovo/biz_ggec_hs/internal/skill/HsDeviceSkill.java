package com.yovo.biz_ggec_hs.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillError;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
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
 *   <li>所有操作声明严格输入/输出 JSON Schema、紧凑约束提示、人类可读摘要与结构化错误码；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛与单次回调。</li>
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

    private static final String GET_BATTERY_HINT =
            "查询左耳、右耳与充电仓电量；字段为 null 表示设备暂未上报，严禁猜测或编造电量数值。";

    private static final String GET_SWITCHES_HINT =
            "读取当前机型支持的简单开关状态（可指定 setting 查单项或留空查全部）；值为 null 表示尚未同步。";

    private static final String SET_SWITCH_HINT =
            "修改当前机型支持的简单开关项，必须传入枚举内的 setting 与布尔值 enabled；不支持的设置项严禁重试或编造。";

    private static final String GET_DEVICE_INFO_HINT =
            "查询耳机型号、固件版本、在仓状态、电量与支持开关概览；未上报字段为 null，严禁编造。";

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
                "Get left earbud, right earbud, and charging case battery levels and charging status of the connected " + modelId + " earbuds. Nullable fields are null when not yet reported.",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                buildGetBatteryOutputSchema(),
                GET_BATTERY_HINT));

        List<String> highlights = new ArrayList<>(2);
        highlights.add("查询左耳、右耳与充电仓电量及充电状态");

        List<String> guidelines = new ArrayList<>(3);
        guidelines.add("查询耳机电量时调用 " + OP_GET_BATTERY + "，字段为 null 时明确告知暂未上报，严禁编造数字。");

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
                    "查询耳机设置",
                    "Get current ON/OFF state of supported simple toggle switches on " + modelId + ": " + joinedKeys + ".",
                    buildGetSwitchesInputSchema(switchKeys),
                    buildGetSwitchesOutputSchema(switchKeys),
                    GET_SWITCHES_HINT));
            ops.add(DeviceSkillOperation.set(
                    OP_SET_SWITCH,
                    "调节耳机设置",
                    "Turn ON or OFF a supported simple toggle switch on " + modelId + ". Supported settings: " + joinedKeys + ".",
                    buildSetSwitchInputSchema(switchKeys),
                    buildSetSwitchOutputSchema(switchKeys),
                    SET_SWITCH_HINT));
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
                "查询耳机信息",
                supportedSwitches.isEmpty()
                        ? "Get model, firmware version, connection status, and battery levels of the connected " + modelId + " earbuds."
                        : "Get model, firmware version, connection status, battery levels, and all supported switch states of the connected " + modelId + " earbuds.",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                buildGetDeviceInfoOutputSchema(supportedSwitches),
                GET_DEVICE_INFO_HINT));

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
                guarded.accept(DeviceSkillResult.error(DeviceSkillError.disconnected(
                        "DEVICE_NOT_CONNECTED",
                        "HS earbuds are not connected or ready.",
                        "Tell the user the earbuds are disconnected and ask them to reconnect before trying again.")));
                return;
            }
            switch (operationName) {
                case OP_GET_BATTERY -> executeGetBattery(argumentsJson, guarded);
                case OP_GET_SWITCHES -> executeGetSwitches(argumentsJson, guarded);
                case OP_SET_SWITCH -> executeSetSwitch(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                        "UNSUPPORTED_OPERATION",
                        "Unsupported HS earbuds operation: " + operationName,
                        "Inform the user that this earbuds model does not support this operation and do not retry.")));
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
        HsDevice.Snapshot snap = backend.snapshot();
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
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize battery",
                    "Inform the user that earbuds battery data could not be formatted right now.")));
        }
    }

    private void executeGetSwitches(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        String modelId = resolveModelId();
        List<SwitchEntry> supported = resolveSupportedSwitches(modelId);
        if (supported.isEmpty()) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                    "UNSUPPORTED_OPERATION",
                    "Operation '" + OP_GET_SWITCHES + "' is not supported for model " + modelId + ".",
                    "Inform the user that switch inspection is not supported on this earbuds model.")));
            return;
        }
        String requestedKey = null;
        if (argumentsJson != null && !argumentsJson.isBlank()) {
            JSONObject obj;
            try {
                obj = new JSONObject(argumentsJson);
            } catch (JSONException ex) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Malformed JSON arguments: " + safeMessage(ex))));
                return;
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!"setting".equals(key)) {
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                            "Unexpected argument '" + key + "'; only optional string field 'setting' is allowed.")));
                    return;
                }
            }
            if (obj.has("setting") && !obj.isNull("setting")) {
                Object rawSetting = obj.opt("setting");
                if (!(rawSetting instanceof String rawText) || rawText.trim().isEmpty()) {
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                            "Field 'setting' must be a non-empty string when provided.")));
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
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                            "UNSUPPORTED_SETTING",
                            "Setting '" + requestedKey + "' is not supported on " + modelId,
                            "Inform the user that setting '" + requestedKey + "' is not supported on " + modelId + " and do not retry.")));
                    return;
                }
                Boolean currentVal = readSwitchFromSnapshot(snap, matched.capability());
                JSONObject root = new JSONObject()
                        .put("model", modelId)
                        .put("setting", matched.key())
                        .put("title", matched.titleCn())
                        .put("enabled", currentVal != null ? currentVal : JSONObject.NULL);
                String stateLabel = currentVal == null ? "暂未同步" : (currentVal ? "已开启" : "已关闭");
                callback.accept(DeviceSkillResult.ok(
                        root.toString(),
                        "Report the switch state directly. If 'enabled' is null, state that it has not been synced yet.",
                        modelId + " " + matched.titleCn() + "：" + stateLabel));
                return;
            }
            JSONObject switchesObj = encodeAllSwitches(snap, supported);
            JSONObject root = new JSONObject()
                    .put("model", modelId)
                    .put("switches", switchesObj);
            callback.accept(DeviceSkillResult.ok(
                    root.toString(),
                    "Report only the actual switch states returned. Any null value means the setting has not been synced yet.",
                    "已读取 " + modelId + " 的 " + supported.size() + " 项耳机开关状态"));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                    "INTERNAL",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize switches",
                    "Inform the user that earbuds switch states could not be formatted right now.")));
        }
    }

    private void executeSetSwitch(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        String modelId = resolveModelId();
        List<SwitchEntry> supported = resolveSupportedSwitches(modelId);
        if (supported.isEmpty()) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                    "UNSUPPORTED_OPERATION",
                    "Operation '" + OP_SET_SWITCH + "' is not supported for model " + modelId + ".",
                    "Inform the user that modifying switches is not supported on this earbuds model.")));
            return;
        }
        if (argumentsJson == null || argumentsJson.isBlank()) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Fields 'setting' and 'enabled' are required.")));
            return;
        }
        String settingKey;
        Boolean enabled;
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!"setting".equals(key) && !"enabled".equals(key)) {
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                            "Unexpected argument '" + key + "'; only 'setting' and 'enabled' are allowed.")));
                    return;
                }
            }
            Object rawSetting = obj.has("setting") && !obj.isNull("setting") ? obj.opt("setting") : null;
            settingKey = (rawSetting instanceof String s) ? s.trim().toLowerCase(Locale.ROOT) : "";
            enabled = parseBooleanField(obj, "enabled");
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Malformed JSON arguments: " + safeMessage(ex))));
            return;
        }
        if (settingKey.isEmpty() || enabled == null) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Both 'setting' (string) and 'enabled' (boolean) are required.")));
            return;
        }
        SwitchEntry target = findSwitch(supported, settingKey);
        if (target == null) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                    "UNSUPPORTED_SETTING",
                    "Setting '" + settingKey + "' is not supported on " + modelId,
                    "Inform the user that setting '" + settingKey + "' is not supported on " + modelId + " and do not retry.")));
            return;
        }
        boolean desired = enabled;
        backend.write(target.capability(), new HsControl.Value.Toggle(desired), result -> {
            if (result instanceof HsControl.Outcome.Ok<Void>) {
                String json = buildSetSwitchResultJson(modelId, target, desired);
                String summary = (desired ? "已开启 " : "已关闭 ") + modelId + " " + target.titleCn();
                callback.accept(DeviceSkillResult.ok(
                        json,
                        "Confirm concisely that " + target.titleCn() + " has been turned " + (desired ? "ON" : "OFF") + ".",
                        summary));
            } else if (result instanceof HsControl.Outcome.Err<Void> err) {
                callback.accept(DeviceSkillResult.error(mapControlFailure(err.failure(), modelId, target)));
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
            root.put("deviceType", "hs_earbuds");
            root.put("model", modelId);
            root.put("displayName", resolveDisplayName(modelId));
            root.put("connected", isAvailable());
            String firmware = snap.deviceInfo() != null ? snap.deviceInfo().firmware() : "";
            root.put("firmware", firmware);
            root.put("earInCase", snap.deviceInfo() != null && snap.deviceInfo().earInCase() != null
                    ? snap.deviceInfo().earInCase().name() : HsDevice.Ear.UNKNOWN.name());
            root.put("battery", encodeBattery(snap.battery()));
            if (!supported.isEmpty()) {
                root.put("switches", encodeAllSwitches(snap, supported));
            }
            String fwSummary = firmware.isBlank() ? "固件未知" : ("固件 " + firmware);
            callback.accept(DeviceSkillResult.ok(
                    root.toString(),
                    "Report only the actual non-null device info fields returned. Never fabricate missing battery or switch values.",
                    modelId + " 耳机信息（" + fwSummary + "）"));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                    "INTERNAL",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to serialize HS device info",
                    "Inform the user that earbuds device info could not be formatted right now.")));
        }
    }

    @NonNull
    private static DeviceSkillError mapControlFailure(
            @NonNull HsControl.Failure failure,
            @NonNull String modelId,
            @NonNull SwitchEntry target) {
        String msg = "Failed to set " + target.key() + " on " + modelId + ": " + failure.name();
        return switch (failure) {
            case NOT_READY, BLUETOOTH_DISABLED, RELEASED -> DeviceSkillError.disconnected(
                    "DEVICE_NOT_CONNECTED",
                    msg,
                    "Tell the user the earbuds are disconnected and ask them to reconnect before changing " + target.titleCn() + ".");
            case TIMEOUT -> DeviceSkillError.transientError(
                    "TIMEOUT",
                    false,
                    msg,
                    "Tell the user updating " + target.titleCn() + " timed out and ask them to try again.");
            case UNSUPPORTED_CAPABILITY -> DeviceSkillError.unsupported(
                    "UNSUPPORTED_SETTING",
                    msg,
                    "Inform the user that " + modelId + " does not support modifying " + target.titleCn() + ".");
            case REJECTED -> DeviceSkillError.precondition(
                    "REJECTED",
                    msg,
                    "Tell the user the earbuds rejected changing " + target.titleCn() + " right now.");
            default -> DeviceSkillError.internal(
                    "INTERNAL",
                    msg,
                    "Inform the user that changing " + target.titleCn() + " failed due to a device error.");
        };
    }

    @NonNull
    private static String buildSetSwitchResultJson(
            @NonNull String modelId,
            @NonNull SwitchEntry target,
            boolean desired) {
        try {
            return new JSONObject()
                    .put("model", modelId)
                    .put("setting", target.key())
                    .put("title", target.titleCn())
                    .put("enabled", desired)
                    .toString();
        } catch (JSONException ex) {
            return "{\"model\":\"" + modelId + "\",\"setting\":\"" + target.key()
                    + "\",\"title\":\"" + target.titleCn() + "\",\"enabled\":" + desired + "}";
        }
    }

    @NonNull
    private static String formatBatterySummary(@NonNull String modelId, @Nullable HsDevice.Battery battery) {
        if (battery == null) {
            return modelId + " 电量暂未上报";
        }
        String left = battery.leftLevel() >= 0 ? (battery.leftLevel() + "%") : "未知";
        String right = battery.rightLevel() >= 0 ? (battery.rightLevel() + "%") : "未知";
        String box = battery.caseLevel() >= 0 ? (battery.caseLevel() + "%") : "未知";
        return modelId + " 电量：左耳 " + left + "，右耳 " + right + "，充电仓 " + box;
    }

    @NonNull
    private JSONObject encodeBattery(@Nullable HsDevice.Battery battery) throws JSONException {
        JSONObject b = new JSONObject();
        if (battery == null) {
            b.put("leftPercent", JSONObject.NULL);
            b.put("rightPercent", JSONObject.NULL);
            b.put("casePercent", JSONObject.NULL);
            b.put("caseCharging", JSONObject.NULL);
            b.put("earInCaseStatus", JSONObject.NULL);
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
        return "";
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
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Operation '" + operationName + "' does not accept arguments.")));
                return false;
            }
            return true;
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Malformed JSON arguments: " + safeMessage(ex))));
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
    private static JSONObject batterySchemaObject() throws JSONException {
        JSONArray nullableInt = new JSONArray().put("integer").put("null");
        JSONArray nullableBool = new JSONArray().put("boolean").put("null");
        JSONObject props = new JSONObject()
                .put("leftPercent", new JSONObject()
                        .put("type", nullableInt)
                        .put("minimum", 0)
                        .put("maximum", 100)
                        .put("description", "Left earbud battery percentage (0-100), or null when not reported."))
                .put("rightPercent", new JSONObject()
                        .put("type", nullableInt)
                        .put("minimum", 0)
                        .put("maximum", 100)
                        .put("description", "Right earbud battery percentage (0-100), or null when not reported."))
                .put("casePercent", new JSONObject()
                        .put("type", nullableInt)
                        .put("minimum", 0)
                        .put("maximum", 100)
                        .put("description", "Charging case battery percentage (0-100), or null when not reported."))
                .put("caseCharging", new JSONObject()
                        .put("type", nullableBool)
                        .put("description", "Whether the charging case is charging, or null when unavailable."))
                .put("earInCaseStatus", new JSONObject()
                        .put("type", nullableInt)
                        .put("description", "Protocol bitmask for earbuds in-case state, or null when unavailable."));
        return new JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", new JSONArray()
                        .put("leftPercent").put("rightPercent").put("casePercent")
                        .put("caseCharging").put("earInCaseStatus"))
                .put("additionalProperties", false);
    }

    @NonNull
    private static String buildGetBatteryOutputSchema() {
        try {
            JSONObject props = new JSONObject()
                    .put("model", new JSONObject()
                            .put("type", "string")
                            .put("description", "Connected HS earbuds model identifier."))
                    .put("battery", batterySchemaObject());
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("required", new JSONArray().put("model").put("battery"))
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build battery output schema", ex);
        }
    }

    @NonNull
    private static String buildGetSwitchesInputSchema(@NonNull List<String> keys) {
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
                    .put("description", "Optional single switch key to query; omit to return all supported switches.");
            JSONObject props = new JSONObject().put("setting", settingProp);
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build get switches input schema", ex);
        }
    }

    @NonNull
    private static JSONObject switchesMapSchemaObject(@NonNull List<String> keys) throws JSONException {
        JSONObject switchProps = new JSONObject();
        JSONArray required = new JSONArray();
        for (String key : keys) {
            switchProps.put(key, new JSONObject()
                    .put("type", new JSONArray().put("boolean").put("null"))
                    .put("description", "Current ON/OFF state of '" + key + "', or null when not yet synced."));
            required.put(key);
        }
        return new JSONObject()
                .put("type", "object")
                .put("properties", switchProps)
                .put("required", required)
                .put("additionalProperties", false);
    }

    @NonNull
    private static String buildGetSwitchesOutputSchema(@NonNull List<String> keys) {
        try {
            JSONArray enumArr = new JSONArray();
            for (String k : keys) {
                enumArr.put(k);
            }
            JSONObject singleVariant = new JSONObject()
                    .put("type", "object")
                    .put("properties", new JSONObject()
                            .put("model", new JSONObject().put("type", "string"))
                            .put("setting", new JSONObject().put("type", "string").put("enum", enumArr))
                            .put("title", new JSONObject().put("type", "string"))
                            .put("enabled", new JSONObject()
                                    .put("type", new JSONArray().put("boolean").put("null"))
                                    .put("description", "Current ON/OFF state, or null when not yet synced.")))
                    .put("required", new JSONArray().put("model").put("setting").put("title").put("enabled"))
                    .put("additionalProperties", false);
            JSONObject allVariant = new JSONObject()
                    .put("type", "object")
                    .put("properties", new JSONObject()
                            .put("model", new JSONObject().put("type", "string"))
                            .put("switches", switchesMapSchemaObject(keys)))
                    .put("required", new JSONArray().put("model").put("switches"))
                    .put("additionalProperties", false);
            return new JSONObject()
                    .put("oneOf", new JSONArray().put(singleVariant).put(allVariant))
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build get switches output schema", ex);
        }
    }

    @NonNull
    private static String buildSetSwitchInputSchema(@NonNull List<String> keys) {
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
                    .put("description", "Supported switch key to update.");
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
            throw new IllegalStateException("Failed to build set switch input schema", ex);
        }
    }

    @NonNull
    private static String buildSetSwitchOutputSchema(@NonNull List<String> keys) {
        try {
            JSONArray enumArr = new JSONArray();
            for (String k : keys) {
                enumArr.put(k);
            }
            JSONObject props = new JSONObject()
                    .put("model", new JSONObject().put("type", "string"))
                    .put("setting", new JSONObject().put("type", "string").put("enum", enumArr))
                    .put("title", new JSONObject().put("type", "string"))
                    .put("enabled", new JSONObject().put("type", "boolean"));
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("required", new JSONArray().put("model").put("setting").put("title").put("enabled"))
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build set switch output schema", ex);
        }
    }

    @NonNull
    private static String buildGetDeviceInfoOutputSchema(@NonNull List<SwitchEntry> supportedSwitches) {
        try {
            JSONObject props = new JSONObject()
                    .put("deviceType", new JSONObject().put("type", "string").put("const", "hs_earbuds"))
                    .put("model", new JSONObject().put("type", "string"))
                    .put("displayName", new JSONObject().put("type", "string"))
                    .put("connected", new JSONObject().put("type", "boolean"))
                    .put("firmware", new JSONObject().put("type", "string"))
                    .put("earInCase", new JSONObject().put("type", "string"))
                    .put("battery", batterySchemaObject());
            JSONArray required = new JSONArray()
                    .put("deviceType").put("model").put("displayName")
                    .put("connected").put("firmware").put("earInCase").put("battery");
            if (!supportedSwitches.isEmpty()) {
                List<String> keys = new ArrayList<>(supportedSwitches.size());
                for (SwitchEntry entry : supportedSwitches) {
                    keys.add(entry.key());
                }
                props.put("switches", switchesMapSchemaObject(keys));
                required.put("switches");
            }
            return new JSONObject()
                    .put("type", "object")
                    .put("properties", props)
                    .put("required", required)
                    .put("additionalProperties", false)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to build HS device info output schema", ex);
        }
    }

    @NonNull
    private static String safeMessage(@NonNull Throwable error) {
        String message = error.getMessage();
        return (message == null || message.isBlank()) ? error.getClass().getSimpleName() : message;
    }
}
