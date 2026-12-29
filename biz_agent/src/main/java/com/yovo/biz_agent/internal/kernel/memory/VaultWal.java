package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 本地文档记忆库崩溃安全写前日志（Atomic WAL）：
 * 写操作先 append+fsync 到 wal.jsonl，完成原子文件更新后写入 COMMIT 标记；
 * 启动时自动识别未提交记录进行重放恢复，定期执行日志压缩（Compaction）。
 */
public final class VaultWal {

    private static final String TAG = "VaultWal";

    public static final String OP_UPSERT_FACT = "UPSERT_FACT";
    public static final String OP_DELETE_FACT = "DELETE_FACT";
    public static final String OP_APPEND_EPISODE = "APPEND_EPISODE";
    public static final String OP_UPSERT_CORE = "UPSERT_CORE";
    public static final String OP_UPSERT_RELATION = "UPSERT_RELATION";
    public static final String OP_INVALIDATE_RELATION = "INVALIDATE_RELATION";

    public record PendingEntry(
            @NonNull String txId,
            @NonNull String op,
            @NonNull String targetId,
            @NonNull String payloadJson) {
    }

    private final File walFile;
    private final AgentLogger logger;

    public VaultWal(@NonNull File indexDir, @NonNull AgentLogger logger) {
        this.walFile = new File(Objects.requireNonNull(indexDir, "indexDir"), "wal.jsonl");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public File walFile() {
        return walFile;
    }

    @NonNull
    public synchronized String begin(@NonNull String op, @NonNull String targetId, @NonNull String payloadJson) {
        String txId = UUID.randomUUID().toString();
        try {
            JSONObject line = new JSONObject();
            line.put("phase", "BEGIN");
            line.put("txId", txId);
            line.put("op", op);
            line.put("targetId", targetId);
            line.put("payload", payloadJson);
            AtomicFileCodec.appendLineFsync(walFile, line.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "WAL begin failed op=" + op, ex);
        }
        return txId;
    }

    public synchronized void commit(@NonNull String txId) {
        try {
            JSONObject line = new JSONObject();
            line.put("phase", "COMMIT");
            line.put("txId", txId);
            AtomicFileCodec.appendLineFsync(walFile, line.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "WAL commit failed txId=" + txId, ex);
        }
    }

    /** 读取启动时未提交的 WAL 条目（用于崩溃恢复重放）。 */
    @NonNull
    public synchronized List<PendingEntry> readUncommitted() {
        List<PendingEntry> begins = new ArrayList<>();
        Set<String> committed = new HashSet<>();
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(walFile);
            if (raw == null || raw.isBlank()) {
                return List.of();
            }
            for (String line : raw.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    JSONObject obj = new JSONObject(trimmed);
                    String phase = obj.optString("phase", "");
                    String txId = obj.optString("txId", "");
                    if ("COMMIT".equals(phase)) {
                        committed.add(txId);
                    } else if ("BEGIN".equals(phase)) {
                        begins.add(new PendingEntry(
                                txId,
                                obj.optString("op", ""),
                                obj.optString("targetId", ""),
                                obj.optString("payload", "")));
                    }
                } catch (JSONException ignored) {
                    // 半截尾行忽略（未完成 fsync）
                }
            }
        } catch (IOException ex) {
            logger.e(TAG, "WAL read failed", ex);
            return List.of();
        }
        List<PendingEntry> uncommitted = new ArrayList<>();
        for (PendingEntry entry : begins) {
            if (!committed.contains(entry.txId())) {
                uncommitted.add(entry);
            }
        }
        return List.copyOf(uncommitted);
    }

    public synchronized void compact() {
        try {
            AtomicFileCodec.writeUtf8Atomic(walFile, "");
        } catch (IOException ex) {
            logger.e(TAG, "WAL compact failed", ex);
        }
    }
}
