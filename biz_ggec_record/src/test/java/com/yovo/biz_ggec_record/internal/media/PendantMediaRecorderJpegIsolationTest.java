package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import org.junit.Test;

import java.io.File;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class PendantMediaRecorderJpegIsolationTest {

    @Test
    public void onDemandJpegDeliveryIsIsolatedFromBlockedContinuousStreamConsumer() throws Exception {
        PendantMediaRecorder recorder = new PendantMediaRecorder(stubCodecs());
        CountDownLatch continuousEntered = new CountDownLatch(1);
        CountDownLatch unblockContinuous = new CountDownLatch(1);
        CountDownLatch allFiveOnDemandArrived = new CountDownLatch(5);
        List<Long> onDemandSeqs = new CopyOnWriteArrayList<>();
        List<byte[]> onDemandPayloads = new CopyOnWriteArrayList<>();
        AtomicInteger continuousCalls = new AtomicInteger();

        try {
            recorder.setOnDemandJpegListener((jpegBytes, timestampMs, crcOk, frameSeq) -> {
                if (crcOk && jpegBytes.length > 0) {
                    onDemandSeqs.add(frameSeq);
                    onDemandPayloads.add(jpegBytes);
                    allFiveOnDemandArrived.countDown();
                }
                return false;
            });
            recorder.setJpegFrameListener((jpegBytes, timestampMs, crcOk) -> {
                int count = continuousCalls.incrementAndGet();
                if (count == 1) {
                    continuousEntered.countDown();
                    try {
                        unblockContinuous.await(5L, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });

            recorder.startStreamOnly();

            // Feed frame #1 and wait until Track (B) continuous consumer is blocked on mediaTapImageExecutor
            byte[] img1 = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 1, (byte) 0xFF, (byte) 0xD9};
            recorder.feedFrames(buildJpegPacketList(1, 1_001L, img1));
            assertTrue("Continuous stream consumer must enter blocking state on frame #1",
                    continuousEntered.await(3L, TimeUnit.SECONDS));

            // Feed frames #2..#5 while Track (B) is completely stalled (overflows capacity-2 drop-oldest queue)
            byte[] img2 = new byte[]{(byte) 0xFF, (byte) 0xD8, 2, 2, (byte) 0xFF, (byte) 0xD9};
            byte[] img3 = new byte[]{(byte) 0xFF, (byte) 0xD8, 3, 3, (byte) 0xFF, (byte) 0xD9};
            byte[] img4 = new byte[]{(byte) 0xFF, (byte) 0xD8, 4, 4, (byte) 0xFF, (byte) 0xD9};
            byte[] img5 = new byte[]{(byte) 0xFF, (byte) 0xD8, 5, 5, (byte) 0xFF, (byte) 0xD9};
            recorder.feedFrames(buildJpegPacketList(2, 1_002L, img2));
            recorder.feedFrames(buildJpegPacketList(3, 1_003L, img3));
            recorder.feedFrames(buildJpegPacketList(4, 1_004L, img4));
            recorder.feedFrames(buildJpegPacketList(5, 1_005L, img5));

            // Track (A) MUST receive every single frame without blocking or dropping even while Track (B) is stuck
            assertTrue("Track (A) on-demand capture must deliver all 5 frames while Track (B) is blocked",
                    allFiveOnDemandArrived.await(3L, TimeUnit.SECONDS));
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), onDemandSeqs);
            assertArrayEquals(img1, onDemandPayloads.get(0));
            assertArrayEquals(img5, onDemandPayloads.get(4));
            assertEquals("Track (B) should still be blocked on frame #1", 1, continuousCalls.get());
        } finally {
            unblockContinuous.countDown();
            recorder.release();
        }
    }

    @Test
    public void transientCaptureSuppressionPreventsFrameLeakIntoContinuousStreamTap() throws Exception {
        PendantMediaRecorder recorder = new PendantMediaRecorder(stubCodecs());
        CountDownLatch onDemandReceived = new CountDownLatch(1);
        CountDownLatch nonSuppressedContinuousReceived = new CountDownLatch(1);
        AtomicInteger continuousCalls = new AtomicInteger();

        try {
            recorder.setOnDemandJpegListener((jpegBytes, timestampMs, crcOk, frameSeq) -> {
                onDemandReceived.countDown();
                // Suppress frame #1 (transient capture), allow frame #2 (continuous stream)
                return frameSeq == 1L;
            });
            recorder.setJpegFrameListener((jpegBytes, timestampMs, crcOk) -> {
                continuousCalls.incrementAndGet();
                nonSuppressedContinuousReceived.countDown();
            });

            recorder.startStreamOnly();

            byte[] transientImg = new byte[]{(byte) 0xFF, (byte) 0xD8, 10, (byte) 0xFF, (byte) 0xD9};
            byte[] continuousImg = new byte[]{(byte) 0xFF, (byte) 0xD8, 20, (byte) 0xFF, (byte) 0xD9};
            recorder.feedFrames(buildJpegPacketList(1, 2_001L, transientImg));
            assertTrue(onDemandReceived.await(3L, TimeUnit.SECONDS));

            recorder.feedFrames(buildJpegPacketList(2, 2_002L, continuousImg));
            assertTrue(nonSuppressedContinuousReceived.await(3L, TimeUnit.SECONDS));
            assertEquals("Only non-suppressed frame #2 should reach Track (B) continuous tap",
                    1, continuousCalls.get());
        } finally {
            recorder.release();
        }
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

    private static AudioCodecProviderPort stubCodecs() {
        return new AudioCodecProviderPort() {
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
                throw new UnsupportedOperationException("not used in JPEG isolation test");
            }
        };
    }
}
