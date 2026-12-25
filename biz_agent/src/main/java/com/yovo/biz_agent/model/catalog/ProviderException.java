package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 平台目录、远端模型拉取与延迟测速操作的统一脱敏异常。 */
public final class ProviderException extends RuntimeException {

    private final ProviderErrorKind kind;

    public ProviderException(
            @NonNull ProviderErrorKind kind,
            @NonNull String message,
            @Nullable Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    @NonNull
    public ProviderErrorKind kind() {
        return kind;
    }
}
