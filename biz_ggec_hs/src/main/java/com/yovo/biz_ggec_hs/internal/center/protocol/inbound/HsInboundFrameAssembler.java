package com.yovo.biz_ggec_hs.internal.center.protocol.inbound;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

import com.yovo.biz_ggec_hs.provider.lib_common.log.HsLog;
import com.yovo.biz_ggec_hs.internal.center.protocol.ProtocolValues;

/**
 * 入站流式拼帧器（H-03）。
 *
 * <p>BLE 通知可能在任意字节边界分片/粘包。此组件把逐包 hex 追加到缓冲区，先对齐协议帧头
 * {@code 99EC}，再按协议信封切出完整帧交给 {@code InboundFrameDemux}：</p>
 * <ul>
 *   <li>标准帧：{@code 99EC + CMD(1B) + LEN(2B) + PAYLOAD(LEN B) + 1234}</li>
 *   <li>组合电量上报：{@code 99EC800003…} 长度字段按电池条目数计，帧长固定 26 字符</li>
 *   <li>双连接页聚合响应：{@code 99ECBD + Top-level TLV... + 1234}，无外层 2 字节总长度</li>
 * </ul>
 *
 * <p>防阻塞保护：非 {@code 99EC} 垃圾前缀会直接跳到下一个字节对齐的 {@code 99EC}，不把中间字节误读为
 * 长度；残帧超过有界拼帧窗口仍未收齐时主动跳过坏帧头并抢救后续合法帧，杜绝单帧异常拖死整条入站通道。</p>
 */
public final class HsInboundFrameAssembler {

    private static final String TAG = "HsInboundFrame";
    private static final String FRAME_HEADER = ProtocolValues.FRAME_HEADER;
    private static final String COMBINED_BATTERY_PREFIX = "99EC800003";
    private static final int COMBINED_BATTERY_FRAME_CHARS = 26;
    private static final String DUAL_CONNECTION_PAGE_PREFIX = ProtocolValues.DUAL_CONNECTION_PAGE_PREFIX;
    private static final int MAX_BUFFER_CHARS = 8192;
    private static final int MAX_FRAMES_PER_FEED = 128;
    static final long DEFAULT_STALE_FRAGMENT_TIMEOUT_MS = 1_500L;

    private enum Step { FRAME, NEED_MORE, RESYNC }

    private final StringBuilder buffer = new StringBuilder();
    private final LongSupplier clockMs;
    private final long staleFragmentTimeoutMs;
    private long pendingSinceMs = -1L;

    public HsInboundFrameAssembler() {
        this(() -> System.nanoTime() / 1_000_000L, DEFAULT_STALE_FRAGMENT_TIMEOUT_MS);
    }

    HsInboundFrameAssembler(LongSupplier clockMs, long staleFragmentTimeoutMs) {
        this.clockMs = clockMs == null ? () -> System.nanoTime() / 1_000_000L : clockMs;
        this.staleFragmentTimeoutMs = Math.max(0L, staleFragmentTimeoutMs);
    }

    /** 追加一个 hex 分片，返回本次可切出的完整帧（可能 0..N 个）。 */
    public synchronized List<String> accept(String hexChunk) {
        if (hexChunk == null || hexChunk.isEmpty()) {
            return List.of();
        }
        long now = clockMs.getAsLong();
        List<String> frames = new ArrayList<>();
        if (staleFragmentTimeoutMs > 0L
                && buffer.length() > 0
                && pendingSinceMs >= 0L
                && now - pendingSinceMs >= staleFragmentTimeoutMs) {
            HsLog.w(TAG, "入站残帧超时(" + (now - pendingSinceMs)
                    + "ms)，跳过坏帧头并重同步，残留长度=" + buffer.length());
            evictStaleFragments(frames, now);
        }

        boolean wasEmpty = buffer.length() == 0;
        buffer.append(hexChunk.toUpperCase(Locale.ROOT));
        if (wasEmpty && buffer.length() > 0) {
            pendingSinceMs = now;
        }
        if (buffer.length() > MAX_BUFFER_CHARS) {
            buffer.delete(0, buffer.length() - MAX_BUFFER_CHARS);
            pendingSinceMs = now;
            HsLog.w(TAG, "入站缓冲超限，已截断旧数据");
        }
        if ((buffer.length() & 1) != 0) {
            // 设备按字节投递，hex 长度理论上恒为偶数；奇数说明上游编码异常，丢弃 1 字符自愈。
            buffer.deleteCharAt(buffer.length() - 1);
        }
        drainFrames(frames, now);
        if (buffer.length() == 0) {
            pendingSinceMs = -1L;
        }
        return frames;
    }

