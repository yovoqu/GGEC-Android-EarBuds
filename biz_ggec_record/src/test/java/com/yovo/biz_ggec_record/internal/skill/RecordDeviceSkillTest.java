package com.yovo.biz_ggec_record.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.api.RecordConnectionObserver;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.api.RecordSessionObserver;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.model.RecordAiSessionState;
import com.yovo.biz_ggec_record.model.RecordAudioCodec;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillErrorCategory;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class RecordDeviceSkillTest {

    private static final Pattern CJK_PATTERN = Pattern.compile("[\\u4E00-\\u9FFF]");

    @Test
    public void describeExposesStrictSchemasEnglishPromptsAndLocalizedTitles() throws Exception {
        YoRecordClient fakeClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), new byte[]{1}, false);
        RecordDeviceSkill skill = new RecordDeviceSkill(fakeClient);
        DeviceSkillDescriptor desc = skill.describe();

        assertFalse("Descriptor summary must be English", CJK_PATTERN.matcher(desc.summary()).find());
        for (String h : desc.capabilityHighlights()) {
            assertFalse("Capability highlight must be English: " + h, CJK_PATTERN.matcher(h).find());
        }
        for (String g : desc.usageGuidelines()) {
            assertFalse("Usage guideline must be English: " + g, CJK_PATTERN.matcher(g).find());
        }
        assertTrue(desc.capabilityHighlights().stream().anyMatch(h -> h.contains(RecordDeviceSkill.OP_GET_CAMERA_IMAGE)));
        assertTrue(desc.capabilityHighlights().stream().anyMatch(h -> h.contains(RecordDeviceSkill.OP_SET_TOUCH_DETECTION)));
        assertEquals(4, desc.operations().size());

        for (DeviceSkillOperation op : desc.operations()) {
            assertFalse("outputSchemaJson must be declared for " + op.name(), op.outputSchemaJson().isBlank());
            assertFalse("compactUsageHint must be declared for " + op.name(), op.compactUsageHint().isBlank());
            assertFalse("Operation description must be English for " + op.name(),
                    CJK_PATTERN.matcher(op.description()).find());
            assertFalse("Operation hint must be English for " + op.name(),
                    CJK_PATTERN.matcher(op.compactUsageHint()).find());

            JSONObject inputSchema = new JSONObject(op.inputSchemaJson());
            assertFalse(inputSchema.getBoolean("additionalProperties"));
            JSONObject outputSchema = new JSONObject(op.outputSchemaJson());
            assertFalse(outputSchema.getBoolean("additionalProperties"));

            if (RecordDeviceSkill.OP_GET_CAMERA_IMAGE.equals(op.name())) {
                assertEquals("获取摄像头画面", op.title());
                assertFalse(op.retryableOnTransient());

                JSONObject inputProps = inputSchema.getJSONObject("properties");
                assertTrue(inputProps.has("freshness_mode"));
                assertTrue(inputProps.has("max_age_ms"));
                assertTrue(inputProps.has("reason"));
                assertEquals(500, inputProps.getJSONObject("max_age_ms").getInt("minimum"));
                assertEquals(10000, inputProps.getJSONObject("max_age_ms").getInt("maximum"));

                JSONObject outputProps = outputSchema.getJSONObject("properties");
                assertTrue(outputProps.has("image_ref_id"));
                assertTrue(outputProps.has("captured_at_ms"));
                assertTrue(outputProps.has("frame_age_ms"));
                assertTrue(outputProps.has("acquisition_source"));
                assertTrue(outputProps.has("image_bytes"));
                assertFalse(outputProps.getJSONObject("saved_to_album").getBoolean("const"));

                JSONArray required = outputSchema.getJSONArray("required");
                assertEquals(6, required.length());
            } else if (RecordDeviceSkill.OP_GET_DEVICE_INFO.equals(op.name())) {
                assertEquals("查询吊坠状态", op.title());
            } else if (RecordDeviceSkill.OP_SET_HALL_DETECTION.equals(op.name())) {
                assertEquals("设置滑盖检测", op.title());
            } else if (RecordDeviceSkill.OP_SET_TOUCH_DETECTION.equals(op.name())) {
                assertEquals("设置触摸检测", op.title());
            }
        }

        String compact = desc.toCompactPromptSummary();
        assertTrue(compact.contains("get_camera_image"));
        assertTrue(compact.contains("CAMERA_COVERED"));
        assertTrue(compact.contains("prefer_recent"));
        assertTrue(compact.contains("fresh_capture"));

        // Strictly zero host album tool references in device domain descriptor/prompts
        assertFalse(desc.summary().contains("save_image_to_album"));
        assertFalse(desc.toSkillMarkdown().contains("save_image_to_album"));
        assertFalse(compact.contains("save_image_to_album"));
        for (String h : desc.capabilityHighlights()) {
            assertFalse(h.contains("save_image_to_album"));
        }
        for (String g : desc.usageGuidelines()) {
            assertFalse(g.contains("save_image_to_album"));
        }
        for (DeviceSkillOperation op : desc.operations()) {
            assertFalse(op.description().contains("save_image_to_album"));
            assertFalse(op.compactUsageHint().contains("save_image_to_album"));
            assertFalse(op.inputSchemaJson().contains("save_image_to_album"));
            assertFalse(op.outputSchemaJson().contains("save_image_to_album"));
        }
    }

    @Test
    public void getCameraImageDefaultArgsUsesPreferRecentAndLiveStreamCacheContract() throws Exception {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        AtomicReference<YoRecordClient.CameraImageFreshness> observedFreshness = new AtomicReference<>();
        AtomicLong observedMaxAge = new AtomicLong(-1L);
        YoRecordClient cacheClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), fakeJpeg, false) {
            @Override
            public void acquireCameraImage(
                    @NonNull CameraImageFreshness freshness,
                    long maxAgeMs,
                    @NonNull CameraImageCallback callback) {
                observedFreshness.set(freshness);
                observedMaxAge.set(maxAgeMs);
                callback.onImage(fakeJpeg, 123456L, 420L, CameraImageSource.LIVE_STREAM_CACHE);
            }
        };

        RecordDeviceSkill skill = new RecordDeviceSkill(cacheClient);
        AtomicReference<DeviceSkillResult> first = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", first::set);

        assertEquals(YoRecordClient.CameraImageFreshness.PREFER_RECENT, observedFreshness.get());
        assertEquals(3_000L, observedMaxAge.get());
        assertTrue(first.get().ok());
        assertTrue(first.get().hasMedia());
        assertEquals(1, first.get().mediaAttachments().size());
        assertFalse(first.get().mediaAttachments().get(0).persisted());
        assertEquals("image/jpeg", first.get().mediaMimeType());
        assertEquals(fakeJpeg.length, first.get().mediaByteLength());
        assertArrayEquals(fakeJpeg, first.get().mediaBytes());
        assertTrue(first.get().modelGuidance().contains("Do NOT say the image was saved"));
        assertTrue(first.get().displaySummary().contains("实时流复用"));

        JSONObject firstObj = new JSONObject(first.get().outputJson());
        String firstRefId = firstObj.getString("image_ref_id");
        assertTrue(firstRefId.startsWith("cam_123456_"));
        assertEquals(123456L, firstObj.getLong("captured_at_ms"));
        assertEquals(420L, firstObj.getLong("frame_age_ms"));
        assertEquals("live_stream_cache", firstObj.getString("acquisition_source"));
        assertEquals(fakeJpeg.length, firstObj.getInt("image_bytes"));
        assertFalse(firstObj.getBoolean("saved_to_album"));
        assertEquals(firstRefId, first.get().mediaAttachments().get(0).mediaRefId());
        assertTrue(first.get().mediaAttachments().get(0).caption().contains(firstRefId));
        assertTrue(first.get().modelGuidance().contains(firstRefId));
        assertFalse(first.get().outputJson().contains("save_image_to_album"));
        assertFalse(first.get().modelGuidance().contains("save_image_to_album"));
        assertFalse(first.get().displaySummary().contains("save_image_to_album"));
        assertFalse(first.get().mediaAttachments().get(0).caption().contains("save_image_to_album"));

        // Second call produces a unique image_ref_id even for the same capturedAtMs
        AtomicReference<DeviceSkillResult> second = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, null, second::set);
        assertTrue(second.get().ok());
        JSONObject secondObj = new JSONObject(second.get().outputJson());
        assertNotEquals(firstRefId, secondObj.getString("image_ref_id"));
    }

    @Test
    public void getCameraImageFreshCaptureUsesOnDemandCaptureContract() throws Exception {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 9, 8, (byte) 0xFF, (byte) 0xD9};
        AtomicReference<YoRecordClient.CameraImageFreshness> observedFreshness = new AtomicReference<>();
        AtomicLong observedMaxAge = new AtomicLong(-1L);
        YoRecordClient onDemandClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), fakeJpeg, false) {
            @Override
            public void acquireCameraImage(
                    @NonNull CameraImageFreshness freshness,
                    long maxAgeMs,
                    @NonNull CameraImageCallback callback) {
                observedFreshness.set(freshness);
                observedMaxAge.set(maxAgeMs);
                callback.onImage(fakeJpeg, 987654L, 0L, CameraImageSource.ON_DEMAND_CAPTURE);
            }
        };

        RecordDeviceSkill skill = new RecordDeviceSkill(onDemandClient);
        AtomicReference<DeviceSkillResult> result = new AtomicReference<>();
        skill.execute(
                RecordDeviceSkill.OP_GET_CAMERA_IMAGE,
                "{\"freshness_mode\":\"fresh_capture\",\"max_age_ms\":1500,\"reason\":\"user moved camera\"}",
                result::set);

        assertEquals(YoRecordClient.CameraImageFreshness.FRESH_CAPTURE, observedFreshness.get());
        assertEquals(1_500L, observedMaxAge.get());
        assertTrue(result.get().ok());
        assertTrue(result.get().displaySummary().contains("按需采集"));

        JSONObject obj = new JSONObject(result.get().outputJson());
        String refId = obj.getString("image_ref_id");
        assertTrue(refId.startsWith("cam_987654_"));
        assertEquals(refId, result.get().mediaAttachments().get(0).mediaRefId());
        assertEquals(987654L, obj.getLong("captured_at_ms"));
        assertEquals(0L, obj.getLong("frame_age_ms"));
        assertEquals("on_demand_capture", obj.getString("acquisition_source"));
        assertEquals(fakeJpeg.length, obj.getInt("image_bytes"));
        assertFalse(obj.getBoolean("saved_to_album"));
        assertFalse(result.get().modelGuidance().contains("save_image_to_album"));
    }

    @Test
    public void getCameraImageAcceptsExplicitJsonNullForOptionalArgsAndFallsBackToDefaults() {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 7, 6, (byte) 0xFF, (byte) 0xD9};
        AtomicReference<YoRecordClient.CameraImageFreshness> observedFreshness = new AtomicReference<>();
        AtomicLong observedMaxAge = new AtomicLong(-1L);
        YoRecordClient client = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), fakeJpeg, false) {
            @Override
            public void acquireCameraImage(
                    @NonNull CameraImageFreshness freshness,
                    long maxAgeMs,
                    @NonNull CameraImageCallback callback) {
                observedFreshness.set(freshness);
                observedMaxAge.set(maxAgeMs);
                callback.onImage(fakeJpeg, 555000L, 120L, CameraImageSource.LIVE_STREAM_CACHE);
            }
        };

        RecordDeviceSkill skill = new RecordDeviceSkill(client);
        AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
        skill.execute(
                RecordDeviceSkill.OP_GET_CAMERA_IMAGE,
                "{\"freshness_mode\":null,\"max_age_ms\":null,\"reason\":null}",
                res::set);

        assertTrue("Explicit JSON null optional fields must fall back to defaults", res.get().ok());
        assertEquals(YoRecordClient.CameraImageFreshness.PREFER_RECENT, observedFreshness.get());
        assertEquals(RecordDeviceSkill.DEFAULT_MAX_AGE_MS, observedMaxAge.get());
    }

    @Test
    public void describeAndDeviceInfoDoNotFabricateModelOrDisplayNameWhenBlank() throws Exception {
        YoRecordClient blankNameClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), new byte[]{1}, false) {
            @NonNull
            @Override
            public RecordDeviceInfo deviceInfo() {
                return RecordDeviceInfo.empty().withBluetoothName("   ");
            }
        };
        RecordDeviceSkill skill = new RecordDeviceSkill(blankNameClient);
        DeviceSkillDescriptor desc = skill.describe();
        assertEquals("", desc.displayName());
        assertEquals("", desc.modelId());
        assertFalse(desc.toSkillMarkdown().contains("CG01"));
        assertFalse(desc.toCompactPromptSummary().contains("CG01"));

        AtomicReference<DeviceSkillResult> info = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{}", info::set);
        assertTrue(info.get().ok());
        JSONObject obj = new JSONObject(info.get().outputJson());
        assertEquals("", obj.getString("model"));
        assertEquals("", obj.getString("bluetoothName"));
    }

    @Test
    public void getCameraImageDefaultClientDelegationAndOtherOperationsWork() throws Exception {
        AtomicBoolean hallEnabled = new AtomicBoolean(false);
        AtomicBoolean touchEnabled = new AtomicBoolean(true);
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        // FakeRecordClient only implements captureLatestPhoto; default acquireCameraImage delegates cleanly.
        YoRecordClient fakeClient = new FakeRecordClient(hallEnabled, touchEnabled, fakeJpeg, false);

        RecordDeviceSkill skill = new RecordDeviceSkill(fakeClient);
        AtomicReference<DeviceSkillResult> photo = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", photo::set);
        assertTrue(photo.get().ok());
        JSONObject photoObj = new JSONObject(photo.get().outputJson());
        assertEquals(123456L, photoObj.getLong("captured_at_ms"));
        assertEquals(0L, photoObj.getLong("frame_age_ms"));
        assertEquals("on_demand_capture", photoObj.getString("acquisition_source"));
        assertEquals(fakeJpeg.length, photoObj.getInt("image_bytes"));
        assertFalse(photoObj.getBoolean("saved_to_album"));

        AtomicReference<DeviceSkillResult> setHall = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_SET_HALL_DETECTION, "{\"enabled\":true}", setHall::set);
        assertTrue(setHall.get().ok());
        assertTrue(hallEnabled.get());
        assertFalse(setHall.get().displaySummary().isBlank());

        AtomicReference<DeviceSkillResult> setTouch = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_SET_TOUCH_DETECTION, "{\"enabled\":false}", setTouch::set);
        assertTrue(setTouch.get().ok());
        assertFalse(touchEnabled.get());
        assertFalse(setTouch.get().displaySummary().isBlank());

        AtomicReference<DeviceSkillResult> info = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{}", info::set);
        assertTrue(info.get().ok());
        JSONObject obj = new JSONObject(info.get().outputJson());
        assertEquals(76, obj.getInt("batteryPercent"));
        assertTrue(obj.getBoolean("batteryAvailable"));
        assertFalse(obj.getBoolean("liveRefreshed"));
        assertTrue(obj.getBoolean("hallDetectionEnabled"));
        assertFalse(obj.getBoolean("touchDetectionEnabled"));
        assertTrue(obj.getBoolean("avVideoActive"));
    }

    @Test
    public void mapsEveryPhotoFailureAndDisconnectedClientToStructuredNonRetryableError() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.NOT_CONNECTED,
                    "DEVICE_NOT_CONNECTED", DeviceSkillErrorCategory.DISCONNECTED);
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.CAMERA_COVERED,
                    "CAMERA_COVERED", DeviceSkillErrorCategory.PRECONDITION);
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.BUSY_MEETING_RECORD,
                    "BUSY_MEETING_RECORD", DeviceSkillErrorCategory.DEVICE_BUSY);
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.BUSY_AUDIO_SESSION,
                    "BUSY_AUDIO_SESSION", DeviceSkillErrorCategory.DEVICE_BUSY);
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.TIMEOUT,
                    "TIMEOUT", DeviceSkillErrorCategory.TRANSIENT);
            assertPhotoFailureMapping(scheduler, RecordPhotoFailure.FAILED,
                    "FAILED", DeviceSkillErrorCategory.INTERNAL);

            YoRecordClient disconnectedClient = new FakeRecordClient(new AtomicBoolean(), new byte[0], false) {
                @Override
                public boolean isReady() {
                    return false;
                }
            };
            RecordDeviceSkill skill = new RecordDeviceSkill(
                    disconnectedClient,
                    RecordDeviceSkill.DEFAULT_MAX_PHOTO_BYTES,
                    new DeviceSkillExecutionGuard(scheduler));
            AtomicReference<DeviceSkillResult> disconnectedRes = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", disconnectedRes::set);
            assertFalse(disconnectedRes.get().ok());
            assertEquals("DEVICE_NOT_CONNECTED", disconnectedRes.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.DISCONNECTED, disconnectedRes.get().error().category());
            assertFalse(disconnectedRes.get().error().retryable());
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void assertPhotoFailureMapping(
            ScheduledExecutorService scheduler,
            RecordPhotoFailure failure,
            String expectedCode,
            DeviceSkillErrorCategory expectedCategory) {
        YoRecordClient failingClient = new FakeRecordClient(new AtomicBoolean(), new byte[0], false) {
            @Override
            public void acquireCameraImage(
                    @NonNull CameraImageFreshness freshness,
                    long maxAgeMs,
                    @NonNull CameraImageCallback callback) {
                callback.onFailure(failure, "detail-" + failure.name());
            }
        };
        RecordDeviceSkill skill = new RecordDeviceSkill(
                failingClient,
                RecordDeviceSkill.DEFAULT_MAX_PHOTO_BYTES,
                new DeviceSkillExecutionGuard(scheduler));
        AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", res::set);
        assertFalse(res.get().ok());
        assertNotNull(res.get().error());
        assertEquals(expectedCode, res.get().errorCode());
        assertEquals(expectedCategory, res.get().error().category());
        assertFalse(res.get().error().retryable());
        assertFalse(res.get().error().recoveryGuidance().isBlank());
    }

    @Test
    public void pendantGetDeviceInfoRefreshesLiveBatteryBeforeReturning() throws Exception {
        AtomicInteger battery = new AtomicInteger(0);
        AtomicInteger fetchCalls = new AtomicInteger(0);
        YoRecordClient liveClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), new byte[0], false) {
            @NonNull
            @Override
            public RecordDeviceInfo deviceInfo() {
                return RecordDeviceInfo.empty()
                        .withBattery(battery.get())
                        .withCharger(1)
                        .withBluetoothName("AI_PENDANT_WU");
            }

            @Override
            public void fetchDeviceInfo(@NonNull RecordControl.Callback callback) {
                fetchCalls.incrementAndGet();
                battery.set(88);
                callback.onResult(new RecordControl.Outcome.Ok<>(null));
            }
        };

        RecordDeviceSkill skill = new RecordDeviceSkill(liveClient);
        AtomicReference<DeviceSkillResult> info = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{}", info::set);
        assertTrue(info.get().ok());
        assertEquals(1, fetchCalls.get());
        JSONObject obj = new JSONObject(info.get().outputJson());
        assertEquals(88, obj.getInt("batteryPercent"));
        assertTrue(obj.getBoolean("batteryAvailable"));
        assertTrue(obj.getBoolean("liveRefreshed"));
        assertTrue(obj.getBoolean("charging"));
    }

    @Test
    public void rejectsOversizedAndEmptyPhotoPayloads() {
        byte[] oversized = new byte[1025];
        YoRecordClient oversizedClient = new FakeRecordClient(new AtomicBoolean(), oversized, false);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            RecordDeviceSkill limitedSkill = new RecordDeviceSkill(
                    oversizedClient, 1024, new DeviceSkillExecutionGuard(scheduler));
            AtomicReference<DeviceSkillResult> result = new AtomicReference<>();
            limitedSkill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", result::set);
            assertFalse(result.get().ok());
            assertEquals("PHOTO_TOO_LARGE", result.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.INTERNAL, result.get().error().category());
            assertFalse(result.get().error().retryable());

            YoRecordClient emptyClient = new FakeRecordClient(new AtomicBoolean(), new byte[0], false);
            RecordDeviceSkill emptySkill = new RecordDeviceSkill(
                    emptyClient, 1024, new DeviceSkillExecutionGuard(scheduler));
            AtomicReference<DeviceSkillResult> emptyResult = new AtomicReference<>();
            emptySkill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", emptyResult::set);
            assertFalse(emptyResult.get().ok());
            assertEquals("INVALID_PHOTO", emptyResult.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.INTERNAL, emptyResult.get().error().category());
            assertFalse(emptyResult.get().error().retryable());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void rejectsInvalidCameraArgumentsAndSuppressesDuplicateCallback() {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
        AtomicInteger acquireCalls = new AtomicInteger();
        YoRecordClient duplicateClient = new FakeRecordClient(new AtomicBoolean(), fakeJpeg, true) {
            @Override
            public void acquireCameraImage(
                    @NonNull CameraImageFreshness freshness,
                    long maxAgeMs,
                    @NonNull CameraImageCallback callback) {
                acquireCalls.incrementAndGet();
                super.acquireCameraImage(freshness, maxAgeMs, callback);
            }
        };
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            RecordDeviceSkill skill = new RecordDeviceSkill(
                    duplicateClient,
                    RecordDeviceSkill.DEFAULT_MAX_PHOTO_BYTES,
                    new DeviceSkillExecutionGuard(scheduler));

            String[] invalidCameraArgs = new String[]{
                    "{not-json",
                    "{\"unexpected\":true}",
                    "{\"freshness_mode\":\"cached\"}",
                    "{\"freshness_mode\":123}",
                    "{\"max_age_ms\":499}",
                    "{\"max_age_ms\":10001}",
                    "{\"max_age_ms\":\"3000\"}",
                    "{\"max_age_ms\":1500.5}",
                    "{\"reason\":42}"
            };
            for (String args : invalidCameraArgs) {
                AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
                skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, args, res::set);
                assertFalse("Expected validation error for args: " + args, res.get().ok());
                assertEquals("INVALID_ARGUMENTS", res.get().errorCode());
                assertEquals(DeviceSkillErrorCategory.VALIDATION, res.get().error().category());
            }
            assertEquals("Invalid arguments must not reach client", 0, acquireCalls.get());

            AtomicReference<DeviceSkillResult> badSet = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_SET_HALL_DETECTION, "{not-json", badSet::set);
            assertFalse(badSet.get().ok());
            assertEquals("INVALID_ARGUMENTS", badSet.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.VALIDATION, badSet.get().error().category());

            AtomicReference<DeviceSkillResult> extraSetKey = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_SET_TOUCH_DETECTION, "{\"enabled\":true,\"extra\":1}", extraSetKey::set);
            assertFalse(extraSetKey.get().ok());
            assertEquals("INVALID_ARGUMENTS", extraSetKey.get().errorCode());

            AtomicReference<DeviceSkillResult> badInfo = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{bad", badInfo::set);
            assertFalse(badInfo.get().ok());
            assertEquals("INVALID_ARGUMENTS", badInfo.get().errorCode());

            AtomicInteger calls = new AtomicInteger();
            skill.execute(RecordDeviceSkill.OP_GET_CAMERA_IMAGE, "{}", result -> calls.incrementAndGet());
            assertEquals(1, calls.get());
            assertEquals(1, acquireCalls.get());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void deviceInfoRespectsContinuousAvStreamActiveDuringTransientSuppression() throws Exception {
        YoRecordClient suppressedClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), new byte[]{1}, false) {
            @NonNull
            @Override
            public RecordAvStatus avStatus() {
                return new RecordAvStatus(2, 0, 5);
            }

            @Override
            public boolean isContinuousAvStreamActive() {
                return false;
            }
        };

        assertTrue(suppressedClient.avStatus().isActive());
        assertFalse(suppressedClient.isContinuousAvStreamActive());

        RecordDeviceSkill skill = new RecordDeviceSkill(suppressedClient);
        AtomicReference<DeviceSkillResult> info = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{}", info::set);
        assertTrue(info.get().ok());
        JSONObject obj = new JSONObject(info.get().outputJson());
        assertFalse(obj.getBoolean("avStreamActive"));
        assertFalse(obj.getBoolean("avVideoActive"));

        // Default YoRecordClient.isContinuousAvStreamActive() delegates to avStatus().isActive()
        YoRecordClient defaultActiveClient = new FakeRecordClient(
                new AtomicBoolean(false), new AtomicBoolean(true), new byte[]{1}, false);
        assertTrue(defaultActiveClient.isContinuousAvStreamActive());
    }

    private static class FakeRecordClient implements YoRecordClient {
        private final AtomicBoolean hallEnabled;
        private final AtomicBoolean touchEnabled;
        private final byte[] jpegBytes;
        private final boolean emitDuplicatePhotoCallback;

        FakeRecordClient(AtomicBoolean hallEnabled, byte[] jpegBytes, boolean emitDuplicatePhotoCallback) {
            this(hallEnabled, new AtomicBoolean(true), jpegBytes, emitDuplicatePhotoCallback);
        }

        FakeRecordClient(AtomicBoolean hallEnabled, AtomicBoolean touchEnabled, byte[] jpegBytes, boolean emitDuplicatePhotoCallback) {
            this.hallEnabled = hallEnabled;
            this.touchEnabled = touchEnabled;
            this.jpegBytes = jpegBytes;
            this.emitDuplicatePhotoCallback = emitDuplicatePhotoCallback;
        }

        @Override public void connect(@NonNull String macAddress, String deviceCode) {}
        @Override public void disconnect() {}
        @Override public void close() {}
        @Override public boolean isReady() { return true; }
        @Override public void setConnectionObserver(RecordConnectionObserver observer) {}
        @Override public void setSessionObserver(RecordSessionObserver observer) {}
        @Override public void setVideoSurface(android.view.Surface surface) {}
        @Override public void startRtspPreview(@NonNull String rtspUrl) {}
        @Override public void setVideoCodec(@NonNull RecordVideoCodec codec) {}
        @Override public void setAudioConfig(@NonNull RecordAudioCodec codec, int sampleRateHz, int channelCount) {}
        @Override public void setMuted(boolean muted) {}
        @Override public void sendText(@NonNull String text) {}
        @Override public void previewRtsp(@NonNull String url) {}
        @Override public void startRecording() {}
        @Override public void startRecording(@NonNull String absolutePath) {}
        @Override public void stopRecording() {}
        @Override public boolean isRecording() { return false; }

        @NonNull
        @Override
        public RecordDeviceInfo deviceInfo() {
            return RecordDeviceInfo.empty()
                    .withBattery(76)
                    .withBluetoothName("GGEC Pendant")
                    .withHallDetection(hallEnabled.get() ? 1 : 0)
                    .withTouchDetection(touchEnabled.get() ? 1 : 0);
        }

        @NonNull
        @Override
        public RecordAvStatus avStatus() {
            return new RecordAvStatus(1, 0, 12);
        }

        @NonNull
        @Override
        public RecordAiSessionState aiSessionState() {
            return RecordAiSessionState.empty().withAiEnabled(true);
        }

        @Override
        public void captureLatestPhoto(@NonNull RecordPhotoCallback callback) {
            callback.onPhoto(jpegBytes, 123456L);
            if (emitDuplicatePhotoCallback) {
                callback.onPhoto(jpegBytes, 123457L);
            }
        }

        @Override
        public void write(
                @NonNull RecordDevice.Capability capability,
                @NonNull RecordControl.Value value,
                @NonNull RecordControl.Callback callback) {
            if (capability == RecordDevice.Capability.HALL_DETECTION
                    && value instanceof RecordControl.Value.Toggle t) {
                hallEnabled.set(t.enabled());
                callback.onResult(new RecordControl.Outcome.Ok<>(null));
                return;
            }
            if (capability == RecordDevice.Capability.TOUCH_DETECTION
                    && value instanceof RecordControl.Value.Toggle t) {
                touchEnabled.set(t.enabled());
                callback.onResult(new RecordControl.Outcome.Ok<>(null));
                return;
            }
            callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
        }
    }
}
