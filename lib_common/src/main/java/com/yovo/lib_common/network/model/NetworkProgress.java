package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;

/**
 * 传输进度快照（上传或下载），含速率与完成标记。
 */
public final class NetworkProgress {

    private final long bytesTransferred;
    private final long totalBytes;
    private final long bytesPerSecond;
    private final long elapsedMillis;
    private final boolean done;

    public NetworkProgress(
            long bytesTransferred,
            long totalBytes,
            long bytesPerSecond,
            long elapsedMillis,
            boolean done) {
        this.bytesTransferred = Math.max(0L, bytesTransferred);
        this.totalBytes = totalBytes;
        this.bytesPerSecond = Math.max(0L, bytesPerSecond);
        this.elapsedMillis = Math.max(0L, elapsedMillis);
        this.done = done;
    }

    public long bytesTransferred() {
        return bytesTransferred;
    }

    /** 未知总长度时为 -1。 */
    public long totalBytes() {
        return totalBytes;
    }

    /** 0..100；未知总长度时为 -1。 */
    public int percent() {
        if (totalBytes <= 0L) {
            return done ? 100 : -1;
        }
        return (int) Math.min(100L, (bytesTransferred * 100L) / totalBytes);
    }

    public long bytesPerSecond() {
        return bytesPerSecond;
    }

    public long elapsedMillis() {
        return elapsedMillis;
    }

    public boolean done() {
        return done;
    }

    @NonNull
    @Override
    public String toString() {
        return "NetworkProgress{" + bytesTransferred + "/" + totalBytes + " (" + percent() + "%), "
                + bytesPerSecond + " B/s, done=" + done + "}";
    }
}
