package com.yovo.biz_agent.model.acp;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * ACP JSON-RPC 2.0 服务端主动推送通知（用于 {@code session/update}、{@code session/request_permission} 等事件）。
 */
public record AcpNotification(
        @NonNull String jsonrpc,
        @NonNull String method,
        @NonNull String paramsJson) {

    public AcpNotification {
        Objects.requireNonNull(jsonrpc, "jsonrpc");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(paramsJson, "paramsJson");
    }

    @NonNull
    public static AcpNotification of(@NonNull String method, @NonNull String paramsJson) {
        return new AcpNotification(AcpRequest.JSON_RPC_VERSION, method, paramsJson);
    }
}
