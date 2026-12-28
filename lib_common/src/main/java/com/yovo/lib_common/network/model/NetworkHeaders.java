package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 不可变的大小写不敏感 HTTP 请求/响应头集合（支持同名多值）。
 */
public final class NetworkHeaders {

    private static final NetworkHeaders EMPTY = new NetworkHeaders(Collections.emptyMap());

    private final Map<String, List<String>> entries;

    private NetworkHeaders(@NonNull Map<String, List<String>> source) {
        Map<String, List<String>> normalized = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, String> names = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : source.entrySet()) {
            String name = entry.getKey();
            if (name == null || name.isBlank()) {
                continue;
            }
            List<String> values = entry.getValue();
            if (values == null || values.isEmpty()) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            names.putIfAbsent(lower, name);
            List<String> existing = normalized.computeIfAbsent(names.get(lower), k -> new ArrayList<>());
            for (String value : values) {
                if (value != null) {
                    existing.add(value);
                }
            }
        }
        Map<String, List<String>> immutable = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, List<String>> entry : normalized.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
        }
        this.entries = Collections.unmodifiableMap(immutable);
    }

    @NonNull
    public static NetworkHeaders empty() {
        return EMPTY;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @NonNull
    public static NetworkHeaders of(@Nullable Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return EMPTY;
        }
        Builder builder = new Builder();
        builder.putAll(map);
        return builder.build();
    }

    @NonNull
    public static NetworkHeaders ofMultiMap(@Nullable Map<String, List<String>> map) {
        if (map == null || map.isEmpty()) {
            return EMPTY;
        }
        return new NetworkHeaders(map);
    }

    @Nullable
    public String first(@NonNull String name) {
        List<String> list = entries.get(name);
        return (list == null || list.isEmpty()) ? null : list.get(0);
    }

    @NonNull
    public List<String> values(@NonNull String name) {
        List<String> list = entries.get(name);
        return list == null ? Collections.emptyList() : list;
    }

    public boolean contains(@NonNull String name) {
        return entries.containsKey(name);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    @NonNull
    public Set<String> names() {
        return entries.keySet();
    }

    @NonNull
    public Map<String, String> toSingleValueMap() {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : entries.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    @NonNull
    public Map<String, List<String>> toMultiMap() {
        return entries;
    }

    @NonNull
    public Builder toBuilder() {
        Builder builder = new Builder();
        for (Map.Entry<String, List<String>> entry : entries.entrySet()) {
            for (String value : entry.getValue()) {
                builder.add(entry.getKey(), value);
            }
        }
        return builder;
    }

    @Nullable
    public String requestId() {
        String id = first("x-request-id");
        if (id == null || id.isBlank()) {
            id = first("request-id");
        }
        return (id == null || id.isBlank()) ? null : id;
    }

    @Nullable
    public Long retryAfterMillis() {
        return parseRetryAfterMillis(first("retry-after-ms"), first("Retry-After"));
    }

    /**
     * 解析 {@code retry-after-ms}、整数秒或 RFC-1123 日期格式的 {@code Retry-After} 响应头。
     */
    @Nullable
    public static Long parseRetryAfterMillis(@Nullable String retryAfterMs, @Nullable String retryAfter) {
        if (retryAfterMs != null) {
            Long parsed = parseNonNegativeLong(retryAfterMs.trim());
            if (parsed != null) {
                return parsed;
            }
        }
        if (retryAfter != null) {
            String trimmed = retryAfter.trim();
            Long seconds = parseNonNegativeLong(trimmed);
            if (seconds != null) {
                return seconds * 1000L;
            }
            try {
                ZonedDateTime when = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
                return Math.max(0L, Duration.between(ZonedDateTime.now(), when).toMillis());
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static Long parseNonNegativeLong(@NonNull String value) {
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

    @Override
    public String toString() {
        return entries.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NetworkHeaders other)) {
            return false;
        }
        return entries.equals(other.entries);
    }

    @Override
    public int hashCode() {
        return Objects.hash(entries);
    }

    public static final class Builder {
        private final Map<String, List<String>> map = new LinkedHashMap<>();

        @NonNull
        public Builder set(@NonNull String name, @NonNull String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            removeAll(name);
            List<String> list = new ArrayList<>();
            list.add(value);
            map.put(name, list);
            return this;
        }

        @NonNull
        public Builder add(@NonNull String name, @NonNull String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            String existingKey = findKey(name);
            String key = existingKey != null ? existingKey : name;
            map.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
            return this;
        }

        @NonNull
        public Builder setIfAbsent(@NonNull String name, @NonNull String value) {
            if (findKey(name) == null) {
                set(name, value);
            }
            return this;
        }

        @NonNull
        public Builder putAll(@Nullable Map<String, String> headers) {
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        set(entry.getKey(), entry.getValue());
                    }
                }
            }
            return this;
        }

        @NonNull
        public Builder putAll(@Nullable NetworkHeaders headers) {
            if (headers != null) {
                for (Map.Entry<String, List<String>> entry : headers.entries.entrySet()) {
                    removeAll(entry.getKey());
                    map.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                }
            }
            return this;
        }

        @NonNull
        public Builder removeAll(@NonNull String name) {
            String key = findKey(name);
            if (key != null) {
                map.remove(key);
            }
            return this;
        }

        @NonNull
        public NetworkHeaders build() {
            return map.isEmpty() ? EMPTY : new NetworkHeaders(map);
        }

        @Nullable
        private String findKey(@NonNull String name) {
            for (String existing : map.keySet()) {
                if (existing.equalsIgnoreCase(name)) {
                    return existing;
                }
            }
            return null;
        }
    }
}
