package com.yovo.biz_ggec_hs.internal.center.protocol;

import java.util.Locale;

/**
 * 协议基础值的严格解析工具。
 */
public final class ProtocolValues {
    /** HS 协议统一 2 字节帧头（hex）。 */
    public static final String FRAME_HEADER = "99EC";
    /** HS 协议统一 2 字节帧尾（hex）。 */
    public static final String FRAME_TRAILER = "1234";
    /** 双连接页聚合响应前缀（无外层 2 字节总长度，顶层 TLV 直连前缀）。 */
    public static final String DUAL_CONNECTION_PAGE_PREFIX = "99ECBD";

    private static final int DUAL_TOP_TLV_SWITCH = 0x01;
    private static final int DUAL_TOP_TLV_PRIORITY = 0x02;
    private static final int DUAL_TOP_TLV_DEVICES = 0x03;

    private ProtocolValues() {
    }

    /**
     * 只接受协议布尔值 00 和 01，其他值返回 null。
     */
    public static Boolean parseBooleanByte(String value) {
        if ("00".equalsIgnoreCase(value)) {
            return Boolean.FALSE;
        }
        if ("01".equalsIgnoreCase(value)) {
            return Boolean.TRUE;
        }
        return null;
    }

    public static boolean isFixedFrame(String frame, String prefix, int length) {
        return frame != null
                && prefix != null
                && length >= 4
                && prefix.length() <= length
                && frame.length() == length
                && isHex(frame)
                && frame.regionMatches(true, 0, prefix, 0, prefix.length())
                && frame.regionMatches(true, frame.length() - 4, "1234", 0, 4);
    }

