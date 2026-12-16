package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * OpenAI Realtime GA {@code POST /v1/realtime/client_secrets} 签发的短时效客户端密钥（{@code ek_...}）。
 *
 * <p>生产环境中建议由受信任服务端签发此密钥后下发给移动端建连，避免把长期 {@code sk-...}
 * 暴露在客户端。</p>
 *
 * @param value                  临时密钥字符串（通常以 {@code ek_} 开头）
 * @param expiresAtEpochSeconds  过期时间戳（Unix 秒）
 */
public record YoRealtimeClientSecret(@NonNull String value, long expiresAtEpochSeconds) {

    public YoRealtimeClientSecret {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("client secret value is required");
        }
        if (expiresAtEpochSeconds <= 0L) {
            throw new IllegalArgumentException("expiresAtEpochSeconds must be positive");
        }
    }
}
