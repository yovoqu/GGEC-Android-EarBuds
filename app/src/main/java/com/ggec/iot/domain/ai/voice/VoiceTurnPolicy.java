package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Optional;

/**
 * 语音对话轮次控制策略（纯粹的模式标识与持久化键值，不包含具体调度实现）：
 * <ul>
 *   <li>{@link #BARGE_IN}（实时打断）：助手播报期间允许用户随时插话打断；</li>
 *   <li>{@link #TURN_BY_TURN}（一问一答）：助手发声期间闭合上行闸门，听完回复再说下一句。</li>
 * </ul>
 */
public enum VoiceTurnPolicy {

    /**
     * 实时打断：助手发声期间保持上行开启，支持随时插话打断。
     */
    BARGE_IN("barge_in"),

    /**
     * 一问一答：单向交替轮流发言。助手发声期间闭合上行闸门，播报清晰连贯，不受环境人声打扰。
     */
    TURN_BY_TURN("turn_by_turn");

    private final String id;

    VoiceTurnPolicy(@NonNull String id) {
        this.id = id;
    }

    /** 持久化与跨层传递使用的稳定标识。 */
    @NonNull
    public String id() {
        return id;
    }

    /** 新装应用的缺省交流模式：默认实时打断，并随时支持按住 AI 形象强制打断发送即时消息。 */
    @NonNull
    public static VoiceTurnPolicy defaultMode() {
        return BARGE_IN;
    }

    /** 持久化值是 {@link #id()}；解析不出来就是空的，由解码方按文档损坏处理。 */
    @NonNull
    public static Optional<VoiceTurnPolicy> fromId(@Nullable String id) {
        if (id == null) {
            return Optional.empty();
        }
        for (VoiceTurnPolicy mode : values()) {
            if (mode.id.equals(id)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }

    /** 兼容旧版持久化键 {@code defaultDuplex} 的取值迁移（{@code full_duplex} / {@code half_duplex}）。 */
    @NonNull
    public static Optional<VoiceTurnPolicy> fromLegacyDuplexId(@Nullable String id) {
        if (id == null) {
            return Optional.empty();
        }
        return switch (id) {
            case "full_duplex" -> Optional.of(BARGE_IN);
            case "half_duplex" -> Optional.of(TURN_BY_TURN);
            default -> Optional.empty();
        };
    }
}
