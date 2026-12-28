package com.yovo.lib_common.network.internal.cache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.model.NetworkCacheEntry;
import com.yovo.lib_common.network.model.NetworkHeaders;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 基于 SHA-256 文件名与原子临时文件替换的磁盘缓存（无 Java 序列化漏洞）。
 */
public final class DiskNetworkCacheStore implements NetworkCacheStore {

    private static final int FORMAT_VERSION = 1;

    private final File directory;
    private final long maxBytes;
    private final Object lock = new Object();

    public DiskNetworkCacheStore(@NonNull File directory, long maxBytes) {
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be > 0");
        }
        this.directory = directory;
        this.maxBytes = maxBytes;
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IllegalStateException("Cannot create cache directory: " + directory);
        }
    }

    @Nullable
    @Override
    public NetworkCacheEntry get(@NonNull String key) {
        File file = fileFor(key);
        synchronized (lock) {
            if (!file.isFile()) {
                return null;
            }
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                int version = in.readInt();
                if (version != FORMAT_VERSION) {
                    return null;
                }
                int statusCode = in.readInt();
                String statusMessage = in.readBoolean() ? in.readUTF() : null;
                long storedAt = in.readLong();
                long expiresAt = in.readLong();
                int headerCount = in.readInt();
                NetworkHeaders.Builder headers = NetworkHeaders.builder();
                for (int i = 0; i < headerCount; i++) {
                    String name = in.readUTF();
                    String value = in.readUTF();
                    headers.add(name, value);
                }
                int bodyLen = in.readInt();
                byte[] body = new byte[Math.max(0, bodyLen)];
                in.readFully(body);
                return new NetworkCacheEntry(statusCode, statusMessage, headers.build(), body, storedAt, expiresAt);
            } catch (IOException ignored) {
                return null;
            }
        }
    }

    @Override
    public void put(@NonNull String key, @NonNull NetworkCacheEntry entry) {
        byte[] body = entry.body();
        if (body.length > maxBytes) {
            return;
        }
        File target = fileFor(key);
        File temp = new File(directory, target.getName() + ".tmp");
        synchronized (lock) {
            try {
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))) {
                    out.writeInt(FORMAT_VERSION);
                    out.writeInt(entry.statusCode());
                    if (entry.statusMessage() != null) {
                        out.writeBoolean(true);
                        out.writeUTF(entry.statusMessage());
                    } else {
                        out.writeBoolean(false);
                    }
                    out.writeLong(entry.storedAtMillis());
                    out.writeLong(entry.expiresAtMillis());
                    int count = 0;
                    for (List<String> values : entry.headers().toMultiMap().values()) {
                        count += values.size();
                    }
                    out.writeInt(count);
                    for (Map.Entry<String, List<String>> h : entry.headers().toMultiMap().entrySet()) {
                        for (String value : h.getValue()) {
                            out.writeUTF(h.getKey());
                            out.writeUTF(value);
                        }
                    }
                    out.writeInt(body.length);
                    out.write(body);
                }
                if (target.exists() && !target.delete()) {
                    return;
                }
                if (!temp.renameTo(target)) {
                    temp.delete();
                }
                evictIfNeeded();
            } catch (IOException ignored) {
                temp.delete();
            }
        }
    }

    @Override
    public void remove(@NonNull String key) {
        synchronized (lock) {
            fileFor(key).delete();
        }
    }

    @Override
    public void clear() {
        synchronized (lock) {
            File[] files = directory.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isFile()) {
                        file.delete();
                    }
                }
            }
        }
    }

    private void evictIfNeeded() {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".cache"));
        if (files == null || files.length == 0) {
            return;
        }
        long total = 0L;
        for (File f : files) {
            total += f.length();
        }
        if (total <= maxBytes) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            if (total <= maxBytes) {
                break;
            }
            long len = f.length();
            if (f.delete()) {
                total -= len;
            }
        }
    }

    @NonNull
    private File fileFor(@NonNull String key) {
        return new File(directory, sha256Hex(key) + ".cache");
    }

    @NonNull
    private static String sha256Hex(@NonNull String key) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
