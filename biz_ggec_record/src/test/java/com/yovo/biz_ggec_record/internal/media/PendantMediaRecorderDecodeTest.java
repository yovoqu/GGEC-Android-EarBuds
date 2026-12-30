package com.yovo.biz_ggec_record.internal.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class PendantMediaRecorderDecodeTest {

    @Test
    public void decodesTruncated232ByteCbr80PrefixWithoutCorruptingLiveDecoder() {
        AtomicInteger probeCount = new AtomicInteger();
        AtomicInteger probeReleases = new AtomicInteger();
        AudioCodecProviderPort codecs = new FakeCodecProvider(80, probeCount, probeReleases);
        PendantMediaRecorder recorder = new PendantMediaRecorder(codecs);
        try {
            RecordingDecoder live = new RecordingDecoder(80);
            // 232B = 2 × 80B 完整 CBR 切片 + 72B 截断尾
            byte[] truncated232 = new byte[232];
            byte[] pcm1 = recorder.decodeOpus(live, truncated232);
            assertNotNull(pcm1);
            assertEquals(1280, pcm1.length); // 2 × 640B PCM
            // live 解码器只收到首次整包尝试(232B)和探测确认后的 2 个 80B 合法切片，绝不接收失败的 40B 猜测！
            assertEquals(List.of(232, 80, 80), live.seenLengths);
            assertEquals(probeCount.get(), probeReleases.get());

            int probesBeforeSecond = probeCount.get();
            // 下一帧 232B 直接复用已锁定的 80B 切片长度，不再创建任何探针解码器
            byte[] pcm2 = recorder.decodeOpus(live, new byte[232]);
            assertNotNull(pcm2);
            assertEquals(1280, pcm2.length);
            assertEquals(probesBeforeSecond, probeCount.get());
            assertEquals(List.of(232, 80, 80, 80, 80), live.seenLengths);
        } finally {
            recorder.release();
        }
    }

    @Test
    public void recoversMtuTruncated232ByteCode3CbrOpusPacketByZeroPaddingToExpected240Bytes() {
        AtomicInteger probeCount = new AtomicInteger();
        AtomicInteger probeReleases = new AtomicInteger();
        AudioCodecProviderPort codecs = new FakeCodecProvider(240, probeCount, probeReleases);
        PendantMediaRecorder recorder = new PendantMediaRecorder(codecs);
        try {
            RecordingDecoder live = new RecordingDecoder(240);
            byte[] truncated232 = new byte[232];
            byte[] pcm = recorder.decodeOpus(live, truncated232, 240);
            assertNotNull(pcm);
            assertEquals(640, pcm.length);
            assertEquals(List.of(232, 240), live.seenLengths);
            assertEquals(0, probeCount.get());
        } finally {
            recorder.release();
        }
    }

    @Test
    public void rejectsUnrecoverable232BytePayloadWithoutFeedingSliceGuessesToLiveDecoder() {
        AtomicInteger probeCount = new AtomicInteger();
        AtomicInteger probeReleases = new AtomicInteger();
        AudioCodecProviderPort codecs = new FakeCodecProvider(-1, probeCount, probeReleases);
        PendantMediaRecorder recorder = new PendantMediaRecorder(codecs);
        try {
            RecordingDecoder live = new RecordingDecoder(-1);
            assertNull(recorder.decodeOpus(live, new byte[232]));
            // live 仅收到整包 232B 尝试，切片探测全部在临时探针解码器完成
            assertEquals(List.of(232), live.seenLengths);
            assertEquals(probeCount.get(), probeReleases.get());
        } finally {
            recorder.release();
        }
    }

    private static final class RecordingDecoder implements AudioDecoder {
        private final int acceptedLength;
        final List<Integer> seenLengths = new ArrayList<>();

        private RecordingDecoder(int acceptedLength) {
            this.acceptedLength = acceptedLength;
        }

        @Nullable
        @Override
        public byte[] decode(@NonNull byte[] opusPacket) {
            seenLengths.add(opusPacket.length);
            if (opusPacket.length == acceptedLength) {
                return new byte[640];
            }
            return null;
        }

        @Override
        public void release() {
        }
    }

    private static final class FakeCodecProvider implements AudioCodecProviderPort {
        private final int acceptedLength;
        private final AtomicInteger created;
        private final AtomicInteger released;

        private FakeCodecProvider(int acceptedLength, AtomicInteger created, AtomicInteger released) {
            this.acceptedLength = acceptedLength;
            this.created = created;
            this.released = released;
        }

        @NonNull
        @Override
        public AudioDecoder createDecoder() {
            created.incrementAndGet();
            return new AudioDecoder() {
                @Nullable
                @Override
                public byte[] decode(@NonNull byte[] opusPacket) {
                    return opusPacket.length == acceptedLength ? new byte[640] : null;
                }

                @Override
                public void release() {
                    released.incrementAndGet();
                }
            };
        }

        @NonNull
        @Override
        public AudioFileWriter createPcmFileWriter(@NonNull File targetFile) {
            throw new UnsupportedOperationException("not used in decode test");
        }
    }
}
