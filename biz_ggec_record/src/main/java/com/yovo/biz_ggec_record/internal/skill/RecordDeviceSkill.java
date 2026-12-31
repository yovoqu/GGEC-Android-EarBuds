package com.yovo.biz_ggec_record.internal.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.model.RecordAiSessionState;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * AI 吊坠（{@code biz_ggec_record}）标准 {@link DeviceSkill} 实现：
 * <ul>
 *   <li>封装设备简介、支持能力描述与标准化操作输入/输出契约；</li>
 *   <li>支持实时拍照（{@value #OP_TAKE_PHOTO}）、设备状态查询（{@value #OP_GET_DEVICE_INFO}）
 *       与霍尔滑盖检测开关设置（{@value #OP_SET_HALL_DETECTION}）；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛与单次回调；</li>
 *   <li>所有底层 BLE 协议、帧复用、载荷大小校验与错误语义均收敛在本模块内部。</li>
 * </ul>
 */
public final class RecordDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-ai-pendant";
    public static final String OP_TAKE_PHOTO = "pendant_take_photo";
    public static final String OP_GET_DEVICE_INFO = "pendant_get_device_info";
    public static final String OP_SET_HALL_DETECTION = "pendant_set_hall_detection";
    public static final String OP_SET_TOUCH_DETECTION = "pendant_set_touch_detection";
    public static final int DEFAULT_MAX_PHOTO_BYTES = 2 * 1024 * 1024;
    private static final long LIVE_DEVICE_INFO_REFRESH_TIMEOUT_MS = 1_500L;
    private static final ScheduledExecutorService REFRESH_TIMEOUT_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "record-device-info-timeout");
                t.setDaemon(true);
                return t;
            });

    private static final String SET_HALL_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"true to enable Hall slide-cover detection, false to disable\"}"
                    + "},\"required\":[\"enabled\"],\"additionalProperties\":false}";

    private static final String SET_TOUCH_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"true to enable touch long-press detection, false to disable\"}"
                    + "},\"required\":[\"enabled\"],\"additionalProperties\":false}";

    private static final List<DeviceSkillOperation> OPERATIONS = List.of(
            DeviceSkillOperation.mediaCapture(
                    OP_TAKE_PHOTO,
                    "AI 吊坠拍照",
                    "Capture or retrieve a fresh real-time photo from the connected wearable AI Pendant camera so you can see what is in front of the user.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                    true,
                    12_000L),
            DeviceSkillOperation.get(
                    OP_GET_DEVICE_INFO,
                    "查询 AI 吊坠状态",
                    "Get the connected AI Pendant's real-time status: battery level, charging state, firmware/build version, storage usage, Hall slide-cover state, AV stream state, and AI switch state.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA),
            DeviceSkillOperation.set(
                    OP_SET_HALL_DETECTION,
                    "设置霍尔检测开关",
                    "Enable or disable Hall magnetic slide-cover detection on the connected AI Pendant.",
                    SET_HALL_SCHEMA),
            DeviceSkillOperation.set(
                    OP_SET_TOUCH_DETECTION,
                    "设置触摸检测开关",
                    "Enable or disable touch long-press detection on the connected AI Pendant.",
                    SET_TOUCH_SCHEMA)
    );

    private final YoRecordClient client;
    private final int maxPhotoBytes;
    private final DeviceSkillExecutionGuard executionGuard;

    public RecordDeviceSkill(@NonNull YoRecordClient client) {
        this(client, DEFAULT_MAX_PHOTO_BYTES, DeviceSkillExecutionGuard.shared());
    }

    public RecordDeviceSkill(
            @NonNull YoRecordClient client,
            int maxPhotoBytes,
            @NonNull DeviceSkillExecutionGuard executionGuard) {
        this.client = Objects.requireNonNull(client, "client");
        if (maxPhotoBytes <= 0) {
            throw new IllegalArgumentException("maxPhotoBytes must be positive: " + maxPhotoBytes);
        }
        this.maxPhotoBytes = maxPhotoBytes;
        this.executionGuard = Objects.requireNonNull(executionGuard, "executionGuard");
    }

    @NonNull
    @Override
    public DeviceSkillDescriptor describe() {
        RecordDeviceInfo info = client.deviceInfo();
        String modelId = info.model().isBlank() ? "CG01" : info.model();
        String displayName = info.btName().isBlank() ? "AI 吊坠" : info.btName();
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "wearable_pendant",
                displayName,
                modelId,
                "穿戴式多模态 AI 吊坠，具备第一视角摄像头拍照、实时音视频流感知、电量/存储/滑盖状态查询与霍尔检测控制能力。",
                List.of(
                        "实时拍照（复用 AV 流或空闲瞬态取帧），帮助理解用户眼前画面",
                        "查询吊坠电量、充电状态、存储空间、滑盖状态、AV 流状态与 AI 开关",
                        "开启或关闭霍尔磁吸滑盖检测开关"
                ),
                List.of(
                        "当用户询问「帮我看看前面是什么」「拍张照」「这是什么」等涉及眼前画面的问题时，直接调用 " + OP_TAKE_PHOTO + "。",
                        "当用户询问吊坠电量、充电、剩余存储或设备状态时，调用 " + OP_GET_DEVICE_INFO + " 获取真实数据，不要猜测。",
                        "若拍照返回 CAMERA_COVERED，简短温和地提示用户滑开吊坠镜头盖即可。"
                ),
                OPERATIONS);
    }

    @Override
    public boolean isAvailable() {
        return client.isReady();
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
            if (!client.isReady()) {
                guarded.accept(DeviceSkillResult.error(
                        "DEVICE_NOT_CONNECTED", "AI Pendant is not connected or ready."));
                return;
            }
            switch (operationName) {
                case OP_TAKE_PHOTO -> executeTakePhoto(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                case OP_SET_HALL_DETECTION -> executeSetHallDetection(argumentsJson, guarded);
                case OP_SET_TOUCH_DETECTION -> executeSetTouchDetection(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(
                        "UNSUPPORTED_OPERATION", "Unsupported AI Pendant operation: " + operationName));
            }
        });
    }

    private void executeTakePhoto(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_TAKE_PHOTO, argumentsJson, callback)) {
            return;
        }
        client.captureLatestPhoto(new YoRecordClient.RecordPhotoCallback() {
            @Override
            public void onPhoto(@NonNull byte[] jpegBytes, long capturedAtMs) {
                if (jpegBytes.length == 0) {
                    callback.accept(DeviceSkillResult.error("INVALID_PHOTO", "Captured JPEG payload is empty."));
                    return;
                }
                if (jpegBytes.length > maxPhotoBytes) {
                    callback.accept(DeviceSkillResult.error(
                            "PHOTO_TOO_LARGE",
                            "Captured JPEG payload (" + jpegBytes.length
                                    + " bytes) exceeds maximum limit of " + maxPhotoBytes + " bytes."));
                    return;
                }
                try {
                    String json = new JSONObject()
                            .put("ok", true)
                            .put("operation", OP_TAKE_PHOTO)
                            .put("capturedAtMs", capturedAtMs)
                            .put("imageBytes", jpegBytes.length)
                            .put("note", "Latest real-time photo from the AI Pendant camera is attached.")
                            .toString();
                    callback.accept(DeviceSkillResult.okWithImage(json, jpegBytes, "image/jpeg"));
                } catch (JSONException ex) {
                    callback.accept(DeviceSkillResult.okWithImage(
                            "{\"ok\":true,\"capturedAtMs\":" + capturedAtMs + "}", jpegBytes, "image/jpeg"));
                }
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
                callback.accept(DeviceSkillResult.error(failure.name(), detail));
            }
        });
    }

    private void executeGetDeviceInfo(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (!validateEmptyArguments(OP_GET_DEVICE_INFO, argumentsJson, callback)) {
            return;
        }
        AtomicBoolean finished = new AtomicBoolean(false);
        ScheduledFuture<?> fallbackTimer = REFRESH_TIMEOUT_SCHEDULER.schedule(() -> {
            if (finished.compareAndSet(false, true)) {
                emitDeviceInfoSnapshot(false, callback);
            }
        }, LIVE_DEVICE_INFO_REFRESH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        try {
            client.fetchDeviceInfo(outcome -> {
                fallbackTimer.cancel(false);
                if (finished.compareAndSet(false, true)) {
                    boolean refreshed = outcome instanceof RecordControl.Outcome.Ok<Void>;
                    emitDeviceInfoSnapshot(refreshed, callback);
                }
            });
        } catch (RuntimeException ex) {
            fallbackTimer.cancel(false);
            if (finished.compareAndSet(false, true)) {
                emitDeviceInfoSnapshot(false, callback);
            }
        }
    }

    private void emitDeviceInfoSnapshot(
            boolean liveRefreshed,
            @NonNull Consumer<DeviceSkillResult> callback) {
        RecordDeviceInfo info = client.deviceInfo();
        RecordAvStatus av = client.avStatus();
        RecordAiSessionState ai = client.aiSessionState();
        boolean avActive = av.status() == 1 || av.status() == 2;
        boolean videoActive = avActive && av.avType() == 0;
        boolean batteryAvailable = info.battery() >= 0;
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("deviceType", "ai_pendant");
            root.put("model", info.model().isBlank() ? "CG01" : info.model());
            root.put("bluetoothName", info.btName());
            root.put("connected", client.isReady());
            root.put("liveRefreshed", liveRefreshed);
            root.put("batteryAvailable", batteryAvailable);
            root.put("batteryPercent", batteryAvailable ? info.battery() : JSONObject.NULL);
            root.put("charging", info.charger() >= 0 ? (info.charger() > 0) : JSONObject.NULL);
            root.put("firmware", info.firmware());
            root.put("buildNo", info.buildNo());
            root.put("hallDetectionEnabled", info.hallDetection() >= 0 ? (info.hallDetection() > 0) : JSONObject.NULL);
            root.put("touchDetectionEnabled", info.touchDetection() >= 0 ? (info.touchDetection() > 0) : JSONObject.NULL);
            root.put("cameraCoverOpen", info.hallStatus() >= 0 ? info.isCameraCoverOpen() : JSONObject.NULL);
            root.put("hallSlideStatus", info.hallStatus() >= 0 ? info.hallStatus() : JSONObject.NULL);
            root.put("storageTotalMb", info.storageTotalMb());
            root.put("storageUsedMb", info.storageUsedMb());
            root.put("storageFreeMb", info.storageFreeMb());
            root.put("avStreamActive", avActive);
            root.put("avVideoActive", videoActive);
            root.put("aiSwitchEnabled", ai.aiEnabled() >= 0 ? (ai.aiEnabled() > 0) : JSONObject.NULL);
            callback.accept(DeviceSkillResult.ok(root.toString()));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error("SERIALIZE_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to encode device info"));
        }
    }

    private void executeSetHallDetection(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        executeSetToggleCapability(
                RecordDevice.Capability.HALL_DETECTION,
                "hall_detection",
                "Hall detection",
                argumentsJson,
                callback);
    }

    private void executeSetTouchDetection(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        executeSetToggleCapability(
                RecordDevice.Capability.TOUCH_DETECTION,
                "touch_detection",
                "Touch detection",
                argumentsJson,
                callback);
    }

    private void executeSetToggleCapability(
            @NonNull RecordDevice.Capability capability,
            @NonNull String settingKey,
            @NonNull String settingLabel,
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS", "Boolean field 'enabled' is required."));
            return;
        }
        JSONObject obj;
        try {
            obj = new JSONObject(argumentsJson);
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(
                    "INVALID_ARGUMENTS",
                    "Malformed JSON arguments: " + safeMessage(ex)));
            return;
        }
        Boolean enabled = parseEnabledFlag(obj);
        if (enabled == null) {
            callback.accept(DeviceSkillResult.error("INVALID_ARGUMENTS", "Boolean field 'enabled' is required."));
            return;
        }
        client.write(capability, new RecordControl.Value.Toggle(enabled), outcome -> {
            if (outcome instanceof RecordControl.Outcome.Ok<Void>) {
                try {
                    String json = new JSONObject()
                            .put("ok", true)
                            .put("setting", settingKey)
                            .put("enabled", enabled)
                            .toString();
                    callback.accept(DeviceSkillResult.ok(json));
                } catch (JSONException ex) {
                    callback.accept(DeviceSkillResult.ok(
                            "{\"ok\":true,\"setting\":\"" + settingKey + "\",\"enabled\":" + enabled + "}"));
                }
            } else if (outcome instanceof RecordControl.Outcome.Err<Void> err) {
                callback.accept(DeviceSkillResult.error(err.failure().name(),
                        "Failed to update " + settingLabel + ": " + err.failure().name()));
            }
        });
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
                    "INVALID_ARGUMENTS",
                    "Malformed JSON arguments: " + safeMessage(ex)));
            return false;
        }
    }

    @Nullable
    private static Boolean parseEnabledFlag(@NonNull JSONObject obj) {
        if (!obj.has("enabled") || obj.isNull("enabled")) {
            return null;
        }
        Object raw = obj.opt("enabled");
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
    private static String safeMessage(@NonNull Throwable error) {
        String message = error.getMessage();
        return (message == null || message.isBlank()) ? error.getClass().getSimpleName() : message;
    }
}
