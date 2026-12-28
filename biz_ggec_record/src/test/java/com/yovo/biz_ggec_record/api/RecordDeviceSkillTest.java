package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.model.RecordAiSessionState;
import com.yovo.biz_ggec_record.model.RecordAudioCodec;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class RecordDeviceSkillTest {

    @Test
    public void pendantTakePhotoGetInfoAndSetHallDetection() throws Exception {
        AtomicBoolean hallEnabled = new AtomicBoolean(false);
        byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        YoRecordClient fakeClient = new YoRecordClient() {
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
                        .withHallDetection(hallEnabled.get() ? 1 : 0);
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
                callback.onPhoto(fakeJpeg, 123456L);
            }

            @Override
            public void write(@NonNull RecordDevice.Capability capability,
                              @NonNull RecordControl.Value value,
                              @NonNull RecordControl.Callback callback) {
                if (capability == RecordDevice.Capability.HALL_DETECTION
                        && value instanceof RecordControl.Value.Toggle t) {
                    hallEnabled.set(t.enabled());
                    callback.onResult(new RecordControl.Outcome.Ok<>(null));
                    return;
                }
                callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
            }
        };

        RecordDeviceSkill skill = new RecordDeviceSkill(fakeClient);
        AtomicReference<DeviceSkillResult> photo = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_TAKE_PHOTO, "{}", photo::set);
        assertTrue(photo.get().ok());
        assertTrue(photo.get().hasMedia());
        assertArrayEquals(fakeJpeg, photo.get().mediaBytes());

        AtomicReference<DeviceSkillResult> setHall = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_SET_HALL_DETECTION, "{\"enabled\":true}", setHall::set);
        assertTrue(setHall.get().ok());
        assertTrue(hallEnabled.get());

        AtomicReference<DeviceSkillResult> info = new AtomicReference<>();
        skill.execute(RecordDeviceSkill.OP_GET_DEVICE_INFO, "{}", info::set);
        assertTrue(info.get().ok());
        JSONObject obj = new JSONObject(info.get().outputJson());
        assertEquals(76, obj.getInt("batteryPercent"));
        assertTrue(obj.getBoolean("hallDetectionEnabled"));
        assertTrue(obj.getBoolean("avVideoActive"));
    }
}
