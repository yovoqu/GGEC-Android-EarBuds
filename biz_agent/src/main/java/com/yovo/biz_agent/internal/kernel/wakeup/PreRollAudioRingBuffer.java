package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 有界 PCM16 环形预缓冲区：按固定小帧切分存储于 {@link ArrayDeque}，
 * 仅在 {@code bufferedBytes > maxBytes} 时逐帧淘汰最旧帧，
 * 并提供非破坏性 {@link #peekAll()} 避免判定期间自清缓冲。
 */
public final class PreRollAudioRingBuffer {

    private static final int FIXED_FRAME_MS = 20;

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
        int frameBytes = fixedFrameBytes(this.sampleRateHz);
        int offset = 0;
        while (offset < pcm16Mono.length) {
            int len = Math.min(frameBytes, pcm16Mono.length - offset);
            byte[] slice = new byte[len];
            System.arraycopy(pcm16Mono, offset, slice, 0, len);
            chunks.addLast(slice);
            bufferedBytes += len;
            offset += len;
        }

        int maxBytes = Math.max(frameBytes, (int) ((long) this.sampleRateHz * 2L * maxDurationMs / 1000L));
        while (bufferedBytes > maxBytes && !chunks.isEmpty()) {
            byte[] dropped = chunks.pollFirst();
            if (dropped != null) {
                bufferedBytes -= dropped.length;
            }
        }
    }

    /** 非破坏性读取当前所有预缓冲音频，保留环形缓冲供后续帧连续评估。 */
    @NonNull
    public synchronized byte[] peekAll() {
        if (bufferedBytes <= 0 || chunks.isEmpty()) {
            return new byte[0];
        }
        byte[] merged = new byte[bufferedBytes];
        int offset = 0;
        for (byte[] part : chunks) {
            System.arraycopy(part, 0, merged, offset, part.length);
            offset += part.length;
        }
        return merged;
    }

    @NonNull
    public synchronized byte[] drainAll() {
        byte[] merged = peekAll();
        chunks.clear();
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

    private static int fixedFrameBytes(int sampleRateHz) {
        int raw = (int) ((long) sampleRateHz * 2L * FIXED_FRAME_MS / 1000L);
        return Math.max(320, raw - (raw % 2));
    }
}
