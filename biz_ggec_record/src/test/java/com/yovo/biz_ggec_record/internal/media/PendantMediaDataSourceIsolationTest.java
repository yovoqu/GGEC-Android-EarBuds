package com.yovo.biz_ggec_record.internal.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.internal.session.CameraImageCoordinator;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import org.junit.Test;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.zip.CRC32;

public final class PendantMediaDataSourceIsolationTest {

    @Test
    public void noOpDebugSinkDoesZeroIoWhilePreservingTrackAAndTrackBDelivery() throws Exception {
        assertFalse(PendantMediaDebugSink.NO_OP.isActive());
        PendantMediaDebugSink.NO_OP.startSession("DEV01");
        assertFalse(PendantMediaDebugSink.NO_OP.isActive());

        AtomicInteger pcmFileWriterCalls = new AtomicInteger();
        AtomicInteger savedCallbacks = new AtomicInteger();
        CountDownLatch pcmDelivered = new CountDownLatch(1);
        CountDownLatch onDemandJpegDelivered = new CountDownLatch(1);
        CountDownLatch streamJpegDelivered = new CountDownLatch(1);
        AtomicReference<byte[]> observedMonoPcm = new AtomicReference<>();
        AtomicInteger observedSampleRate = new AtomicInteger();
        AtomicReference<byte[]> observedTrackAJpeg = new AtomicReference<>();
        AtomicReference<byte[]> observedTrackBJpeg = new AtomicReference<>();

        PendantMediaRecorder recorder = new PendantMediaRecorder(
                fakeCodecs(pcmFileWriterCalls),
                PendantMediaDebugSink.NO_OP);
        try {
            recorder.setMediaSavedListener((path, ts, bytes, crcOk) -> savedCallbacks.incrementAndGet());
            recorder.setPcmFrameListener((pcm16Mono, sampleRateHz) -> {
                observedMonoPcm.set(pcm16Mono);
                observedSampleRate.set(sampleRateHz);
                pcmDelivered.countDown();
            });
            recorder.setOnDemandJpegListener((jpegBytes, timestampMs, crcOk, frameSeq) -> {
                if (crcOk && jpegBytes.length > 0) {
                    observedTrackAJpeg.set(jpegBytes);
                    onDemandJpegDelivered.countDown();
                }
                return false;
            });
            recorder.setJpegFrameListener((jpegBytes, timestampMs, crcOk) -> {
                if (crcOk && jpegBytes.length > 0) {
                    observedTrackBJpeg.set(jpegBytes);
                    streamJpegDelivered.countDown();
                }
            });

            // Even when debug capture is requested, NO_OP stays completely inactive and performs zero I/O.
            recorder.startWithDebugCapture("DEV01");
            assertFalse(recorder.isDebugSinkActive());

            byte[] opusPayload = buildOpusPayload(1_000L, new byte[80]);
            MediaFrame opusFrame = new MediaFrame(
                    MediaFrame.TYPE_OPUS, 0, 0, MediaFrame.FLAG_DATA, opusPayload, opusPayload.length);
            byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 11, 22, 33, (byte) 0xFF, (byte) 0xD9};
            recorder.feedFrames(List.of(opusFrame));
            recorder.feedFrames(buildJpegPacketList(1, 2_000L, jpeg));

            assertTrue("Track B PCM tap must receive decoded mono PCM",
                    pcmDelivered.await(3L, TimeUnit.SECONDS));
            assertTrue("Track A on-demand JPEG must be delivered",
                    onDemandJpegDelivered.await(3L, TimeUnit.SECONDS));
            assertTrue("Track B JPEG tap must be delivered",
                    streamJpegDelivered.await(3L, TimeUnit.SECONDS));

            assertEquals(16_000, observedSampleRate.get());
            assertNotNull(observedMonoPcm.get());
            assertEquals(320, observedMonoPcm.get().length);
            assertArrayEquals(jpeg, observedTrackAJpeg.get());
            assertArrayEquals(jpeg, observedTrackBJpeg.get());
            assertNotNull(recorder.latestJpegFrame());
            assertArrayEquals(jpeg, recorder.latestJpegFrame().jpegBytes());
            assertEquals("NO_OP sink must never create PCM writers", 0, pcmFileWriterCalls.get());
            assertEquals("NO_OP sink must never report saved JPEG paths", 0, savedCallbacks.get());
        } finally {
            recorder.release();
        }
    }

    @Test
    public void failingPassiveDebugSinkNeverDisruptsLiveMediaPipeline() throws Exception {
        AtomicBoolean sinkActive = new AtomicBoolean();
        AtomicInteger opusSeen = new AtomicInteger();
        AtomicInteger pcmSeen = new AtomicInteger();
        AtomicInteger jpegSeen = new AtomicInteger();
        CountDownLatch pcmDelivered = new CountDownLatch(1);
        CountDownLatch jpegDelivered = new CountDownLatch(1);
        CountDownLatch sinkJpegCalled = new CountDownLatch(1);

        PendantMediaDebugSink faultySink = new PendantMediaDebugSink() {
            @Override
            public boolean isActive() {
                return sinkActive.get();
            }

            @Override
            public void startSession(@NonNull String sessionPrefix) {
                sinkActive.set(true);
            }

            @Override
            public void onOpusPacket(@NonNull byte[] opusBytes) {
                opusSeen.incrementAndGet();
                throw new RuntimeException("simulated opus disk failure");
            }

            @Override
            public void onPcmFrame(@NonNull byte[] pcm16, int sampleRateHz) {
                pcmSeen.incrementAndGet();
                throw new RuntimeException("simulated pcm disk failure");
            }

            @Override
            public void onJpegAssembled(@NonNull byte[] jpegBytes,
                                         boolean crcOk,
                                         int index,
                                         @Nullable Consumer<String> onSavedPath) {
                jpegSeen.incrementAndGet();
                sinkJpegCalled.countDown();
                throw new RuntimeException("simulated jpeg disk failure");
            }

            @Override
            public void stopSession() {
                sinkActive.set(false);
            }
        };

        PendantMediaRecorder recorder = new PendantMediaRecorder(
                fakeCodecs(new AtomicInteger()),
                faultySink);
        try {
            recorder.setPcmFrameListener((pcm16Mono, sampleRateHz) -> pcmDelivered.countDown());
            recorder.setOnDemandJpegListener((jpegBytes, timestampMs, crcOk, frameSeq) -> {
                jpegDelivered.countDown();
                return false;
            });

            recorder.startWithDebugCapture("DEV_ERR");
            byte[] opusPayload = buildOpusPayload(1_000L, new byte[80]);
            byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 7, 8, (byte) 0xFF, (byte) 0xD9};
            recorder.feedFrames(List.of(new MediaFrame(
                    MediaFrame.TYPE_OPUS, 0, 0, MediaFrame.FLAG_DATA, opusPayload, opusPayload.length)));
            recorder.feedFrames(buildJpegPacketList(1, 2_000L, jpeg));

            assertTrue("Production PCM tap must survive debug sink error",
                    pcmDelivered.await(3L, TimeUnit.SECONDS));
            assertTrue("Production JPEG Track A must survive debug sink error",
                    jpegDelivered.await(3L, TimeUnit.SECONDS));
            assertTrue("Passive debug sink JPEG tap should be invoked",
                    sinkJpegCalled.await(3L, TimeUnit.SECONDS));
            assertEquals(1, opusSeen.get());
            assertEquals(1, pcmSeen.get());
            assertEquals(1, jpegSeen.get());
        } finally {
            recorder.release();
        }
    }

    @Test
    public void cameraImageCoordinatorUsesInjectedMonotonicClockWithoutZeroClockHack() {
        AtomicLong clock = new AtomicLong(0L);
        CameraImageCoordinator coordinator = new CameraImageCoordinator(clock::get);
        YoRecordClient.CameraImageCallback waiter = stubCameraCallback();

        // Arm at t=0ms with 5_000ms timeout: MUST NOT falsely expire at t=0ms (no zero-clock hack).
        CameraImageCoordinator.ArmResult armed = coordinator.armWaiter(
                waiter, false, true, 0L, 5_000L);
        assertTrue(armed.startTransientAv());
        assertEquals(5_000L, armed.nextTimeoutDelayMs());

        CameraImageCoordinator.FailureResult atZero = coordinator.expireTimedOut(false);
        assertTrue("Waiter armed at t=0 must NOT expire prematurely at t=0", atZero.failed().isEmpty());
        assertFalse(atZero.stopTransientAv());
        assertEquals(1, coordinator.pendingWaiterCount());

        // Advance to t=4_900ms: still before deadline (5_000ms - 25ms slack = 4_975ms).
        clock.set(4_900L);
        CameraImageCoordinator.FailureResult beforeDeadline = coordinator.expireTimedOut(false);
        assertTrue(beforeDeadline.failed().isEmpty());
        assertEquals(100L, beforeDeadline.nextTimeoutDelayMs());

        // Advance to t=5_000ms: waiter expires cleanly and triggers transient AV stop.
        clock.set(5_000L);
        CameraImageCoordinator.FailureResult atDeadline = coordinator.expireTimedOut(false);
        assertEquals(1, atDeadline.failed().size());
        assertTrue(atDeadline.failed().contains(waiter));
        assertTrue(atDeadline.stopTransientAv());
        assertEquals(0, coordinator.pendingWaiterCount());

        // Freshness enforcement uses the injected monotonic clock cleanly.
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        clock.set(10_000L);
        PendantMediaRecorder.LatestJpegFrame frame =
                new PendantMediaRecorder.LatestJpegFrame(jpeg, 1_700_000_000_000L, 10_000L, true);
        clock.set(12_000L);
        assertTrue(coordinator.isFreshCacheHit(true, frame, 3_000L));
        assertEquals(2_000L, coordinator.computeFrameAgeMs(frame));

        clock.set(13_001L);
        assertFalse(coordinator.isFreshCacheHit(true, frame, 3_000L));
        assertEquals(3_001L, coordinator.computeFrameAgeMs(frame));
    }

    private static byte[] buildOpusPayload(long tsMs, byte[] opusBytes) {
        byte[] payload = new byte[PendantMediaProtocol.OPUS_TS_BYTES + opusBytes.length];
        for (int i = 7; i >= 0; i--) {
            payload[7 - i] = (byte) ((tsMs >> (i * 8)) & 0xFF);
        }
        System.arraycopy(opusBytes, 0, payload, PendantMediaProtocol.OPUS_TS_BYTES, opusBytes.length);
        return payload;
    }

    private static List<MediaFrame> buildJpegPacketList(int imageId, long tsMs, byte[] jpeg) {
        return List.of(
                new MediaFrame(MediaFrame.TYPE_JPEG, 0, imageId, MediaFrame.FLAG_START,
                        startPayload(jpeg.length, tsMs, 240)),
                new MediaFrame(MediaFrame.TYPE_JPEG, 1, imageId, MediaFrame.FLAG_DATA, jpeg),
                new MediaFrame(MediaFrame.TYPE_JPEG, 2, imageId, MediaFrame.FLAG_END, intBytes(crc32(jpeg)))
        );
    }

    private static int crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return (int) crc.getValue();
    }

    private static byte[] startPayload(int total, long ts, int chunkSize) {
        byte[] payload = new byte[PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES];
        System.arraycopy(intBytes(total), 0, payload, 0, 4);
        for (int i = 7; i >= 0; i--) {
            payload[4 + (7 - i)] = (byte) ((ts >> (i * 8)) & 0xFF);
        }
        System.arraycopy(intBytes(chunkSize), 0, payload, 12, 4);
        return payload;
    }

    private static byte[] intBytes(int value) {
        return new byte[]{
                (byte) ((value >>> 24) & 0xFF),
                (byte) ((value >>> 16) & 0xFF),
                (byte) ((value >>> 8) & 0xFF),
                (byte) (value & 0xFF)
        };
    }

    private static AudioCodecProviderPort fakeCodecs(@NonNull AtomicInteger pcmFileWriterCalls) {
        return new AudioCodecProviderPort() {
            @NonNull
            @Override
            public AudioDecoder createDecoder() {
                return new AudioDecoder() {
                    @Nullable
                    @Override
                    public byte[] decode(@NonNull byte[] opusPacket) {
                        // Return 640 bytes of stereo 16-bit PCM -> 320 bytes mono after downmix.
                        return new byte[640];
                    }

                    @Override
                    public void release() {
                    }
                };
            }

            @NonNull
            @Override
            public AudioFileWriter createPcmFileWriter(@NonNull File targetFile) {
                pcmFileWriterCalls.incrementAndGet();
                throw new AssertionError("No PCM file writer should be created when debug sink is NO_OP");
            }
        };
    }

    private static YoRecordClient.CameraImageCallback stubCameraCallback() {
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
