package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 纯 Java 自适应人声包络门控本地 VAD（用于主动陪伴模式下的持续音频流）：
 * <ul>
 *   <li>自适应底噪跟踪：{@code noise_t = 0.96 * noise_{t-1} + 0.04 * RMS}；</li>
 *   <li>触发阈值：{@code theta = max(520, 3.0 * noise_t)}，有效抑制环境底噪；</li>
 *   <li><b>人声持续起振防抖（Attack >= 220ms）</b>：单帧敲桌、关门、咳嗽、拉链摩擦等瞬时高能量冲击绝不开闸；</li>
 *   <li><b>过零率（ZCR）人声频带校验</b>：过滤极低频机械撞击与极高频风噪/白噪嘶嘶声；</li>
 *   <li>400ms Pre-roll 环形缓冲（确认人声开闸瞬间回放，不吞首字）+ 1000ms Hangover 拖尾；</li>
 *   <li>支持显式触摸/按住期间直通（bypass）。</li>
 * </ul>
 */
public final class EnergySpeechGate {

    private static final double MIN_SPEECH_RMS = 520.0;
    private static final double NOISE_MULTIPLIER = 3.0;
    private static final double NOISE_ALPHA = 0.04;
    private static final double MIN_SPEECH_ZCR = 0.015;
    private static final double MAX_SPEECH_ZCR = 0.42;
    private static final long MIN_ATTACK_MS = 220L;
    private static final long PRE_ROLL_MS = 400L;
    private static final long HANGOVER_MS = 1_000L;

    private final Deque<byte[]> preRollQueue = new ArrayDeque<>();
    private final List<byte[]> attackBuffer = new ArrayList<>();
    private long preRollDurationMs;
    private long consecutiveSpeechMs;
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
        attackBuffer.clear();
        preRollDurationMs = 0L;
        consecutiveSpeechMs = 0L;
        noiseFloor = 180.0;
        gateOpen = false;
        lastSpeechTimestampMs = 0L;
    }

    /** 处理一帧 PCM16 并返回需要放行的帧序列（0 帧表示静音/噪声门控丢弃）。 */
    @NonNull
    public synchronized List<byte[]> process(
            @NonNull byte[] pcm16,
            int sampleRateHz,
            long nowMs) {
        return process(pcm16, sampleRateHz, nowMs, this.bypass);
    }

    /** 处理一帧 PCM16 并显式指定旁路直通开关（用于确保切回直通时刷出预缓冲起音音节）。 */
    @NonNull
    public synchronized List<byte[]> process(
            @NonNull byte[] pcm16,
            int sampleRateHz,
            long nowMs,
            boolean bypassFrame) {
        if (pcm16.length < 2) {
            return List.of();
        }
        this.bypass = bypassFrame;
        long frameMs = Math.max(1L, (pcm16.length / 2L) * 1000L / Math.max(1, sampleRateHz));
        if (bypassFrame) {
            List<byte[]> out = new ArrayList<>(preRollQueue.size() + attackBuffer.size() + 1);
            while (!preRollQueue.isEmpty()) {
                out.add(preRollQueue.pollFirst());
            }
            out.addAll(attackBuffer);
            attackBuffer.clear();
            preRollDurationMs = 0L;
            consecutiveSpeechMs = 0L;
            out.add(pcm16);
            return out;
        }

        double rms = computeRms(pcm16);
        double zcr = computeZcr(pcm16);
        double threshold = Math.max(MIN_SPEECH_RMS, noiseFloor * NOISE_MULTIPLIER);
        boolean speechBand = zcr >= MIN_SPEECH_ZCR && zcr <= MAX_SPEECH_ZCR;
        boolean isSpeechFrame = rms >= threshold && speechBand;

        if (isSpeechFrame) {
            lastSpeechTimestampMs = nowMs;
            if (gateOpen) {
                return List.of(pcm16);
            }
            attackBuffer.add(pcm16);
            consecutiveSpeechMs += frameMs;
            if (consecutiveSpeechMs >= MIN_ATTACK_MS) {
                gateOpen = true;
                List<byte[]> flushed = new ArrayList<>(preRollQueue.size() + attackBuffer.size());
                while (!preRollQueue.isEmpty()) {
                    flushed.add(preRollQueue.pollFirst());
                }
                flushed.addAll(attackBuffer);
                attackBuffer.clear();
                preRollDurationMs = 0L;
                consecutiveSpeechMs = 0L;
                return flushed;
            }
            return List.of();
        }

        // 未持续满足起振时长即中断：判定为瞬时冲击噪声，回退进环形缓冲而不触发开闸
        if (!gateOpen && !attackBuffer.isEmpty()) {
            for (byte[] buffered : attackBuffer) {
                appendPreRoll(buffered, sampleRateHz);
            }
            attackBuffer.clear();
            consecutiveSpeechMs = 0L;
        }

        // 仅在非高冲击静音帧慢速更新底噪
        if (rms < threshold) {
            noiseFloor = (1.0 - NOISE_ALPHA) * noiseFloor + NOISE_ALPHA * rms;
        }
        if (gateOpen) {
            if (nowMs - lastSpeechTimestampMs <= HANGOVER_MS) {
                return List.of(pcm16);
            }
            gateOpen = false;
        }

        appendPreRoll(pcm16, sampleRateHz);
        return List.of();
    }

    private void appendPreRoll(@NonNull byte[] frame, int sampleRateHz) {
        long frameMs = Math.max(1L, (frame.length / 2L) * 1000L / Math.max(1, sampleRateHz));
        preRollQueue.addLast(frame);
        preRollDurationMs += frameMs;
        while (preRollDurationMs > PRE_ROLL_MS && preRollQueue.size() > 1) {
            byte[] dropped = preRollQueue.pollFirst();
            if (dropped != null) {
                long droppedMs = Math.max(1L, (dropped.length / 2L) * 1000L / Math.max(1, sampleRateHz));
                preRollDurationMs = Math.max(0L, preRollDurationMs - droppedMs);
            }
        }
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

    private static double computeZcr(byte[] pcm16) {
        int samples = pcm16.length / 2;
        if (samples <= 1) {
            return 0.0;
        }
        int crossings = 0;
        short prev = (short) (((pcm16[1]) << 8) | (pcm16[0] & 0xFF));
        for (int i = 1; i < samples; i++) {
            short cur = (short) (((pcm16[i * 2 + 1]) << 8) | (pcm16[i * 2] & 0xFF));
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) {
                crossings++;
            }
            prev = cur;
        }
        return (double) crossings / (samples - 1);
    }
}
