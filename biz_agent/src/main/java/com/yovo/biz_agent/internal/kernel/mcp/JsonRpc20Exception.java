package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 标准 JSON-RPC 2.0 协议错误异常。
 */
public final class JsonRpc20Exception extends RuntimeException {

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;
    public static final int REQUEST_CANCELLED = -32800;
    public static final int PERMISSION_DENIED = -32001;

    private final int code;
    @Nullable
    private final String dataJson;

    public JsonRpc20Exception(int code, @NonNull String message) {
        this(code, message, null);
    }

    public JsonRpc20Exception(int code, @NonNull String message, @Nullable String dataJson) {
        super(Objects.requireNonNull(message, "message"));
        this.code = code;
        this.dataJson = dataJson;
    }

    public int code() {
        return code;
    }

    @Nullable
    public String dataJson() {
        return dataJson;
    }
}
