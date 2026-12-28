package com.yovo.biz_agent.internal.kernel.pipeline;

import org.junit.Test;

import java.util.List;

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

    private static byte[] sineFrame(int sampleRate, int durationMs, double freqHz, int amplitude) {
        int samples = (sampleRate * durationMs) / 1000;
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short s = (short) Math.round(amplitude * Math.sin(2.0 * Math.PI * freqHz * i / sampleRate));
            pcm[i * 2] = (byte) (s & 0xFF);
            pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return pcm;
    }
}
