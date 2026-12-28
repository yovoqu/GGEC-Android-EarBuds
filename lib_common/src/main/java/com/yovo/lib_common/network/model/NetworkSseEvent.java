package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 不可变 SSE（Server-Sent Events）事件模型。
 */
public final class NetworkSseEvent {

    @Nullable
    private final String id;
    @Nullable
    private final String event;
    @NonNull
    private final String data;
    @Nullable
    private final Long retryMillis;

    public NetworkSseEvent(
            @Nullable String id,
            @Nullable String event,
            @NonNull String data,
            @Nullable Long retryMillis) {
        this.id = id;
        this.event = event;
        this.data = Objects.requireNonNull(data, "data");
        this.retryMillis = retryMillis;
    }

    @Nullable
    public String id() {
        return id;
    }

    @Nullable
    public String event() {
        return event;
    }

    @NonNull
    public String data() {
        return data;
    }

    @Nullable
    public Long retryMillis() {
        return retryMillis;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NetworkSseEvent other)) {
            return false;
        }
        return Objects.equals(id, other.id)
                && Objects.equals(event, other.event)
                && data.equals(other.data)
                && Objects.equals(retryMillis, other.retryMillis);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, event, data, retryMillis);
    }

    @Override
    public String toString() {
        return "NetworkSseEvent{id='" + id + "', event='" + event + "', data='" + data + "', retryMillis=" + retryMillis + '}';
    }
}
