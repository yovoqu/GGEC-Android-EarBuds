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
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class RecordDeviceSkillTest {

    @Test
    public void pendantTakePhotoGetInfoAndSetHallDetection() throws Exception {
        AtomicBoolean hallEnabled = new AtomicBoolean(false);
        AtomicBoolean touchEnabled = new AtomicBoolean(true);
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        YoRecordClient fakeClient = new FakeRecordClient(hallEnabled, touchEnabled, fakeJpeg, false);

        RecordDeviceSkill skill = new RecordDeviceSkill(fakeClient);
        AtomicReference<DeviceSkillResult> photo = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{}", photo::set);
        assertTrue(photo.get().ok());
        assertTrue(photo.get().hasMedia());
        assertEquals(fakeJpeg.length, photo.get().mediaByteLength());
        assertArrayEquals(fakeJpeg, photo.get().mediaBytes());

        AtomicReference<DeviceSkillResult> setHall = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_SET_HALL_DETECTION, "{\"enabled\":true}", setHall::set);
        assertTrue(setHall.get().ok());
        assertTrue(hallEnabled.get());

        AtomicReference<DeviceSkillResult> setTouch = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_SET_TOUCH_DETECTION, "{\"enabled\":false}", setTouch::set);
        assertTrue(setTouch.get().ok());
        assertFalse(touchEnabled.get());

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
            limitedSkill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{}", result::set);
            assertFalse(result.get().ok());
            assertEquals("PHOTO_TOO_LARGE", result.get().errorCode());

            YoRecordClient emptyClient = new FakeRecordClient(new AtomicBoolean(), new byte[0], false);
            RecordDeviceSkill emptySkill = new RecordDeviceSkill(
                    emptyClient, 1024, new DeviceSkillExecutionGuard(scheduler));
            AtomicReference<DeviceSkillResult> emptyResult = new AtomicReference<>();
            emptySkill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{}", emptyResult::set);
            assertFalse(emptyResult.get().ok());
            assertEquals("INVALID_PHOTO", emptyResult.get().errorCode());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void returnsInvalidArgumentsOnMalformedJsonAndSuppressesDuplicateCallback() {
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
        YoRecordClient duplicateClient = new FakeRecordClient(new AtomicBoolean(), fakeJpeg, true);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            RecordDeviceSkill skill = new RecordDeviceSkill(
                    duplicateClient,
                    RecordDeviceSkill.DEFAULT_MAX_PHOTO_BYTES,
                    new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> badSet = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_SET_HALL_DETECTION, "{not-json", badSet::set);
            assertFalse(badSet.get().ok());
            assertEquals("INVALID_ARGUMENTS", badSet.get().errorCode());

            AtomicReference<DeviceSkillResult> badInfo = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{bad", badInfo::set);
            assertFalse(badInfo.get().ok());
            assertEquals("INVALID_ARGUMENTS", badInfo.get().errorCode());

            AtomicReference<DeviceSkillResult> extraArg = new AtomicReference<>();
            skill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{\"unexpected\":true}", extraArg::set);
            assertFalse(extraArg.get().ok());
            assertEquals("INVALID_ARGUMENTS", extraArg.get().errorCode());

            AtomicInteger calls = new AtomicInteger();
            skill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{}", result -> calls.incrementAndGet());
            assertEquals(1, calls.get());
        } finally {
            scheduler.shutdownNow();
        }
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
