package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 不可变 SSE 事件快照。
 */
public final class AiSseEvent {

    @Nullable
    private final String event;
    @NonNull
    private final String data;

    public AiSseEvent(@Nullable String event, @NonNull String data) {
        this.event = event;
        this.data = Objects.requireNonNull(data, "data");
    }

    @Nullable
    public String event() {
        return event;
    }

    @NonNull
    public String data() {
        return data;
    }
}
