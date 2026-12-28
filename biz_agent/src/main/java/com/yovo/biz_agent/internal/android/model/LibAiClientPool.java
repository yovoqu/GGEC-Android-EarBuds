package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.catalog.YoPlatformSettings;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 共享 {@link YoAiClient} 连接池（租约制）：供文本流式对话、向量嵌入、Token 计数、远端模型拉取与延迟测速复用 OkHttp 连接池。
 * 密钥仅参与 SHA-256 指纹计算，不以明文作为缓存键驻留内存。
 */
public final class LibAiClientPool implements AutoCloseable {

    private static final int CAPACITY = 4;
    private static final long CONNECT_TIMEOUT_MILLIS = 15_000L;
    private static final long READ_TIMEOUT_MILLIS = 120_000L;
    private static final long WRITE_TIMEOUT_MILLIS = 30_000L;

    public interface Lease extends AutoCloseable {
        @NonNull
        YoAiClient client();

        @Override
        void close();
    }

    private final Executor callbackExecutor;
    private final Object lock = new Object();
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(8, 0.75f, true);

    public LibAiClientPool(@NonNull Executor callbackExecutor) {
        this.callbackExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");
    }

    @NonNull
    public Lease acquire(
            @NonNull String instanceId,
            @NonNull String templateId,
            @NonNull String baseUrl,
            @NonNull String apiKey) {
        String effectiveTemplate = normalizeTemplateId(templateId, baseUrl);
        String fingerprint = fingerprint(instanceId, effectiveTemplate, baseUrl, apiKey);
        List<YoAiClient> closing = new ArrayList<>();
        Entry entry;
        synchronized (lock) {
            entry = entries.get(fingerprint);
            if (entry == null) {
                entry = new Entry(instanceId, fingerprint, create(instanceId, effectiveTemplate, baseUrl, apiKey));
                entries.put(fingerprint, entry);
                retireOtherClientsOf(entry, closing);
            }
            entry.leases++;
            evictIdleBeyondCapacity(closing);
        }
        closeAll(closing);
        return new LeaseImpl(entry);
    }

    int leasesInUse() {
        synchronized (lock) {
            int total = 0;
            for (Entry entry : entries.values()) {
                total += entry.leases;
            }
            return total;
        }
    }

    @Override
    public void close() {
        List<YoAiClient> closing = new ArrayList<>();
        synchronized (lock) {
            for (Entry entry : entries.values()) {
                entry.retired = true;
                if (entry.leases == 0) {
                    closing.add(entry.client);
                }
            }
            entries.clear();
        }
        closeAll(closing);
    }

    private void release(@NonNull Entry entry) {
        List<YoAiClient> closing = new ArrayList<>();
        synchronized (lock) {
            entry.leases--;
            if (entry.retired && entry.leases == 0) {
                entries.remove(entry.fingerprint, entry);
                closing.add(entry.client);
            }
            evictIdleBeyondCapacity(closing);
        }
        closeAll(closing);
    }

    @NonNull
    private YoAiClient create(
            @NonNull String instanceId,
            @NonNull String templateId,
            @NonNull String baseUrl,
            @NonNull String apiKey) {
        YoPlatform platform = YoPlatformCatalog.standard().create(
                YoPlatformSettings.builder(templateId)
                        .instanceId(instanceId)
                        .apiKey(apiKey)
                        .baseUrl(baseUrl)
                        .build());
        return YoAiClient.builder()
                .platform(platform)
                .maxRetries(2)
                .connectTimeoutMillis(CONNECT_TIMEOUT_MILLIS)
                .readTimeoutMillis(READ_TIMEOUT_MILLIS)
                .writeTimeoutMillis(WRITE_TIMEOUT_MILLIS)
                .callbackExecutor(callbackExecutor)
                .build();
    }

    @NonNull
    static String normalizeTemplateId(@NonNull String templateId, @NonNull String baseUrl) {
        String trimmed = templateId.trim();
        if (!trimmed.isEmpty() && YoPlatformCatalog.standard().find(trimmed) != null) {
            return trimmed;
        }
        if (baseUrl.toLowerCase(Locale.ROOT).contains("generativelanguage.googleapis.com")) {
            return GeminiPlatform.ID;
        }
        return YoPlatformCatalog.OPENAI_COMPATIBLE;
    }

    private void retireOtherClientsOf(@NonNull Entry fresh, @NonNull List<YoAiClient> closing) {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry other = iterator.next().getValue();
            if (other == fresh || !other.instanceId.equals(fresh.instanceId)) {
                continue;
            }
            other.retired = true;
            if (other.leases == 0) {
                iterator.remove();
                closing.add(other.client);
            }
        }
    }

    private void evictIdleBeyondCapacity(@NonNull List<YoAiClient> closing) {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (entries.size() > CAPACITY && iterator.hasNext()) {
            Entry candidate = iterator.next().getValue();
            if (candidate.leases == 0) {
                iterator.remove();
                closing.add(candidate.client);
            }
        }
    }

    private static void closeAll(@NonNull List<YoAiClient> clients) {
        for (YoAiClient client : clients) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
    }

    @NonNull
    static String fingerprint(
            @NonNull String instanceId,
            @NonNull String templateId,
            @NonNull String baseUrl,
            @NonNull String apiKey) {
        return instanceId + '\n' + templateId + '\n' + baseUrl + '\n' + sha256(apiKey);
    }

    @NonNull
    private static String sha256(@NonNull String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class Entry {
        final String instanceId;
        final String fingerprint;
        final YoAiClient client;
        int leases;
        boolean retired;

        Entry(@NonNull String instanceId, @NonNull String fingerprint, @NonNull YoAiClient client) {
            this.instanceId = instanceId;
            this.fingerprint = fingerprint;
            this.client = client;
        }
    }

    private final class LeaseImpl implements Lease {
        private final Entry entry;
        private final AtomicBoolean released = new AtomicBoolean();

        LeaseImpl(@NonNull Entry entry) {
            this.entry = entry;
        }

        @NonNull
        @Override
        public YoAiClient client() {
            return entry.client;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                release(entry);
            }
        }
    }
}
