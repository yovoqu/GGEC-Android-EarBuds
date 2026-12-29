package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

/** 实时 PCM16 归一化音频电平表 [0..1]（带 EMA 平滑）。 */
public final class PcmLevelMeter {

    private static final float NOISE_FLOOR = 180f;
    private static final float PEAK_CEILING = 7_500f;

    private volatile float smoothedLevel;

    public float update(@NonNull byte[] pcm16LittleEndian) {
        int samples = pcm16LittleEndian.length / 2;
        if (samples <= 0) {
            return smoothedLevel;
        }
        double sumSq = 0.0;
        for (int i = 0; i < samples; i++) {
            int lo = pcm16LittleEndian[i * 2] & 0xFF;
            int hi = pcm16LittleEndian[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            sumSq += (double) s * s;
        }
        double rms = Math.sqrt(sumSq / samples);
        float normalized = (float) Math.max(0.0, Math.min(1.0, (rms - NOISE_FLOOR) / (PEAK_CEILING - NOISE_FLOOR)));
        float alpha = normalized > smoothedLevel ? 0.55f : 0.25f;
        smoothedLevel = smoothedLevel + alpha * (normalized - smoothedLevel);
        return smoothedLevel;
    }

    public void reset() {
        smoothedLevel = 0f;
    }
}
