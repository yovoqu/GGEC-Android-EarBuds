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
import com.yovo.lib_device_skill.DeviceSkillError;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillMediaAttachment;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * AI 吊坠（{@code biz_ggec_record}）标准 {@link DeviceSkill} 实现：
 * <ul>
 *   <li>封装设备简介、支持能力描述与标准化输入/输出 JSON Schema 契约；</li>
 *   <li>支持临时实时画面拍照（{@value #OP_TAKE_PHOTO}）、设备状态查询（{@value #OP_GET_DEVICE_INFO}）、
 *       霍尔滑盖检测开关设置（{@value #OP_SET_HALL_DETECTION}）与触摸检测开关设置（{@value #OP_SET_TOUCH_DETECTION}）；</li>
 *   <li>执行过程统一由 {@link DeviceSkillExecutionGuard} 保障超时收敛、单次回调与共享定时调度，无额外线程泄漏；</li>
 *   <li>所有底层 BLE 协议、帧复用、载荷大小校验与结构化错误恢复指引均收敛在本模块内部。</li>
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

    private static final String TAKE_PHOTO_HINT =
            "仅采集本轮临时画面供视觉识别，不保存到手机相册或设备存储；若返回 CAMERA_COVERED/DEVICE_NOT_CONNECTED/BUSY_* 严禁重试或猜测画面，直接简短提示用户处理。";

    private static final String GET_DEVICE_INFO_HINT =
            "查询吊坠电量、充电、滑盖、触摸检测、存储与音视频状态；字段为 null 表示设备暂未上报，严禁猜测或编造数值。";

    private static final String SET_HALL_HINT =
            "开启或关闭吊坠霍尔磁吸滑盖检测开关，必须显式传入布尔值 enabled，完成后用一句话确认结果。";

    private static final String SET_TOUCH_HINT =
            "开启或关闭吊坠触摸长按检测开关，必须显式传入布尔值 enabled，完成后用一句话确认结果。";

    private static final String TAKE_PHOTO_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"capturedAtMs\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Unix epoch timestamp in milliseconds when the live JPEG frame was captured.\"},"
                    + "\"imageBytes\":{\"type\":\"integer\",\"minimum\":1,\"description\":\"Byte size of the attached live JPEG snapshot.\"},"
                    + "\"savedToGallery\":{\"type\":\"boolean\",\"const\":false,\"description\":\"Always false; photos captured by this tool are never saved to the phone gallery or album.\"},"
                    + "\"savedToDeviceStorage\":{\"type\":\"boolean\",\"const\":false,\"description\":\"Always false; photos captured by this tool are never saved to AI Pendant flash storage.\"},"
                    + "\"retention\":{\"type\":\"string\",\"enum\":[\"ephemeral_turn_only\"],\"description\":\"Retention policy of the snapshot; always ephemeral_turn_only for visual inspection in the current turn.\"}"
                    + "},\"required\":[\"capturedAtMs\",\"imageBytes\",\"savedToGallery\",\"savedToDeviceStorage\",\"retention\"],\"additionalProperties\":false}";

    private static final String GET_DEVICE_INFO_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"deviceType\":{\"type\":\"string\",\"const\":\"ai_pendant\",\"description\":\"Fixed device type identifier.\"},"
                    + "\"model\":{\"type\":\"string\",\"description\":\"AI Pendant hardware model identifier (e.g. CG01).\"},"
                    + "\"bluetoothName\":{\"type\":\"string\",\"description\":\"Bluetooth advertised name of the AI Pendant; empty string if not reported.\"},"
                    + "\"connected\":{\"type\":\"boolean\",\"description\":\"Whether the AI Pendant protocol channel is currently ready.\"},"
                    + "\"liveRefreshed\":{\"type\":\"boolean\",\"description\":\"true if live BLE refresh succeeded before returning; false if cached snapshot was returned.\"},"
                    + "\"batteryAvailable\":{\"type\":\"boolean\",\"description\":\"Whether a valid battery percentage has been reported.\"},"
                    + "\"batteryPercent\":{\"type\":[\"integer\",\"null\"],\"minimum\":0,\"maximum\":100,\"description\":\"Battery level percentage (0-100), or null when not yet reported by the device.\"},"
                    + "\"charging\":{\"type\":[\"boolean\",\"null\"],\"description\":\"Whether the pendant is charging, or null when charger status has not been reported.\"},"
                    + "\"firmware\":{\"type\":\"string\",\"description\":\"Firmware version string; empty string if not reported.\"},"
                    + "\"buildNo\":{\"type\":\"string\",\"description\":\"Firmware build identifier; empty string if not reported.\"},"
                    + "\"hallDetectionEnabled\":{\"type\":[\"boolean\",\"null\"],\"description\":\"Whether Hall magnetic slide-cover detection is enabled, or null when not reported.\"},"
                    + "\"touchDetectionEnabled\":{\"type\":[\"boolean\",\"null\"],\"description\":\"Whether touch long-press detection is enabled, or null when not reported.\"},"
                    + "\"cameraCoverOpen\":{\"type\":[\"boolean\",\"null\"],\"description\":\"true when the camera slide cover is open, false when covered, or null when unknown.\"},"
                    + "\"hallSlideStatus\":{\"type\":[\"integer\",\"null\"],\"description\":\"Raw Hall slide status code from firmware, or null when not reported.\"},"
                    + "\"storageTotalMb\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Total device storage in MB (0 if not reported).\"},"
                    + "\"storageUsedMb\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Used device storage in MB (0 if not reported).\"},"
                    + "\"storageFreeMb\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Free device storage in MB (0 if not reported).\"},"
                    + "\"avStreamActive\":{\"type\":\"boolean\",\"description\":\"Whether an AV stream session is currently active.\"},"
                    + "\"avVideoActive\":{\"type\":\"boolean\",\"description\":\"Whether video capture is active inside the current AV stream.\"},"
                    + "\"aiSwitchEnabled\":{\"type\":[\"boolean\",\"null\"],\"description\":\"Whether the pendant AI switch is enabled, or null when not reported.\"}"
                    + "},\"required\":[\"deviceType\",\"model\",\"bluetoothName\",\"connected\",\"liveRefreshed\","
                    + "\"batteryAvailable\",\"batteryPercent\",\"charging\",\"firmware\",\"buildNo\","
                    + "\"hallDetectionEnabled\",\"touchDetectionEnabled\",\"cameraCoverOpen\",\"hallSlideStatus\","
                    + "\"storageTotalMb\",\"storageUsedMb\",\"storageFreeMb\",\"avStreamActive\",\"avVideoActive\",\"aiSwitchEnabled\"],"
                    + "\"additionalProperties\":false}";

    private static final String SET_HALL_INPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"true to enable Hall slide-cover detection, false to disable.\"}"
                    + "},\"required\":[\"enabled\"],\"additionalProperties\":false}";

    private static final String SET_HALL_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"setting\":{\"type\":\"string\",\"const\":\"hall_detection\",\"description\":\"Setting key updated on the AI Pendant.\"},"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"Confirmed ON/OFF state after the update.\"}"
                    + "},\"required\":[\"setting\",\"enabled\"],\"additionalProperties\":false}";

    private static final String SET_TOUCH_INPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"true to enable touch long-press detection, false to disable.\"}"
                    + "},\"required\":[\"enabled\"],\"additionalProperties\":false}";

    private static final String SET_TOUCH_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"setting\":{\"type\":\"string\",\"const\":\"touch_detection\",\"description\":\"Setting key updated on the AI Pendant.\"},"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"Confirmed ON/OFF state after the update.\"}"
                    + "},\"required\":[\"setting\",\"enabled\"],\"additionalProperties\":false}";

    private static final List<DeviceSkillOperation> OPERATIONS = List.of(
            DeviceSkillOperation.mediaCapture(
                    OP_TAKE_PHOTO,
                    "拍摄照片",
                    "Capture a temporary in-memory live camera snapshot from the connected wearable AI Pendant strictly for visual inspection in the current turn. Does NOT save a photo to the phone gallery/album or device storage. Requires the lens slide cover to be open and no active local meeting recording.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                    TAKE_PHOTO_OUTPUT_SCHEMA,
                    TAKE_PHOTO_HINT,
                    true,
                    12_000L),
            DeviceSkillOperation.get(
                    OP_GET_DEVICE_INFO,
                    "查询吊坠状态",
                    "Get the connected AI Pendant's real-time status (refreshes live over BLE with bounded fallback to cached state), including battery level, charging state, firmware/build versions, Hall slide-cover state, touch detection switch, storage usage in MB, AV stream state, and AI switch state. Nullable fields are null when not yet reported by the device.",
                    DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                    GET_DEVICE_INFO_OUTPUT_SCHEMA,
                    GET_DEVICE_INFO_HINT),
            DeviceSkillOperation.set(
                    OP_SET_HALL_DETECTION,
                    "设置滑盖检测",
                    "Enable or disable Hall magnetic slide-cover detection on the connected AI Pendant.",
                    SET_HALL_INPUT_SCHEMA,
                    SET_HALL_OUTPUT_SCHEMA,
                    SET_HALL_HINT),
            DeviceSkillOperation.set(
                    OP_SET_TOUCH_DETECTION,
                    "设置触摸检测",
                    "Enable or disable touch long-press detection on the connected AI Pendant.",
                    SET_TOUCH_INPUT_SCHEMA,
                    SET_TOUCH_OUTPUT_SCHEMA,
                    SET_TOUCH_HINT)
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
        String displayName = info.btName().trim();
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "wearable_pendant",
                displayName,
                modelId,
                "穿戴式多模态 AI 吊坠，具备第一视角临时画面采集、电量/存储/滑盖状态查询，以及霍尔滑盖检测与触摸长按检测开关控制能力。",
                List.of(
                        "采集本轮临时实时画面供视觉识别（不保存到手机相册或设备存储）",
                        "查询吊坠电量、充电状态、存储空间、滑盖状态、触摸检测、AV 流状态与 AI 开关",
                        "开启或关闭霍尔磁吸滑盖检测开关（" + OP_SET_HALL_DETECTION + "）",
                        "开启或关闭触摸长按检测开关（" + OP_SET_TOUCH_DETECTION + "）"
                ),
                List.of(
                        "当用户询问「帮我看看前面是什么」「拍张照看看」「这是什么」等涉及眼前画面的问题时，调用 " + OP_TAKE_PHOTO + "；切勿声称已保存到手机相册或设备存储。",
                        "若 " + OP_TAKE_PHOTO + " 返回 CAMERA_COVERED、DEVICE_NOT_CONNECTED 或 BUSY_* 错误，严禁重试或猜测画面，直接简短提示用户处理。",
                        "当用户询问吊坠电量、充电、剩余存储或设备状态时，调用 " + OP_GET_DEVICE_INFO + " 获取真实数据，字段为 null 时明确说明暂未上报。"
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
                String guidance = OP_TAKE_PHOTO.equals(operationName)
                        ? "Tell the user the AI Pendant is disconnected and ask them to reconnect it before taking a photo. Do NOT pretend a photo was taken."
                        : "Tell the user the AI Pendant is disconnected and ask them to reconnect it before trying again.";
                guarded.accept(DeviceSkillResult.error(DeviceSkillError.disconnected(
                        "DEVICE_NOT_CONNECTED",
                        "AI Pendant is not connected or ready.",
                        guidance)));
                return;
            }
            switch (operationName) {
                case OP_TAKE_PHOTO -> executeTakePhoto(argumentsJson, guarded);
                case OP_GET_DEVICE_INFO -> executeGetDeviceInfo(argumentsJson, guarded);
                case OP_SET_HALL_DETECTION -> executeSetHallDetection(argumentsJson, guarded);
                case OP_SET_TOUCH_DETECTION -> executeSetTouchDetection(argumentsJson, guarded);
                default -> guarded.accept(DeviceSkillResult.error(DeviceSkillError.unsupported(
                        "UNSUPPORTED_OPERATION",
                        "Unsupported AI Pendant operation: " + operationName,
                        "Do not retry this unsupported operation; inform the user that the AI Pendant does not support it.")));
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
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                            "INVALID_PHOTO",
                            "Captured JPEG payload is empty.",
                            "Tell the user the AI Pendant returned an empty image and ask them to try again. Do NOT guess the scene.")));
                    return;
                }
                if (jpegBytes.length > maxPhotoBytes) {
                    callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                            "PHOTO_TOO_LARGE",
                            "Captured JPEG payload (" + jpegBytes.length
                                    + " bytes) exceeds maximum limit of " + maxPhotoBytes + " bytes.",
                            "Tell the user the captured image exceeded the transfer size limit and ask them to try again.")));
                    return;
                }
                String json = buildTakePhotoJson(capturedAtMs, jpegBytes.length);
                DeviceSkillMediaAttachment attachment = new DeviceSkillMediaAttachment(
                        "image/jpeg",
                        jpegBytes,
                        capturedAtMs,
                        false,
                        "Live AI Pendant camera snapshot");
                callback.accept(DeviceSkillResult.okWithAttachments(
                        json,
                        List.of(attachment),
                        "Inspect the attached live camera snapshot and answer directly. Do NOT say the photo was saved to the phone album/gallery or device storage.",
                        "已获取 AI 吊坠实时画面（" + jpegBytes.length + " 字节，仅本轮视觉识别，未保存至相册）"));
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
                callback.accept(DeviceSkillResult.error(mapPhotoFailure(failure, detail)));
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
        ScheduledFuture<?> fallbackTimer = executionGuard.schedule(() -> {
            if (finished.compareAndSet(false, true)) {
                emitDeviceInfoSnapshot(false, callback);
            }
        }, LIVE_DEVICE_INFO_REFRESH_TIMEOUT_MS);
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
            String batterySummary = batteryAvailable ? ("电量 " + info.battery() + "%") : "电量暂未上报";
            String coverSummary = info.hallStatus() < 0
                    ? "滑盖状态未知"
                    : (info.isCameraCoverOpen() ? "镜头盖已打开" : "镜头盖已关闭");
            callback.accept(DeviceSkillResult.ok(
                    root.toString(),
                    "Report only the actual non-null fields from the AI Pendant status. If any field is null, state that it has not been reported yet instead of guessing.",
                    "AI 吊坠状态：" + batterySummary + "，" + coverSummary));
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                    "INTERNAL",
                    ex.getMessage() != null ? ex.getMessage() : "Failed to encode device info",
                    "Inform the user that the AI Pendant status could not be formatted right now.")));
        }
    }

    private void executeSetHallDetection(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        executeSetToggleCapability(
                RecordDevice.Capability.HALL_DETECTION,
                "hall_detection",
                "滑盖检测",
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
                "触摸检测",
                "Touch detection",
                argumentsJson,
                callback);
    }

    private void executeSetToggleCapability(
            @NonNull RecordDevice.Capability capability,
            @NonNull String settingKey,
            @NonNull String settingTitleCn,
            @NonNull String settingLabel,
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Boolean field 'enabled' is required.")));
            return;
        }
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
            if (!"enabled".equals(key)) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Unexpected argument '" + key + "'; only boolean field 'enabled' is allowed.")));
                return;
            }
        }
        Boolean enabled = parseEnabledFlag(obj);
        if (enabled == null) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Boolean field 'enabled' is required.")));
            return;
        }
        boolean desired = enabled;
        client.write(capability, new RecordControl.Value.Toggle(desired), outcome -> {
            if (outcome instanceof RecordControl.Outcome.Ok<Void>) {
                String json = buildToggleJson(settingKey, desired);
                String summary = (desired ? "已开启" : "已关闭") + " AI 吊坠" + settingTitleCn;
                callback.accept(DeviceSkillResult.ok(
                        json,
                        "Confirm concisely that the AI Pendant " + settingLabel + " setting is now "
                                + (desired ? "enabled" : "disabled") + ".",
                        summary));
            } else if (outcome instanceof RecordControl.Outcome.Err<Void> err) {
                callback.accept(DeviceSkillResult.error(mapControlFailure(err.failure(), settingLabel)));
            }
        });
    }

    @NonNull
    private static DeviceSkillError mapPhotoFailure(
            @NonNull RecordPhotoFailure failure,
            @Nullable String detail) {
        String msg = (detail == null || detail.isBlank()) ? failure.name() : detail.trim();
        return switch (failure) {
            case NOT_CONNECTED -> DeviceSkillError.disconnected(
                    "DEVICE_NOT_CONNECTED",
                    msg,
                    "Tell the user the AI Pendant is disconnected and ask them to reconnect it before taking a photo. Do NOT pretend a photo was taken.");
            case CAMERA_COVERED -> DeviceSkillError.precondition(
                    "CAMERA_COVERED",
                    msg,
                    "Tell the user the AI Pendant lens cover is currently closed and ask them to slide it open before trying again. Do NOT retry or guess the scene.");
            case BUSY_MEETING_RECORD -> DeviceSkillError.deviceBusy(
                    "BUSY_MEETING_RECORD",
                    msg,
                    "Tell the user the AI Pendant is currently recording a meeting and cannot capture a photo right now.");
            case BUSY_AUDIO_SESSION -> DeviceSkillError.deviceBusy(
                    "BUSY_AUDIO_SESSION",
                    msg,
                    "Tell the user the AI Pendant audio channel is busy and ask them to try again shortly.");
            case TIMEOUT -> DeviceSkillError.transientError(
                    "TIMEOUT",
                    false,
                    msg,
                    "Tell the user the AI Pendant camera timed out and ask them to check the device and try again.");
            case FAILED -> DeviceSkillError.internal(
                    "FAILED",
                    msg,
                    "Tell the user the AI Pendant failed to capture a photo and ask them to check the device before trying again. Do NOT guess the scene.");
        };
    }

    @NonNull
    private static DeviceSkillError mapControlFailure(
            @NonNull RecordControl.Failure failure,
            @NonNull String settingLabel) {
        String msg = "Failed to update " + settingLabel + ": " + failure.name();
        return switch (failure) {
            case NOT_READY, DISCONNECTED -> DeviceSkillError.disconnected(
                    "DEVICE_NOT_CONNECTED",
                    msg,
                    "Tell the user the AI Pendant is disconnected and ask them to reconnect it before updating settings.");
            case UNSUPPORTED_CAPABILITY -> DeviceSkillError.unsupported(
                    "UNSUPPORTED",
                    msg,
                    "Inform the user that this AI Pendant does not support changing " + settingLabel + ".");
            case TIMEOUT -> DeviceSkillError.transientError(
                    "TIMEOUT",
                    false,
                    msg,
                    "Tell the user updating " + settingLabel + " timed out and ask them to try again.");
            case REJECTED -> DeviceSkillError.precondition(
                    "REJECTED",
                    msg,
                    "Tell the user the AI Pendant rejected the " + settingLabel + " update right now.");
            case DEVICE_ERROR, INTERNAL_ERROR -> DeviceSkillError.internal(
                    "INTERNAL",
                    msg,
                    "Inform the user that updating " + settingLabel + " failed due to a device error.");
        };
    }

    @NonNull
    private static String buildTakePhotoJson(long capturedAtMs, int imageBytes) {
        try {
            return new JSONObject()
                    .put("capturedAtMs", capturedAtMs)
                    .put("imageBytes", imageBytes)
                    .put("savedToGallery", false)
                    .put("savedToDeviceStorage", false)
                    .put("retention", "ephemeral_turn_only")
                    .toString();
        } catch (JSONException ex) {
            return "{\"capturedAtMs\":" + capturedAtMs
                    + ",\"imageBytes\":" + imageBytes
                    + ",\"savedToGallery\":false"
                    + ",\"savedToDeviceStorage\":false"
                    + ",\"retention\":\"ephemeral_turn_only\"}";
        }
    }

    @NonNull
    private static String buildToggleJson(@NonNull String settingKey, boolean enabled) {
        try {
            return new JSONObject()
                    .put("setting", settingKey)
                    .put("enabled", enabled)
                    .toString();
        } catch (JSONException ex) {
            return "{\"setting\":\"" + settingKey + "\",\"enabled\":" + enabled + "}";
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
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Malformed JSON arguments: " + safeMessage(ex))));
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