    public synchronized void reset() {
        buffer.setLength(0);
        pendingSinceMs = -1L;
    }

    private void drainFrames(List<String> frames, long now) {
        while (frames.size() < MAX_FRAMES_PER_FEED) {
            int before = buffer.length();
            Step step = step(frames, now);
            if (step == Step.NEED_MORE) {
                break;
            }
            if (step == Step.RESYNC) {
                if (buffer.length() == before) {
                    break;
                }
            }
        }
    }

    private void evictStaleFragments(List<String> frames, long now) {
        while (buffer.length() > 0 && frames.size() < MAX_FRAMES_PER_FEED) {
            int before = buffer.length();
            if (buffer.length() >= 2) {
                buffer.delete(0, 2);
            } else {
                buffer.setLength(0);
                break;
            }
            drainFrames(frames, now);
            if (buffer.length() >= before) {
                buffer.setLength(0);
                break;
            }
        }
        buffer.setLength(0);
        pendingSinceMs = -1L;
    }

    private Step step(List<String> frames, long now) {
        int available = buffer.length();
        if (available == 0) {
            return Step.NEED_MORE;
        }
        if (available < 4) {
            if (available >= 2 && !(buffer.charAt(0) == '9' && buffer.charAt(1) == '9')) {
                buffer.setLength(0);
            }
            return Step.NEED_MORE;
        }
        if (!startsWithHeader()) {
            return syncToNextHeader();
        }
        if (available < 6) {
            return Step.NEED_MORE;
        }
        if (buffer.substring(0, 6).equals(DUAL_CONNECTION_PAGE_PREFIX)) {
            int measured = ProtocolValues.measureDualConnectionPageFrame(buffer, MAX_BUFFER_CHARS);
            if (measured == 0) {
                return Step.NEED_MORE;
            }
            if (measured < 0) {
                return resyncPastCurrentHeader();
            }
            return emitIfValid(measured, frames, now);
        }
        if (available < 10) {
            return Step.NEED_MORE;
        }
        int expected;
        if (buffer.substring(0, 10).equals(COMBINED_BATTERY_PREFIX)) {
            expected = COMBINED_BATTERY_FRAME_CHARS;
        } else {
            int payloadBytes;
            try {
                payloadBytes = Integer.parseInt(buffer.substring(6, 10), 16);
            } catch (NumberFormatException malformed) {
                return resyncPastCurrentHeader();
            }
            expected = 14 + payloadBytes * 2;
            if (expected < 14 || expected > MAX_BUFFER_CHARS) {
                return resyncPastCurrentHeader();
            }
        }
        if (available < expected) {
            return Step.NEED_MORE;
        }
        return emitIfValid(expected, frames, now);
    }

    private Step emitIfValid(int expectedChars, List<String> frames, long now) {
        String candidate = buffer.substring(0, expectedChars);
        if (ProtocolValues.isProtocolFrame(candidate)) {
            buffer.delete(0, expectedChars);
            frames.add(candidate);
            pendingSinceMs = buffer.length() > 0 ? now : -1L;
            return Step.FRAME;
        }
        return resyncPastCurrentHeader();
    }

    private boolean startsWithHeader() {
        return buffer.length() >= 4
                && buffer.charAt(0) == FRAME_HEADER.charAt(0)
                && buffer.charAt(1) == FRAME_HEADER.charAt(1)
                && buffer.charAt(2) == FRAME_HEADER.charAt(2)
                && buffer.charAt(3) == FRAME_HEADER.charAt(3);
    }

    private Step syncToNextHeader() {
        int available = buffer.length();
        for (int pos = 2; pos + 4 <= available; pos += 2) {
            if (buffer.charAt(pos) == FRAME_HEADER.charAt(0)
                    && buffer.charAt(pos + 1) == FRAME_HEADER.charAt(1)
                    && buffer.charAt(pos + 2) == FRAME_HEADER.charAt(2)
                    && buffer.charAt(pos + 3) == FRAME_HEADER.charAt(3)) {
                buffer.delete(0, pos);
                return Step.RESYNC;
            }
        }
        // 找不到 99EC：若末尾 2 字符为 "99"，保留以防 99/EC 跨包分片；否则丢弃全部垃圾字节。
        if (available >= 2
                && buffer.charAt(available - 2) == '9'
                && buffer.charAt(available - 1) == '9') {
            buffer.delete(0, available - 2);
        } else {
            buffer.setLength(0);
        }
        return Step.NEED_MORE;
    }

    private Step resyncPastCurrentHeader() {
        if (buffer.length() >= 2) {
            buffer.delete(0, 2);
            return Step.RESYNC;
        }
        return Step.NEED_MORE;
    }
}
