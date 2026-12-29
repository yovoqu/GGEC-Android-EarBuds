package com.yovo.biz_agent.model.acp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * ACP JSON-RPC 2.0 响应消息契约（结果与错误严格二选一）。
 */
public record AcpResponse(
        @NonNull String jsonrpc,
        @Nullable String id,
        @Nullable String resultJson,
        @Nullable AcpError error) {

    public record AcpError(int code, @NonNull String message, @Nullable String dataJson) {
        public static final int PARSE_ERROR = -32700;
        public static final int INVALID_REQUEST = -32600;
        public static final int METHOD_NOT_FOUND = -32601;
        public static final int INVALID_PARAMS = -32602;
        public static final int INTERNAL_ERROR = -32603;

        public AcpError {
            Objects.requireNonNull(message, "message");
        }
    }

    public AcpResponse {
        Objects.requireNonNull(jsonrpc, "jsonrpc");
    }

    @NonNull
    public static AcpResponse ok(@Nullable String id, @NonNull String resultJson) {
        return new AcpResponse(AcpRequest.JSON_RPC_VERSION, id, Objects.requireNonNull(resultJson, "resultJson"), null);
    }

    @NonNull
    public static AcpResponse error(@Nullable String id, int code, @NonNull String message) {
        return new AcpResponse(AcpRequest.JSON_RPC_VERSION, id, null, new AcpError(code, message, null));
    }

    public boolean isSuccess() {
        return error == null;
    }
}
