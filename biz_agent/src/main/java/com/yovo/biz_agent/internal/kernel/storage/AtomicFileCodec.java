package com.yovo.biz_agent.internal.kernel.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** 纯 Java 崩溃安全原子文件读写原语（tmp + fsync + atomic move）。 */
public final class AtomicFileCodec {

    private AtomicFileCodec() {
    }

    public static void writeUtf8Atomic(@NonNull File target, @NonNull String content) throws IOException {
        writeBytesAtomic(target, content.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeBytesAtomic(@NonNull File target, @NonNull byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("Cannot create parent dir: " + parent.getAbsolutePath());
        }
        File tmp = new File(parent, target.getName() + ".tmp." + System.nanoTime());
        boolean moved = false;
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
                fos.getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved && tmp.exists()) {
                try {
                    Files.deleteIfExists(tmp.toPath());
                } catch (IOException ignored) {
                }
            }
        }
    }

    @Nullable
    public static byte[] readBytesOrNull(@NonNull File target) throws IOException {
        if (!target.exists() || !target.isFile()) {
            return null;
        }
        return Files.readAllBytes(target.toPath());
    }

    public static void appendLineFsync(@NonNull File target, @NonNull String line) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("Cannot create parent dir: " + parent.getAbsolutePath());
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(target, true)) {
            fos.write(bytes);
            fos.flush();
            fos.getFD().sync();
        }
    }

    @Nullable
    public static String readUtf8OrNull(@NonNull File target) throws IOException {
        if (!target.exists() || !target.isFile()) {
            return null;
        }
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    public static void quarantineCorrupt(@NonNull File target, long timestampMs) {
        if (!target.exists()) {
            return;
        }
        File corrupt = new File(target.getParentFile(), target.getName() + ".corrupt." + timestampMs);
        try {
            Files.move(target.toPath(), corrupt.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }
}
