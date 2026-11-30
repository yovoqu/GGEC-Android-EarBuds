package com.yovo.lib_ggec_audiocodec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ggec_audiocodec.api.AudioCodecContract;
import com.yovo.lib_ggec_audiocodec.api.AudioPcmSink;
import com.yovo.lib_ggec_audiocodec.api.CodecStatus;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

/**
 * PCM 落盘写入器：失败必须按分类上报，时长必须由契约常量推导（不许出现魔数）。
 */
public final class PcmSinkStatusTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void openOnDirectoryTarget_reportsOpenFailedWithoutSwallowing() throws IOException {
        File directoryTarget = folder.newFolder("not-a-file");

        AudioPcmSink sink = GgecAudioCodecSdk.openPcmSink(directoryTarget);

        CodecStatus status = sink.status();
        assertEquals(CodecStatus.Code.OPEN_FAILED, status.code());
        assertTrue(status.isFailure());
        assertFalse(status.isWritable());
        assertNotNull("失败必须带可诊断详情，不能是空分类", status.detail());

        sink.writePcm(new byte[AudioCodecContract.PCM_FRAME_BYTES]);
        assertEquals("失败粘滞：写入不得把状态改回 OPEN",
                CodecStatus.Code.OPEN_FAILED, sink.status().code());
        assertEquals(0L, sink.getDurationMs());

        sink.close();
        assertEquals("失败粘滞：关闭不得覆盖首次失败分类",
                CodecStatus.Code.OPEN_FAILED, sink.status().code());
    }

    @Test
    public void writtenFrames_durationFollowsContractGeometry() throws IOException {
        File target = folder.newFile("capture.pcm");

        AudioPcmSink sink = GgecAudioCodecSdk.openPcmSink(target);
        assertEquals(CodecStatus.Code.OPEN, sink.status().code());

        byte[] frame = new byte[AudioCodecContract.PCM_FRAME_BYTES];
        sink.writePcm(frame);
        sink.writePcm(frame);
        sink.writePcm(frame);

        assertEquals("3 帧 PCM 的时长必须是 3 * 帧周期",
                3L * AudioCodecContract.FRAME_PERIOD_MS, sink.getDurationMs());
        assertEquals(3L * AudioCodecContract.PCM_FRAME_BYTES, sink.getFileSizeBytes());

        sink.close();
        assertEquals(CodecStatus.Code.CLOSED, sink.status().code());
        assertFalse(sink.status().isFailure());
    }
}
