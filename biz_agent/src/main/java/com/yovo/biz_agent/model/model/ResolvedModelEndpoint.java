package com.yovo.biz_agent.model.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 仅在底层传输调用瞬间使用的已解析模型端点（含凭据）。
 * 严禁存入快照、会话文件、记忆库或日志；{@link #toString()} 永久脱敏。
 */
public record ResolvedModelEndpoint(
        @NonNull ModelDescriptor descriptor,
        @NonNull String baseUrl,
        @NonNull String apiKey,
        @NonNull String protocolId,
        @Nullable String voice) {

    public ResolvedModelEndpoint {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(apiKey, "apiKey");
        Objects.requireNonNull(protocolId, "protocolId");
    }

    @NonNull
    @Override
    public String toString() {
        return "ResolvedModelEndpoint{ref=" + descriptor.ref().key()
                + ", baseUrl=" + baseUrl
                + ", protocol=" + protocolId
                + ", apiKey=***}";
    }
}
