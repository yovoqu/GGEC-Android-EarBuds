package com.yovo.biz_ggec_record.internal.session;

import android.content.Context;
import android.content.ContextWrapper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.biz_ggec_record.provider.lib_bluetooth.YoBleRecordLink;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class YoRecordClientImplSessionTest {

    @Test
    public void isContinuousAvStreamActiveIsFalseDuringTransientCameraCaptureSuppression() {
        YoRecordClientImpl client = createClient();
        try {
            assertFalse("Idle status must report inactive", client.isContinuousAvStreamActive());

            client.setAvStatusForTest(new RecordAvStatus(2, 0, 10));
            assertTrue("Active AV without transient capture must report continuous stream active",
                    client.isContinuousAvStreamActive());

            // Arm transient Track (A) acquireCameraImage() capture
            CameraImageCoordinator coordinator = client.cameraCoordinatorForTest();
            coordinator.armWaiter(noopCallback(), false, true, 0L, 1_000L, 9_500L);
            assertTrue(client.avStatus().isActive());
            assertFalse("Transient acquireCameraImage() must suppress isContinuousAvStreamActive()",
                    client.isContinuousAvStreamActive());

            // Frame arrives and transient AV transitions to stopping state: still suppressed
            CameraImageCoordinator.FrameArrivalResult arrival =
                    coordinator.onValidJpegArrived(1L, false, 1_400L);
            assertTrue(arrival.stopTransientAv());
            assertTrue(client.avStatus().isActive());
            assertFalse("Transient stop phase must continue suppressing isContinuousAvStreamActive()",
                    client.isContinuousAvStreamActive());

            // Once host takes over or transient stop clears while AV is active -> continuous active
            coordinator.clearTransientPhotoStopping();
            assertTrue("After transient suppression clears on active AV, continuous stream is active",
                    client.isContinuousAvStreamActive());

            // When AV stops (status=0) -> inactive
            client.setAvStatusForTest(new RecordAvStatus(0, 0, 0));
            assertFalse(client.isContinuousAvStreamActive());
        } finally {
            client.releaseMediaForTest();
        }
    }

    @Test
    public void isContinuousAvStreamActiveBecomesTrueImmediatelyAfterHostHandoff() {
        YoRecordClientImpl client = createClient();
        try {
            client.setAvStatusForTest(new RecordAvStatus(2, 0, 1));
            CameraImageCoordinator coordinator = client.cameraCoordinatorForTest();
            coordinator.armWaiter(noopCallback(), false, true, 0L, 1_000L, 9_500L);
            assertFalse(client.isContinuousAvStreamActive());

            CameraImageCoordinator.HostHandoffResult handoff =
                    coordinator.handoffTransientToHostStream(() -> {
                    });
            assertTrue(handoff.handedOffFromTransient());
            assertTrue("Host stream handoff must immediately expose active continuous stream",
                    client.isContinuousAvStreamActive());
        } finally {
            client.releaseMediaForTest();
        }
    }

    private static YoRecordClientImpl createClient() {
        Context stubContext = new ContextWrapper(null) {
            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
        YoBleRecordLink link = new YoBleRecordLink(null);
        AudioCodecProviderPort codecs = new AudioCodecProviderPort() {
            @NonNull
            @Override
            public AudioDecoder createDecoder() {
                return new AudioDecoder() {
                    @Nullable
                    @Override
                    public byte[] decode(@NonNull byte[] opusPacket) {
                        return new byte[0];
                    }

                    @Override
                    public void release() {
                    }
                };
            }

            @NonNull
            @Override
            public AudioFileWriter createPcmFileWriter(@NonNull File targetFile) {
                throw new UnsupportedOperationException("not used");
            }
        };
        return new YoRecordClientImpl(stubContext, link, codecs);
    }

    private static YoRecordClient.CameraImageCallback noopCallback() {
        return new YoRecordClient.CameraImageCallback() {
            @Override
            public void onImage(
                    @NonNull byte[] jpegBytes,
                    long capturedAtMs,
                    long frameAgeMs,
                    @NonNull YoRecordClient.CameraImageSource source) {
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
            }
        };
    }
}
