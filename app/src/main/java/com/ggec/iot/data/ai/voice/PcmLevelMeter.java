package com.ggec.iot.data.ai.voice;

import androidx.annotation.Nullable;

/**
 * 纯 PCM16 单声道小端字节块的 dBFS 归一化电平计。
 *
 * <p>单一职责：根据采样瞬时均方根能量计算 {@code [0, 1]} 对数电平供界面声场动效使用，
 * 与硬件设备采集完全解耦，使得内置麦、蓝牙麦或外部推流输入源无需各自重复计算电平。</p>
 */
final class PcmLevelMeter {

    private static final float MIN_DB = -55f;
    private static final float MAX_DB = -5f;
    private static final float MIN_VISIBLE_LEVEL = 0.02f;
    private static final double MAX_AMPLITUDE = 32_768.0;
    private static final double AUDIBLE_RMS_RATIO = 0.005;

    private PcmLevelMeter() {
    }

    /** 判断一帧 PCM16 是否包含可听语音能量，用于连续流协议区分助手说话与静音填充。 */
    static boolean isAudible(@Nullable byte[] pcm16) {
        return rms(pcm16) / MAX_AMPLITUDE >= AUDIBLE_RMS_RATIO;
    }

    /** 计算一帧 PCM16 数据的归一化响度 {@code 0..1}；全静音返回 0。 */
    static float levelOf(@Nullable byte[] pcm16) {
        double rms = rms(pcm16);
        if (rms <= 0.0) {
            return 0f;
        }
        double dbfs = 20.0 * Math.log10(rms / MAX_AMPLITUDE);
        float normalized = (float) ((dbfs - MIN_DB) / (MAX_DB - MIN_DB));
        return Math.max(MIN_VISIBLE_LEVEL, Math.min(1f, normalized));
    }

    private static double rms(@Nullable byte[] pcm16) {
        if (pcm16 == null || pcm16.length < 2) {
            return 0.0;
        }
        int samples = pcm16.length / 2;
        double sumSquares = 0.0;
        for (int i = 0; i < samples * 2; i += 2) {
            int sample = (short) ((pcm16[i] & 0xFF) | (pcm16[i + 1] << 8));
            sumSquares += (double) sample * sample;
        }
        return sumSquares == 0.0 ? 0.0 : Math.sqrt(sumSquares / samples);
    }
}
