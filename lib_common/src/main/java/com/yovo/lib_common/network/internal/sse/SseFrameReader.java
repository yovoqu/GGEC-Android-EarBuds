package com.yovo.lib_common.network.internal.sse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkSseEvent;

import java.io.IOException;
import java.io.InputStream;
import java.util.function.Consumer;

import okio.BufferedSource;
import okio.Okio;

/**
 * 符合 WHATWG / RFC 语义的 SSE 帧解析器（参考 OkHttp ServerSentEventReader）：
 * - 支持 CRLF (\r\n)、LF (\n)、CR (\r) 行尾；
 * - 跳过 UTF-8 BOM 和注释行（以 ':' 开头）；
 * - 支持 event / data（多行 '\n' 拼接）/ id / retry 字段；
 * - EOF 时自动刷新最后一个未以空行结尾的非空事件。
 */
public final class SseFrameReader {

    private SseFrameReader() {
    }

    public static void read(@NonNull InputStream inputStream, @NonNull Consumer<NetworkSseEvent> consumer)
            throws IOException {
        try (BufferedSource source = Okio.buffer(Okio.source(inputStream))) {
            read(source, consumer);
        }
    }

    public static void read(@NonNull BufferedSource source, @NonNull Consumer<NetworkSseEvent> consumer)
            throws IOException {
        String lastId = null;
        String eventId = null;
        String eventName = null;
        StringBuilder data = null;
        Long retryMillis = null;
        boolean firstLine = true;

        while (true) {
            String line = source.readUtf8Line();
            if (line == null) {
                dispatch(eventId, eventName, data, retryMillis, consumer);
                return;
            }
            if (firstLine) {
                firstLine = false;
                if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
            }
            if (line.isEmpty()) {
                if (data != null) {
                    lastId = eventId;
                }
                dispatch(eventId, eventName, data, retryMillis, consumer);
                eventId = lastId;
                eventName = null;
                data = null;
                retryMillis = null;
                continue;
            }
            if (line.charAt(0) == ':') {
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = "";
            if (colon >= 0 && colon + 1 < line.length()) {
                value = line.substring(colon + 1);
                if (!value.isEmpty() && value.charAt(0) == ' ') {
                    value = value.substring(1);
                }
            }
            switch (field) {
                case "event" -> eventName = value.isEmpty() ? null : value;
                case "data" -> {
                    if (data == null) {
                        data = new StringBuilder(value);
                    } else {
                        data.append('\n').append(value);
                    }
                }
                case "id" -> {
                    if (value.indexOf('\0') < 0) {
                        eventId = value.isEmpty() ? null : value;
                    }
                }
                case "retry" -> {
                    Long parsed = parseDigits(value);
                    if (parsed != null) {
                        retryMillis = parsed;
                    }
                }
                default -> {
                    // Ignore unknown SSE fields per specification.
                }
            }
        }
    }

    private static void dispatch(
            @Nullable String id,
            @Nullable String eventName,
            @Nullable StringBuilder data,
            @Nullable Long retryMillis,
            @NonNull Consumer<NetworkSseEvent> consumer) {
        if (data == null) {
            return;
        }
        consumer.accept(new NetworkSseEvent(id, eventName, data.toString(), retryMillis));
    }

    @Nullable
    private static Long parseDigits(@NonNull String value) {
        if (value.isEmpty()) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return null;
            }
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
