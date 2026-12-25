package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

/** 纯 Java 线性 PCM16 单声道重采样器（支持 16kHz <-> 24kHz 及任意常见采样率）。 */
public final class PcmResampler {

    private PcmResampler() {
    }

    @NonNull
    public static byte[] resampleMonoPcm16(
            @NonNull byte[] input,
            int fromSampleRateHz,
            int toSampleRateHz) {
        if (fromSampleRateHz == toSampleRateHz || input.length < 2) {
            return input;
        }
        int inSamples = input.length / 2;
        int outSamples = Math.max(1, (int) Math.round((double) inSamples * toSampleRateHz / fromSampleRateHz));
        byte[] output = new byte[outSamples * 2];
        double ratio = (double) (inSamples - 1) / Math.max(1, outSamples - 1);
        for (int i = 0; i < outSamples; i++) {
            double srcPos = i * ratio;
            int idx0 = Math.min(inSamples - 1, (int) srcPos);
            int idx1 = Math.min(inSamples - 1, idx0 + 1);
            double frac = srcPos - idx0;
            short s0 = readSample(input, idx0);
            short s1 = readSample(input, idx1);
            int interp = (int) Math.round(s0 + (s1 - s0) * frac);
            short clamped = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, interp));
            output[i * 2] = (byte) (clamped & 0xFF);
            output[i * 2 + 1] = (byte) ((clamped >> 8) & 0xFF);
        }
        return output;
    }

    private static short readSample(byte[] buf, int sampleIndex) {
        int offset = sampleIndex * 2;
        int lo = buf[offset] & 0xFF;
        int hi = buf[offset + 1];
        return (short) ((hi << 8) | lo);
    }
}
