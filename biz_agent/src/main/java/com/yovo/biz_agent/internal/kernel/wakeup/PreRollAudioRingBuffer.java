package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 有界 PCM16 环形预缓冲区：在低功耗唤醒监听期持续保留最近 {@code preRollMs} 毫秒音频，
 * 命中唤醒时一次性吐出，避免唤醒词或首字被截断。
 */
public final class PreRollAudioRingBuffer {

    private final int maxDurationMs;
    private final Deque<byte[]> chunks = new ArrayDeque<>();
    private int bufferedBytes;
    private int sampleRateHz = 16_000;

    public PreRollAudioRingBuffer(int maxDurationMs) {
        this.maxDurationMs = Math.max(0, maxDurationMs);
    }

    public synchronized void offer(@NonNull byte[] pcm16Mono, int sampleRateHz) {
        if (maxDurationMs <= 0 || pcm16Mono.length == 0) {
            return;
        }
        int effectiveRate = sampleRateHz > 0 ? sampleRateHz : this.sampleRateHz;
        if (effectiveRate != this.sampleRateHz) {
            clear();
            this.sampleRateHz = effectiveRate;
        }
        byte[] copy = pcm16Mono.clone();
        chunks.addLast(copy);
        bufferedBytes += copy.length;

        int maxBytes = Math.max(320, (int) ((long) this.sampleRateHz * 2L * maxDurationMs / 1000L));
        while (bufferedBytes > maxBytes && !chunks.isEmpty()) {
            byte[] dropped = chunks.pollFirst();
            if (dropped != null) {
                bufferedBytes -= dropped.length;
            }
        }
    }

    @NonNull
    public synchronized byte[] drainAll() {
        if (bufferedBytes <= 0 || chunks.isEmpty()) {
            return new byte[0];
        }
        byte[] merged = new byte[bufferedBytes];
        int offset = 0;
        while (!chunks.isEmpty()) {
            byte[] part = chunks.pollFirst();
            if (part != null) {
                System.arraycopy(part, 0, merged, offset, part.length);
                offset += part.length;
            }
        }
        bufferedBytes = 0;
        return merged;
    }

    public synchronized int bufferedDurationMs() {
        if (bufferedBytes <= 0 || sampleRateHz <= 0) {
            return 0;
        }
        return (int) ((long) bufferedBytes * 1000L / (sampleRateHz * 2L));
    }

    public synchronized int sampleRateHz() {
        return sampleRateHz;
    }

    public synchronized void clear() {
        chunks.clear();
        bufferedBytes = 0;
    }
}
