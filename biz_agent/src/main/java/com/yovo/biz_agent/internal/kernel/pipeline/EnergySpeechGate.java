package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 纯 Java 自适应能量门控本地 VAD（用于 vadEmbedded == false 的持续音频流）：
 * - 自适应底噪跟踪 noise_t = 0.96 * noise_{t-1} + 0.04 * RMS
 * - 触发阈值 theta = max(420, 2.6 * noise_t)
 * - 400ms Pre-roll 环形缓冲（开口瞬间回放，绝不吞首字）
 * - 1200ms Hangover 拖尾（交由云端 semantic_vad 精准断句）
 * - 支持显式提问期间直通（bypass）
 */
public final class EnergySpeechGate {

    private static final double MIN_SPEECH_RMS = 420.0;
    private static final double NOISE_MULTIPLIER = 2.6;
    private static final double NOISE_ALPHA = 0.04;
    private static final long PRE_ROLL_MS = 400L;
    private static final long HANGOVER_MS = 1_200L;

    private final Deque<byte[]> preRollQueue = new ArrayDeque<>();
    private long preRollDurationMs;
    private double noiseFloor = 180.0;
    private boolean gateOpen;
    private long lastSpeechTimestampMs;
    private volatile boolean bypass;

    public synchronized void setBypass(boolean bypass) {
        this.bypass = bypass;
    }

    public boolean isBypass() {
        return bypass;
    }

    public synchronized boolean isGateOpen() {
        return bypass || gateOpen;
    }

    public synchronized void reset() {
        preRollQueue.clear();
        preRollDurationMs = 0L;
        noiseFloor = 180.0;
        gateOpen = false;
        lastSpeechTimestampMs = 0L;
    }

    /** 处理一帧 PCM16 并返回需要放行的帧序列（0 帧表示静音门控丢弃）。 */
    @NonNull
    public synchronized List<byte[]> process(
            @NonNull byte[] pcm16,
            int sampleRateHz,
            long nowMs) {
        if (pcm16.length < 2) {
            return List.of();
        }
        long frameMs = Math.max(1L, (pcm16.length / 2L) * 1000L / Math.max(1, sampleRateHz));
        if (bypass) {
            List<byte[]> out = new ArrayList<>(preRollQueue.size() + 1);
            while (!preRollQueue.isEmpty()) {
                out.add(preRollQueue.pollFirst());
            }
            preRollDurationMs = 0L;
            out.add(pcm16);
            return out;
        }

        double rms = computeRms(pcm16);
        double threshold = Math.max(MIN_SPEECH_RMS, noiseFloor * NOISE_MULTIPLIER);
        boolean isSpeech = rms >= threshold;
        if (isSpeech) {
            lastSpeechTimestampMs = nowMs;
            if (!gateOpen) {
                gateOpen = true;
                List<byte[]> flushed = new ArrayList<>(preRollQueue.size() + 1);
                while (!preRollQueue.isEmpty()) {
                    flushed.add(preRollQueue.pollFirst());
                }
                preRollDurationMs = 0L;
                flushed.add(pcm16);
                return flushed;
            }
            return List.of(pcm16);
        }

        // 更新静音底噪
        noiseFloor = (1.0 - NOISE_ALPHA) * noiseFloor + NOISE_ALPHA * rms;
        if (gateOpen) {
            if (nowMs - lastSpeechTimestampMs <= HANGOVER_MS) {
                return List.of(pcm16);
            }
            gateOpen = false;
        }

        preRollQueue.addLast(pcm16);
        preRollDurationMs += frameMs;
        while (preRollDurationMs > PRE_ROLL_MS && preRollQueue.size() > 1) {
            byte[] dropped = preRollQueue.pollFirst();
            if (dropped != null) {
                long droppedMs = Math.max(1L, (dropped.length / 2L) * 1000L / Math.max(1, sampleRateHz));
                preRollDurationMs = Math.max(0L, preRollDurationMs - droppedMs);
            }
        }
        return List.of();
    }

    private static double computeRms(byte[] pcm16) {
        int samples = pcm16.length / 2;
        if (samples <= 0) {
            return 0.0;
        }
        double sumSq = 0.0;
        for (int i = 0; i < samples; i++) {
            int lo = pcm16[i * 2] & 0xFF;
            int hi = pcm16[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            sumSq += (double) s * s;
        }
        return Math.sqrt(sumSq / samples);
    }
}
