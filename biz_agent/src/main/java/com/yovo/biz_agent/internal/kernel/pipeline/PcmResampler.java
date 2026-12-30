package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

/**
 * 纯 Java PCM16 单声道重采样器（支持 16kHz &lt;-&gt; 24kHz 及任意常见采样率）：
 * <ul>
 *   <li>有状态实例 {@link #process(byte[], int, int)} 跨帧保持小数相位累加器与前帧尾采样，彻底消除帧边界爆音/咔哒声；</li>
 *   <li>降采样时自动应用一阶低通抗混叠滤波器，抑制高频折返失真；</li>
 *   <li>无状态静态方法 {@link #resampleMonoPcm16(byte[], int, int)} 供一次性预缓冲块转换复用。</li>
 * </ul>
 */
public final class PcmResampler {

    private double phase;
    private double filterState;
    private short prevSample;
    private boolean hasPrevSample;
    private int lastFromRate;
    private int lastToRate;
    private short[] scratchIn = new short[0];
    private short[] scratchOut = new short[0];

    public synchronized void reset() {
        phase = 0.0;
        filterState = 0.0;
        prevSample = 0;
        hasPrevSample = false;
        lastFromRate = 0;
        lastToRate = 0;
    }

    @NonNull
    public synchronized byte[] process(
            @NonNull byte[] input,
            int fromSampleRateHz,
            int toSampleRateHz) {
        if (input.length < 2 || fromSampleRateHz <= 0 || toSampleRateHz <= 0) {
            return new byte[0];
        }
        if (fromSampleRateHz == toSampleRateHz) {
            return input;
        }
        if (fromSampleRateHz != lastFromRate || toSampleRateHz != lastToRate) {
            reset();
            lastFromRate = fromSampleRateHz;
            lastToRate = toSampleRateHz;
        }

        int inSamples = input.length / 2;
        if (scratchIn.length < inSamples) {
            scratchIn = new short[inSamples];
        }
        short[] samples = scratchIn;
        if (toSampleRateHz < fromSampleRateHz) {
            // 单极点低通抗混叠滤波（截止频率约 0.45 * toSampleRateHz），跨帧延续 filterState
            double cutoffHz = 0.45 * toSampleRateHz;
            double rc = 1.0 / (2.0 * Math.PI * cutoffHz);
            double dt = 1.0 / fromSampleRateHz;
            double alpha = dt / (rc + dt);
            for (int i = 0; i < inSamples; i++) {
                double raw = readSample(input, i);
                filterState += alpha * (raw - filterState);
                samples[i] = clampToShort(filterState);
            }
        } else {
            for (int i = 0; i < inSamples; i++) {
                samples[i] = readSample(input, i);
            }
        }

        double step = (double) fromSampleRateHz / toSampleRateHz;
        int estimatedOut = Math.max(1, (int) Math.ceil((inSamples - phase) / step) + 1);
        if (scratchOut.length < estimatedOut) {
            scratchOut = new short[estimatedOut];
        }
        short[] outBuf = scratchOut;
        int outCount = 0;

        double pos = phase;
        while (pos < inSamples) {
            int idx0 = (int) Math.floor(pos);
            double frac = pos - idx0;
            short s0;
            short s1;
            if (idx0 < 0) {
                s0 = hasPrevSample ? prevSample : samples[0];
                s1 = samples[0];
            } else {
                s0 = samples[idx0];
                s1 = idx0 + 1 < inSamples ? samples[idx0 + 1] : samples[inSamples - 1];
            }
            if (outCount >= outBuf.length) {
                short[] grown = new short[outBuf.length * 2];
                System.arraycopy(outBuf, 0, grown, 0, outCount);
                outBuf = grown;
                scratchOut = grown;
            }
            outBuf[outCount++] = clampToShort(s0 + (s1 - s0) * frac);
            pos += step;
        }

        phase = pos - inSamples;
        prevSample = samples[inSamples - 1];
        hasPrevSample = true;

        byte[] output = new byte[outCount * 2];
        for (int i = 0; i < outCount; i++) {
            short s = outBuf[i];
            output[i * 2] = (byte) (s & 0xFF);
            output[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return output;
    }

    @NonNull
    public static byte[] resampleMonoPcm16(
            @NonNull byte[] input,
            int fromSampleRateHz,
            int toSampleRateHz) {
        if (fromSampleRateHz == toSampleRateHz || input.length < 2) {
            return input;
        }
        PcmResampler resampler = new PcmResampler();
        return resampler.process(input, fromSampleRateHz, toSampleRateHz);
    }

    private static short clampToShort(double value) {
        int rounded = (int) Math.round(value);
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, rounded));
    }

    private static short readSample(byte[] buf, int sampleIndex) {
        int offset = sampleIndex * 2;
        int lo = buf[offset] & 0xFF;
        int hi = buf[offset + 1];
        return (short) ((hi << 8) | lo);
    }
}
