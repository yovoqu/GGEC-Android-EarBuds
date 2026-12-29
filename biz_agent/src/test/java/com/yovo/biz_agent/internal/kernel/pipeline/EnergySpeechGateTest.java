package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.session.AgentError;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class EnergySpeechGateTest {

    @Test
    public void rejectsBriefLoudImpactNoiseAndOpensOnSustainedSpeech() {
        EnergySpeechGate gate = new EnergySpeechGate();
        int sampleRate = 16_000;
        byte[] speechFrame = sineFrame(sampleRate, 20, 440.0, 2500);
        byte[] silenceFrame = new byte[(sampleRate / 50) * 2];

        // 100ms (5 frames) transient loud impact must NOT open the gate (attack >= 220ms)
        long t = 0L;
        for (int i = 0; i < 5; i++) {
            List<byte[]> out = gate.process(speechFrame, sampleRate, t);
            assertTrue("Transient impact should not flush", out.isEmpty());
            t += 20L;
        }
        assertFalse(gate.isGateOpen());

        // Followed by silence resets attack counter
        gate.process(silenceFrame, sampleRate, t);
        t += 20L;
        assertFalse(gate.isGateOpen());

        // Sustained 300ms (15 frames) human-band tone MUST open the gate and flush pre-roll
        boolean flushed = false;
        for (int i = 0; i < 15; i++) {
            List<byte[]> out = gate.process(speechFrame, sampleRate, t);
            if (!out.isEmpty()) {
                flushed = true;
            }
            t += 20L;
        }
        assertTrue("Sustained human-band speech should open gate", flushed);
        assertTrue(gate.isGateOpen());
    }

    @Test
    public void rejectsPureDcThumpOutsideSpeechZcrBand() {
        EnergySpeechGate gate = new EnergySpeechGate();
        int sampleRate = 16_000;
        int samples = sampleRate / 50;
        byte[] dcThump = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short v = 3000;
            dcThump[i * 2] = (byte) (v & 0xFF);
            dcThump[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        for (int i = 0; i < 20; i++) {
            List<byte[]> out = gate.process(dcThump, sampleRate, i * 20L);
            assertTrue("DC thump (ZCR=0) must not open gate", out.isEmpty());
        }
        assertFalse(gate.isGateOpen());
    }

    @Test
    public void pipelineFlushesBufferedLeadingSyllablesWhenGateSwitchesToBypass() {
        AudioUplinkPipeline pipeline = new AudioUplinkPipeline(() -> 1_000L);
        AtomicReference<AudioInputStream.AudioFrameConsumer> consumerRef = new AtomicReference<>();
        AudioInputStream stream = new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor("test:mic", 16_000, 1, true, false, false, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                consumerRef.set(consumer);
                return () -> consumerRef.set(null);
            }
        };

        List<byte[]> emitted = new ArrayList<>();
        pipeline.attach(stream, 16_000, true, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                emitted.add(resampledPcm16);
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
            }

            @Override
            public void onStreamError(@NonNull AgentError error) {
            }
        });

        byte[] speech = sineFrame(16_000, 20, 440.0, 2500);
        // 3 frames (60ms) < 220ms attack -> buffered inside speechGate
        consumerRef.get().onPcm16(speech, 16_000, 1_000L);
        consumerRef.get().onPcm16(speech, 16_000, 1_020L);
        consumerRef.get().onPcm16(speech, 16_000, 1_040L);
        assertEquals(0, emitted.size());

        // Switching gate off (bypass) must flush all 3 buffered frames + current frame
        pipeline.setLocalGateEnabled(false);
        consumerRef.get().onPcm16(speech, 16_000, 1_060L);
        assertEquals(4, emitted.size());
    }

    @Test
    public void statefulResamplerPreservesContinuousPhaseAcrossFrameBoundaries() {
        PcmResampler resampler = new PcmResampler();
        int inRate = 16_000;
        int outRate = 24_000;
        byte[] frame1 = sineFrame(inRate, 20, 440.0, 8000);
        byte[] frame2 = sineFrameWithPhase(inRate, 20, 440.0, 8000, 320);

        byte[] out1 = resampler.process(frame1, inRate, outRate);
        byte[] out2 = resampler.process(frame2, inRate, outRate);
        assertTrue(out1.length > 0 && out2.length > 0);

        short lastOfFrame1 = readLastSample(out1);
        short firstOfFrame2 = readFirstSample(out2);
        int boundaryJump = Math.abs(firstOfFrame2 - lastOfFrame1);
        // At 440Hz, 24kHz, amp=8000, max single-sample delta is ~922
        assertTrue("Expected smooth boundary jump < 1200, got " + boundaryJump, boundaryJump < 1200);
    }

    private static short readFirstSample(byte[] pcm) {
        return (short) ((pcm[1] << 8) | (pcm[0] & 0xFF));
    }

    private static short readLastSample(byte[] pcm) {
        int off = pcm.length - 2;
        return (short) ((pcm[off + 1] << 8) | (pcm[off] & 0xFF));
    }

    private static byte[] sineFrame(int sampleRate, int durationMs, double freqHz, int amplitude) {
        return sineFrameWithPhase(sampleRate, durationMs, freqHz, amplitude, 0);
    }

    private static byte[] sineFrameWithPhase(
            int sampleRate, int durationMs, double freqHz, int amplitude, int startSample) {
        int samples = (sampleRate * durationMs) / 1000;
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short s = (short) Math.round(amplitude * Math.sin(2.0 * Math.PI * freqHz * (startSample + i) / sampleRate));
            pcm[i * 2] = (byte) (s & 0xFF);
            pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return pcm;
    }
}
