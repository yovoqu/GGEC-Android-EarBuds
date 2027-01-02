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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Standard {@link DeviceSkill} implementation for the AI Pendant ({@code biz_ggec_record}):
 * <ul>
 *   <li>Declares device metadata, capability highlights, and strict input/output JSON Schema contracts;</li>
 *   <li>Supports live camera frame acquisition ({@value #OP_GET_CAMERA_IMAGE}), device status queries
 *       ({@value #OP_GET_DEVICE_INFO}), Hall slide-cover detection toggles ({@value #OP_SET_HALL_DETECTION}),
 *       and touch long-press detection toggles ({@value #OP_SET_TOUCH_DETECTION});</li>
 *   <li>Uses {@link DeviceSkillExecutionGuard} for bounded timeouts, single-delivery callbacks, and shared scheduling;</li>
 *   <li>Encapsulates BLE protocol commands, stream frame reuse, payload size validation, and structured error guidance.</li>
 * </ul>
 */
public final class RecordDeviceSkill implements DeviceSkill {

    public static final String SKILL_ID = "device-ai-pendant";
    public static final String OP_GET_CAMERA_IMAGE = "get_camera_image";
    public static final String OP_GET_DEVICE_INFO = "pendant_get_device_info";
    public static final String OP_SET_HALL_DETECTION = "pendant_set_hall_detection";
    public static final String OP_SET_TOUCH_DETECTION = "pendant_set_touch_detection";
    public static final int DEFAULT_MAX_PHOTO_BYTES = 2 * 1024 * 1024;
    public static final long DEFAULT_MAX_AGE_MS = 3_000L;
    public static final long MIN_MAX_AGE_MS = 500L;
    public static final long MAX_MAX_AGE_MS = 10_000L;
    private static final long LIVE_DEVICE_INFO_REFRESH_TIMEOUT_MS = 1_500L;
    private static final AtomicLong IMAGE_REF_SEQ = new AtomicLong(0L);

    private static final String GET_CAMERA_IMAGE_HINT =
            "Read-only capture: acquire an ephemeral live camera frame with image_ref_id for visual inspection in the current turn; never writes to persistent storage. "
                    + "Use freshness_mode='prefer_recent' (default) to reuse a fresh stream frame, or 'fresh_capture' when the user adjusted the camera or requested a new frame. "
                    + "If CAMERA_COVERED, DEVICE_NOT_CONNECTED, or BUSY_* is returned, do NOT retry or guess the scene; briefly guide the user.";

    private static final String GET_DEVICE_INFO_HINT =
            "Query AI Pendant battery, charging state, slide-cover status, touch detection, storage, and AV stream status. "
                    + "Null fields mean not yet reported by the device; never guess or fabricate values.";

    private static final String SET_HALL_HINT =
            "Enable or disable AI Pendant Hall magnetic slide-cover detection. Must pass boolean 'enabled', then confirm the result concisely.";

    private static final String SET_TOUCH_HINT =
            "Enable or disable AI Pendant touch long-press detection. Must pass boolean 'enabled', then confirm the result concisely.";

    private static final String GET_CAMERA_IMAGE_INPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"freshness_mode\":{\"type\":\"string\",\"enum\":[\"prefer_recent\",\"fresh_capture\"],"
                    + "\"description\":\"Use 'prefer_recent' (default) to reuse a fresh frame from the active stream for lowest latency, or 'fresh_capture' when the user explicitly adjusted the camera or asked for a brand-new frame.\"},"
                    + "\"max_age_ms\":{\"type\":\"integer\",\"minimum\":500,\"maximum\":10000,"
                    + "\"description\":\"Maximum acceptable age in milliseconds when reusing a cached stream frame. Defaults to 3000.\"},"
                    + "\"reason\":{\"type\":\"string\","
                    + "\"description\":\"Brief English purpose of visual inspection (e.g., 'identify object in front of user', 'read foreign text on menu').\"}"
                    + "},\"additionalProperties\":false}";

    private static final String GET_CAMERA_IMAGE_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"image_ref_id\":{\"type\":\"string\",\"description\":\"Unique reference ID for the acquired camera frame in this session.\"},"
                    + "\"captured_at_ms\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Timestamp in milliseconds when the camera frame was captured.\"},"
                    + "\"frame_age_ms\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Age of the returned frame in milliseconds at acquisition time.\"},"
                    + "\"acquisition_source\":{\"type\":\"string\",\"enum\":[\"live_stream_cache\",\"on_demand_capture\"],\"description\":\"Whether the frame was reused from the active stream cache or captured on demand.\"},"
                    + "\"image_bytes\":{\"type\":\"integer\",\"minimum\":1,\"description\":\"Byte size of the attached JPEG frame.\"},"
                    + "\"saved_to_album\":{\"type\":\"boolean\",\"const\":false,\"description\":\"Always false; get_camera_image is a read-only capture that returns an ephemeral frame and never writes to persistent storage.\"}"
                    + "},\"required\":[\"image_ref_id\",\"captured_at_ms\",\"frame_age_ms\",\"acquisition_source\",\"image_bytes\",\"saved_to_album\"],\"additionalProperties\":false}";

    private static final String GET_DEVICE_INFO_OUTPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{"
                    + "\"deviceType\":{\"type\":\"string\",\"const\":\"ai_pendant\",\"description\":\"Fixed device type identifier.\"},"
                    + "\"model\":{\"type\":\"string\",\"description\":\"Hardware model identifier reported by the device; empty string if not reported.\"},"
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
                    OP_GET_CAMERA_IMAGE,
                    "获取摄像头画面",
                    "Read-only capture that acquires an ephemeral live camera frame (with image_ref_id) from the connected wearable AI Pendant for visual inspection in the current turn. Reuses the latest fresh frame from the continuous image stream when available and within max_age_ms; otherwise triggers an on-demand capture automatically. Never writes to persistent storage.",
                    GET_CAMERA_IMAGE_INPUT_SCHEMA,
                    GET_CAMERA_IMAGE_OUTPUT_SCHEMA,
                    GET_CAMERA_IMAGE_HINT,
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
        String modelId = info.model().trim();
        String displayName = info.btName().trim();
        return new DeviceSkillDescriptor(
                SKILL_ID,
                "wearable_pendant",
                displayName,
                modelId,
                "Wearable multimodal AI Pendant providing first-person live camera frame acquisition, battery/storage/slide-cover status queries, and Hall slide-cover and touch long-press detection toggles.",
                List.of(
                        "Acquire ephemeral live first-person camera frames with image_ref_id for read-only visual inspection via " + OP_GET_CAMERA_IMAGE + " (never writes to persistent storage)",
                        "Query pendant battery, charging state, storage usage, lens slide-cover status, touch detection, AV stream state, and AI switch via " + OP_GET_DEVICE_INFO,
                        "Enable or disable Hall magnetic slide-cover detection via " + OP_SET_HALL_DETECTION,
                        "Enable or disable touch long-press detection via " + OP_SET_TOUCH_DETECTION
                ),
                List.of(
                        "When the user asks what is in front of them, asks to look at something, or wants to identify objects or text in view, call " + OP_GET_CAMERA_IMAGE + ". This read-only capture returns an ephemeral frame with image_ref_id and never writes to persistent storage.",
                        "Use freshness_mode='prefer_recent' (default) to reuse a recent frame from the active stream at minimal latency, or freshness_mode='fresh_capture' when the user adjusted the camera or explicitly asked for a new frame.",
                        "If " + OP_GET_CAMERA_IMAGE + " returns CAMERA_COVERED, DEVICE_NOT_CONNECTED, or BUSY_* errors, do NOT retry or guess the scene; briefly tell the user how to resolve the hardware precondition.",
                        "When the user asks about pendant battery, charging, storage, or device status, call " + OP_GET_DEVICE_INFO + " and explicitly note any null field as not yet reported."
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
                String guidance = OP_GET_CAMERA_IMAGE.equals(operationName)
                        ? "Tell the user the AI Pendant is disconnected and ask them to reconnect it before acquiring a camera image. Do NOT pretend an image was captured."
                        : "Tell the user the AI Pendant is disconnected and ask them to reconnect it before trying again.";
                guarded.accept(DeviceSkillResult.error(DeviceSkillError.disconnected(
                        "DEVICE_NOT_CONNECTED",
                        "AI Pendant is not connected or ready.",
                        guidance)));
                return;
            }
            switch (operationName) {
                case OP_GET_CAMERA_IMAGE -> executeGetCameraImage(argumentsJson, guarded);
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

    private record CameraImageRequest(
            @NonNull YoRecordClient.CameraImageFreshness freshness,
            long maxAgeMs) {
    }

    @Nullable
    private static CameraImageRequest parseGetCameraImageArgs(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        YoRecordClient.CameraImageFreshness freshness = YoRecordClient.CameraImageFreshness.PREFER_RECENT;
        long maxAgeMs = DEFAULT_MAX_AGE_MS;
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new CameraImageRequest(freshness, maxAgeMs);
        }
        JSONObject obj;
        try {
            obj = new JSONObject(argumentsJson);
        } catch (JSONException ex) {
            callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                    "Malformed JSON arguments: " + safeMessage(ex))));
            return null;
        }
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!"freshness_mode".equals(key) && !"max_age_ms".equals(key) && !"reason".equals(key)) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Unexpected argument '" + key
                                + "'; allowed arguments are 'freshness_mode', 'max_age_ms', and 'reason'.")));
                return null;
            }
        }
        if (obj.has("freshness_mode") && !obj.isNull("freshness_mode")) {
            Object raw = obj.opt("freshness_mode");
            if (!(raw instanceof String mode)) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Field 'freshness_mode' must be 'prefer_recent' or 'fresh_capture'.")));
                return null;
            }
            if ("prefer_recent".equals(mode)) {
                freshness = YoRecordClient.CameraImageFreshness.PREFER_RECENT;
            } else if ("fresh_capture".equals(mode)) {
                freshness = YoRecordClient.CameraImageFreshness.FRESH_CAPTURE;
            } else {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Invalid 'freshness_mode': '" + mode
                                + "'; expected 'prefer_recent' or 'fresh_capture'.")));
                return null;
            }
        }
        if (obj.has("max_age_ms") && !obj.isNull("max_age_ms")) {
            Object raw = obj.opt("max_age_ms");
            if (!(raw instanceof Integer || raw instanceof Long)) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Field 'max_age_ms' must be an integer between "
                                + MIN_MAX_AGE_MS + " and " + MAX_MAX_AGE_MS + ".")));
                return null;
            }
            long parsedMaxAge = ((Number) raw).longValue();
            if (parsedMaxAge < MIN_MAX_AGE_MS || parsedMaxAge > MAX_MAX_AGE_MS) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Field 'max_age_ms' must be between "
                                + MIN_MAX_AGE_MS + " and " + MAX_MAX_AGE_MS + ", got " + parsedMaxAge + ".")));
                return null;
            }
            maxAgeMs = parsedMaxAge;
        }
        if (obj.has("reason") && !obj.isNull("reason")) {
            Object raw = obj.opt("reason");
            if (!(raw instanceof String)) {
                callback.accept(DeviceSkillResult.error(DeviceSkillError.validation(
                        "Field 'reason' must be a string.")));
                return null;
            }
        }
        return new CameraImageRequest(freshness, maxAgeMs);
    }

    private void executeGetCameraImage(
            @Nullable String argumentsJson,
            @NonNull Consumer<DeviceSkillResult> callback) {
        CameraImageRequest request = parseGetCameraImageArgs(argumentsJson, callback);
        if (request == null) {
            return;
        }
        client.acquireCameraImage(
                request.freshness(),
                request.maxAgeMs(),
                new YoRecordClient.CameraImageCallback() {
                    @Override
                    public void onImage(
                            @NonNull byte[] jpegBytes,
                            long capturedAtMs,
                            long frameAgeMs,
                            @NonNull YoRecordClient.CameraImageSource source) {
                        if (jpegBytes.length == 0) {
                            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                                    "INVALID_PHOTO",
                                    "Acquired JPEG payload is empty.",
                                    "Tell the user the AI Pendant returned an empty image and ask them to try again. Do NOT guess the scene.")));
                            return;
                        }
                        if (jpegBytes.length > maxPhotoBytes) {
                            callback.accept(DeviceSkillResult.error(DeviceSkillError.internal(
                                    "PHOTO_TOO_LARGE",
                                    "Acquired JPEG payload (" + jpegBytes.length
                                            + " bytes) exceeds maximum limit of " + maxPhotoBytes + " bytes.",
                                    "Tell the user the camera frame exceeded the transfer size limit and ask them to try again.")));
                            return;
                        }
                        long safeCapturedAtMs = Math.max(0L, capturedAtMs);
                        long safeFrameAgeMs = Math.max(0L, frameAgeMs);
                        String imageRefId = "cam_" + safeCapturedAtMs + "_" + IMAGE_REF_SEQ.incrementAndGet();
                        String sourceWire = toAcquisitionSourceWire(source);
                        String json = buildGetCameraImageJson(
                                imageRefId, safeCapturedAtMs, safeFrameAgeMs, sourceWire, jpegBytes.length);
                        DeviceSkillMediaAttachment attachment = new DeviceSkillMediaAttachment(
                                "image/jpeg",
                                jpegBytes,
                                safeCapturedAtMs,
                                false,
                                "Live AI Pendant camera frame (" + imageRefId + ")",
                                imageRefId);
                        String sourceLabelCn = source == YoRecordClient.CameraImageSource.LIVE_STREAM_CACHE
                                ? "实时流复用"
                                : "按需采集";
                        callback.accept(DeviceSkillResult.okWithAttachments(
                                json,
                                List.of(attachment),
                                "Inspect the attached ephemeral live camera frame (image_ref_id=" + imageRefId
                                        + ") and answer directly. Do NOT say the image was saved; this read-only capture never writes to persistent storage.",
                                "已获取 AI 吊坠实时画面（" + sourceLabelCn + "，" + jpegBytes.length + " 字节，未持久化存储）"));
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
        boolean avActive = client.isContinuousAvStreamActive();
        boolean videoActive = avActive && av.avType() == 0;
        boolean batteryAvailable = info.battery() >= 0;
        try {
            JSONObject root = new JSONObject();
            root.put("deviceType", "ai_pendant");
            root.put("model", info.model().trim());
            root.put("bluetoothName", info.btName().trim());
            root.put("connected", client.isReady());
            root.put("liveRefreshed", liveRefreshed);
            root.put("batteryAvailable", batteryAvailable);
            root.put("batteryPercent", batteryAvailable ? info.battery() : JSONObject.NULL);
            root.put("charging", info.charger() >= 0 ? (info.charger() > 0) : JSONObject.NULL);
            root.put("firmware", info.firmware().trim());
            root.put("buildNo", info.buildNo().trim());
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
                    "Report only the actual non-null, non-empty fields from the AI Pendant status. If any field is null or empty, state that it has not been reported yet instead of guessing.",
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
                    "Tell the user the AI Pendant is disconnected and ask them to reconnect it before acquiring a camera image. Do NOT pretend an image was captured.");
            case CAMERA_COVERED -> DeviceSkillError.precondition(
                    "CAMERA_COVERED",
                    msg,
                    "Tell the user the AI Pendant lens cover is currently closed and ask them to slide it open before trying again. Do NOT retry or guess the scene.");
            case BUSY_MEETING_RECORD -> DeviceSkillError.deviceBusy(
                    "BUSY_MEETING_RECORD",
                    msg,
                    "Tell the user the AI Pendant is currently recording a meeting and cannot acquire a camera image right now.");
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
                    "Tell the user the AI Pendant failed to acquire a camera image and ask them to check the device before trying again. Do NOT guess the scene.");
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
    private static String toAcquisitionSourceWire(@NonNull YoRecordClient.CameraImageSource source) {
        return switch (source) {
            case LIVE_STREAM_CACHE -> "live_stream_cache";
            case ON_DEMAND_CAPTURE -> "on_demand_capture";
        };
    }

    @NonNull
    private static String buildGetCameraImageJson(
            @NonNull String imageRefId,
            long capturedAtMs,
            long frameAgeMs,
            @NonNull String acquisitionSource,
            int imageBytes) {
        try {
            return new JSONObject()
                    .put("image_ref_id", imageRefId)
                    .put("captured_at_ms", capturedAtMs)
                    .put("frame_age_ms", frameAgeMs)
                    .put("acquisition_source", acquisitionSource)
                    .put("image_bytes", imageBytes)
                    .put("saved_to_album", false)
                    .toString();
        } catch (JSONException ex) {
            return "{\"image_ref_id\":\"" + imageRefId
                    + "\",\"captured_at_ms\":" + capturedAtMs
                    + ",\"frame_age_ms\":" + frameAgeMs
                    + ",\"acquisition_source\":\"" + acquisitionSource
                    + "\",\"image_bytes\":" + imageBytes
                    + ",\"saved_to_album\":false}";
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
