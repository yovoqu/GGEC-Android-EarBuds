package com.ggec.iot.data.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.testing.ai.FakeAudioCapture;
import com.ggec.iot.testing.ai.FakeRealtimeLink;
import com.ggec.iot.testing.ai.ManualClock;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link AudioUplinkPipeline} 单元测试：验证门控零开销快路径、任意采样率重采样、
 * 电平节流派发与基于代数令牌的旧采集残余帧丢弃。
 */
public class AudioUplinkPipelineTest {

    private FakeAudioCapture capture;
    private FakeRealtimeLink link;
    private ManualClock clock;
    private List<Float> levels;
    private List<AiFailureKind> failures;
    private AudioUplinkPipeline pipeline;

    @Before
    public void setUp() {
        capture = new FakeAudioCapture(16_000);
        link = new FakeRealtimeLink();
        clock = new ManualClock();
        levels = new ArrayList<>();
        failures = new ArrayList<>();
        pipeline = new AudioUplinkPipeline(
                capture,
                link,
                clock,
                levels::add,
                (kind, detail) -> failures.add(kind));
    }

    @Test
    public void disabledGateSkipsResamplingLevelMeterAndLinkSend() {
        pipeline.start(24_000);
        // start 后默认未开启上行闸门
        capture.emit(FakeAudioCapture.pcm(640), 16_000);

        assertTrue("未开启闸门时不得写网", link.appended.isEmpty());
        assertTrue("未开启闸门时不得派发电平事件", levels.isEmpty());

        pipeline.setEnabled(true);
        capture.emit(FakeAudioCapture.pcm(640), 16_000);
        assertEquals(1, link.appended.size());
        assertEquals(1, levels.size());

        pipeline.setEnabled(false);
        capture.emit(FakeAudioCapture.pcm(640), 16_000);
        assertEquals("再次关闭闸门后必须立刻阻断上行", 1, link.appended.size());
        assertEquals(1, levels.size());
    }

    @Test
    public void resamplesMultipleRatesToNegotiatedWireRate() {
        // 1. 48kHz -> 24kHz (0.5x)
        pipeline.start(24_000);
        pipeline.setEnabled(true);
        capture.emit(FakeAudioCapture.pcm(1920), 48_000);
        assertEquals(1, link.appended.size());
        assertEquals(960, link.appended.get(0).length);
        assertEquals(Integer.valueOf(24_000), link.appendedRates.get(0));

        // 2. 16kHz -> 24kHz (1.5x)
        capture.emit(FakeAudioCapture.pcm(640), 16_000);
        assertEquals(2, link.appended.size());
        assertEquals(960, link.appended.get(1).length);
        assertEquals(Integer.valueOf(24_000), link.appendedRates.get(1));
        pipeline.stop();

        // 3. 48kHz -> 16kHz (1/3x)
        pipeline.start(16_000);
        pipeline.setEnabled(true);
        capture.emit(FakeAudioCapture.pcm(1920), 48_000);
        assertEquals(3, link.appended.size());
        assertEquals(640, link.appended.get(2).length);
        assertEquals(Integer.valueOf(16_000), link.appendedRates.get(2));
    }

    @Test
    public void throttlesLevelsByIntervalAndDelta() {
        pipeline.start(16_000);
        pipeline.setEnabled(true);

        // 首帧立即发送（now=1000, lastLevelAt=0 >= 45ms）
        capture.emit(FakeAudioCapture.pcmTone(640, (short) 400), 16_000);
        assertEquals(1, levels.size());

        // 10ms 后同幅值：被节流跳过
        clock.advance(10L);
        capture.emit(FakeAudioCapture.pcmTone(640, (short) 400), 16_000);
        assertEquals(1, levels.size());

        // 40ms 后（累计 50ms >= 45ms）：按周期放出
        clock.advance(40L);
        capture.emit(FakeAudioCapture.pcmTone(640, (short) 400), 16_000);
        assertEquals(2, levels.size());

        // 仅隔 5ms 但幅值大幅跃升（delta >= 0.02）：立刻放出
        clock.advance(5L);
        capture.emit(FakeAudioCapture.pcmTone(640, (short) 16_000), 16_000);
        assertEquals(3, levels.size());
    }

    @Test
    public void stopAndRestartDropsStaleFramesByGenerationToken() {
        pipeline.start(24_000);
        pipeline.setEnabled(true);
        AiAudioCapture.Listener oldListener = capture.listener;
        assertTrue(capture.started());

        capture.emit(FakeAudioCapture.pcm(640), 16_000);
        assertEquals(1, link.appended.size());

        pipeline.stop();
        assertFalse(capture.started());
        assertEquals(1, capture.stops);

        // 重启后再有旧线程残余帧到达：按代数 O(1) 丢弃
        pipeline.start(24_000);
        pipeline.setEnabled(true);
        oldListener.onPcm(FakeAudioCapture.pcm(640), 16_000);
        oldListener.onFailure(AiFailureKind.UNKNOWN, "stale read error");
        assertEquals("旧线程残余帧不得进入链路", 1, link.appended.size());
        assertTrue("旧线程残余故障不得上报", failures.isEmpty());

        capture.emit(FakeAudioCapture.pcm(640), 16_000);
        assertEquals(2, link.appended.size());

        capture.fail(AiFailureKind.PERMISSION, "mic revoked");
        assertEquals(1, failures.size());
        assertSame(AiFailureKind.PERMISSION, failures.get(0));
    }
}
