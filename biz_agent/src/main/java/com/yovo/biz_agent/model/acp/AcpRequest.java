package com.yovo.biz_agent.model.acp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * ACP（Agent Client Protocol）JSON-RPC 2.0 请求消息契约（纯 Java 21，进程内/跨进程传输无关）。
 */
public record AcpRequest(
        @NonNull String jsonrpc,
        @Nullable String id,
        @NonNull String method,
        @NonNull String paramsJson) {

    public static final String JSON_RPC_VERSION = "2.0";

    public AcpRequest {
        Objects.requireNonNull(jsonrpc, "jsonrpc");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(paramsJson, "paramsJson");
        if (method.isBlank()) {
            throw new IllegalArgumentException("ACP method must not be blank");
        }
    }

    @NonNull
    public static AcpRequest of(@Nullable String id, @NonNull String method, @NonNull String paramsJson) {
        return new AcpRequest(JSON_RPC_VERSION, id, method, paramsJson);
    }

    public boolean isNotification() {
        return id == null || id.isBlank();
    }
}