    /**
     * 校验标准命令帧：命令前缀、两字节载荷长度、载荷和固定序列尾标必须完整一致。
     */
    public static boolean isCompleteFrame(String frame, String commandPrefix) {
        if (frame == null
                || commandPrefix == null
                || commandPrefix.length() != 6
                || frame.length() < 14
                || !isHex(frame)
                || !frame.regionMatches(true, 0, commandPrefix, 0, commandPrefix.length())
                || !frame.regionMatches(true, frame.length() - 4, "1234", 0, 4)) {
            return false;
        }
        try {
            int payloadLength = Integer.parseInt(frame.substring(6, 10), 16);
            return frame.length() == 14 + payloadLength * 2;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isStandardFrame(String frame) {
        return frame != null
                && frame.length() >= 14
                && (frame.length() & 1) == 0
                && frame.regionMatches(true, 0, FRAME_HEADER, 0, FRAME_HEADER.length())
                && isCompleteFrame(frame, frame.substring(0, 6));
    }

    /**
     * 校验设备上行帧。绝大多数命令使用 2 字节外层载荷长度；协议中存在两类已知且受边界约束的例外：
     * <ul>
     *   <li>组合电量上报（{@code 99EC800003…}）：长度字段按电池条目数计，帧长固定 26 字符。</li>
     *   <li>双连接页聚合响应（{@code 99ECBD…1234}）：无外层 2 字节长度，顶层 TLV 直连前缀。</li>
     * </ul>
     */
    public static boolean isProtocolFrame(String frame) {
        return isStandardFrame(frame)
                || isCombinedBatteryFrame(frame)
                || isDualConnectionPageFrame(frame);
    }

    /**
     * 校验双连接页聚合响应帧（{@code 99 EC BD [顶层 TLV...] 12 34}）。
     */
    public static boolean isDualConnectionPageFrame(String frame) {
        if (frame == null || !isHex(frame)) {
            return false;
        }
        return measureDualConnectionPageFrame(frame, frame.length()) == frame.length();
    }

    /**
     * 从偏移 0 起按顶层 TLV 结构量测双连接页聚合响应帧的完整字符长度。
     *
     * <p>顶层 TLV 规则：
     * <ul>
     *   <li>{@code 0x01} 双连接开关：1 字节长度（固定 1）+ 1 字节值</li>
     *   <li>{@code 0x02} 优先设备：1 字节长度（1 或 7）+ 值</li>
     *   <li>{@code 0x03} 已配对设备列表：2 字节大端长度 + 值</li>
     * </ul>
     * 顶层 TLV 序列之后紧跟 {@code 1234} 帧尾。按 TLV 长度逐段跳过值区，因此设备名等载荷内出现
     * {@code 1234} 或 {@code 99EC} 不会误切帧。</p>
     *
     * @param hex           待量测的十六进制缓冲（须以 {@code 99ECBD} 开头）
     * @param maxFrameChars 允许的最大帧字符数上限
     * @return {@code > 0} 完整帧字符长度；{@code 0} 前缀合法但字节未收齐；{@code -1} 格式非法
     */
    public static int measureDualConnectionPageFrame(CharSequence hex, int maxFrameChars) {
        if (hex == null || maxFrameChars < 10) {
            return -1;
        }
        int len = hex.length();
        if (len < DUAL_CONNECTION_PAGE_PREFIX.length()) {
            return 0;
        }
        if (!regionMatchesIgnoreCase(hex, 0, DUAL_CONNECTION_PAGE_PREFIX)) {
            return -1;
        }
        int pos = DUAL_CONNECTION_PAGE_PREFIX.length();
        int tlvCount = 0;
        while (true) {
            if (pos + 4 > len) {
                return 0;
            }
            if (tlvCount > 0 && regionMatchesIgnoreCase(hex, pos, FRAME_TRAILER)) {
                return pos + 4;
            }
            if (regionMatchesIgnoreCase(hex, pos, FRAME_HEADER)) {
                return -1;
            }
            int topType = parseHexByte(hex, pos);
            if (topType < 0) {
                return -1;
            }
            int headerChars;
            int valueBytes;
            if (topType == DUAL_TOP_TLV_DEVICES) {
                headerChars = 6;
                if (pos + headerChars > len) {
                    return 0;
                }
                valueBytes = parseHexUint16(hex, pos + 2);
                if (valueBytes < 0) {
                    return -1;
                }
            } else if (topType == DUAL_TOP_TLV_SWITCH) {
                headerChars = 4;
                valueBytes = parseHexByte(hex, pos + 2);
                if (valueBytes != 1) {
                    return -1;
                }
            } else if (topType == DUAL_TOP_TLV_PRIORITY) {
                headerChars = 4;
                valueBytes = parseHexByte(hex, pos + 2);
                if (valueBytes != 1 && valueBytes != 7) {
                    return -1;
                }
            } else if (tlvCount > 0 && topType != 0x00) {
                // 兼容未来固件在已知顶层 TLV 后追加的新顶层 TLV（1 字节长度）。
                headerChars = 4;
                valueBytes = parseHexByte(hex, pos + 2);
                if (valueBytes < 0) {
                    return -1;
                }
            } else {
                return -1;
            }
            long nextPosLong = (long) pos + headerChars + valueBytes * 2L;
            if (nextPosLong + 4L > maxFrameChars) {
                return -1;
            }
            if (nextPosLong > len) {
                return 0;
            }
            pos = (int) nextPosLong;
            tlvCount++;
        }
    }

    private static boolean isCombinedBatteryFrame(String frame) {
        return frame != null
                && frame.length() == 26
                && isHex(frame)
                && frame.regionMatches(true, 0, "99EC800003", 0, 10)
                && frame.regionMatches(true, frame.length() - 4, FRAME_TRAILER, 0, 4);
    }

    private static boolean regionMatchesIgnoreCase(CharSequence source, int offset, String target) {
        int targetLen = target.length();
        if (offset < 0 || offset + targetLen > source.length()) {
            return false;
        }
        for (int i = 0; i < targetLen; i++) {
            char a = Character.toUpperCase(source.charAt(offset + i));
            char b = Character.toUpperCase(target.charAt(i));
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    private static int parseHexByte(CharSequence hex, int offset) {
        if (offset < 0 || offset + 2 > hex.length()) {
            return -1;
        }
        int hi = Character.digit(hex.charAt(offset), 16);
        int lo = Character.digit(hex.charAt(offset + 1), 16);
        if (hi < 0 || lo < 0) {
            return -1;
        }
        return (hi << 4) | lo;
    }

    private static int parseHexUint16(CharSequence hex, int offset) {
        int hi = parseHexByte(hex, offset);
        int lo = parseHexByte(hex, offset + 2);
        if (hi < 0 || lo < 0) {
            return -1;
        }
        return (hi << 8) | lo;
    }

    public static boolean isHex(String value) {
        if (value == null || value.isEmpty() || (value.length() & 1) != 0) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.digit(value.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    public static String normalizeMacAddress(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.replace(":", "").replace("-", "");
        if (!normalized.matches("[0-9a-fA-F]{12}")) {
            return null;
        }
        return normalized.toUpperCase(Locale.ROOT);
    }
}
