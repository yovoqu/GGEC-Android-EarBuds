package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 持久化增量压缩检查点存储契约（支持纯内存与基于 {@link AtomicFileCodec} 的原子文件双实现）。
 */
public interface CompactionCheckpointStore {

    @Nullable
    CompactionCheckpoint load(@NonNull String sessionId);

    void save(@NonNull CompactionCheckpoint checkpoint);

    void delete(@NonNull String sessionId);

    void clearAll();

    @NonNull
    static CompactionCheckpointStore inMemory() {
        return new InMemoryCompactionCheckpointStore();
    }

    @NonNull
    static CompactionCheckpointStore fileBacked(@NonNull File rootDir, @NonNull AgentLogger logger) {
        return new FileCompactionCheckpointStore(rootDir, logger);
    }

    /** 纯内存检查点存储（适用于测试或无持久化目录场景）。 */
    final class InMemoryCompactionCheckpointStore implements CompactionCheckpointStore {

        private final Map<String, CompactionCheckpoint> checkpoints = new ConcurrentHashMap<>();

        @Nullable
        @Override
        public CompactionCheckpoint load(@NonNull String sessionId) {
            Objects.requireNonNull(sessionId, "sessionId");
            return checkpoints.get(sessionId);
        }

        @Override
        public void save(@NonNull CompactionCheckpoint checkpoint) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            checkpoints.put(checkpoint.sessionId(), checkpoint);
        }

        @Override
        public void delete(@NonNull String sessionId) {
            Objects.requireNonNull(sessionId, "sessionId");
            checkpoints.remove(sessionId);
        }

        @Override
        public void clearAll() {
            checkpoints.clear();
        }
    }

    /** 基于 {@link AtomicFileCodec} 的崩溃安全原子文件检查点存储（带内存读缓存，绿/黄区零磁盘 IO）。 */
    final class FileCompactionCheckpointStore implements CompactionCheckpointStore {

        private static final String TAG = "CompactionCheckpointStore";
        private static final int SCHEMA_VERSION = 1;

        private final File checkpointsDir;
        private final AgentLogger logger;
        private final Map<String, CompactionCheckpoint> cache = new ConcurrentHashMap<>();

        public FileCompactionCheckpointStore(@NonNull File rootDir, @NonNull AgentLogger logger) {
            Objects.requireNonNull(rootDir, "rootDir");
            this.checkpointsDir = new File(rootDir, "compaction_checkpoints");
            this.logger = Objects.requireNonNull(logger, "logger");
        }

        @Nullable
        @Override
        public synchronized CompactionCheckpoint load(@NonNull String sessionId) {
            Objects.requireNonNull(sessionId, "sessionId");
            CompactionCheckpoint cached = cache.get(sessionId);
            if (cached != null) {
                return cached;
            }
            File file = fileFor(sessionId);
            try {
                String raw = AtomicFileCodec.readUtf8OrNull(file);
                if (raw == null || raw.isBlank()) {
                    return null;
                }
                JSONObject root = new JSONObject(raw);
                if (root.optInt("v", -1) != SCHEMA_VERSION) {
                    return null;
                }
                String anchor = root.has("clearingAnchorMessageId") && !root.isNull("clearingAnchorMessageId")
                        ? root.optString("clearingAnchorMessageId", null)
                        : null;
                Map<String, String> offloadedArtifacts = new LinkedHashMap<>();
                JSONObject offloadedObj = root.optJSONObject("offloadedToolArtifacts");
                if (offloadedObj != null) {
                    Iterator<String> keys = offloadedObj.keys();
                    while (keys.hasNext()) {
                        String callId = keys.next();
                        String uri = offloadedObj.optString(callId, "").trim();
                        if (!callId.isBlank() && !uri.isEmpty()) {
                            offloadedArtifacts.put(callId, uri);
                        }
                    }
                }
                CompactionCheckpoint loaded = new CompactionCheckpoint(
                        root.getString("sessionId"),
                        root.getString("upToMessageId"),
                        root.optInt("compactedMessageCount", 0),
                        root.getString("structuredSummary"),
                        root.optLong("createdAtMs", 0L),
                        anchor,
                        offloadedArtifacts);
                cache.put(sessionId, loaded);
                return loaded;
            } catch (IOException | JSONException ex) {
                logger.e(TAG, "Failed to load compaction checkpoint sessionId=" + sessionId, ex);
                AtomicFileCodec.quarantineCorrupt(file, System.currentTimeMillis());
                return null;
            }
        }

        @Override
        public synchronized void save(@NonNull CompactionCheckpoint checkpoint) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            try {
                JSONObject root = new JSONObject();
                root.put("v", SCHEMA_VERSION);
                root.put("sessionId", checkpoint.sessionId());
                root.put("upToMessageId", checkpoint.upToMessageId());
                root.put("compactedMessageCount", checkpoint.compactedMessageCount());
                root.put("structuredSummary", checkpoint.structuredSummary());
                root.put("createdAtMs", checkpoint.createdAtMs());
                if (checkpoint.clearingAnchorMessageId() != null) {
                    root.put("clearingAnchorMessageId", checkpoint.clearingAnchorMessageId());
                }
                if (!checkpoint.offloadedToolArtifacts().isEmpty()) {
                    JSONObject offloadedObj = new JSONObject();
                    for (Map.Entry<String, String> entry : checkpoint.offloadedToolArtifacts().entrySet()) {
                        offloadedObj.put(entry.getKey(), entry.getValue());
                    }
                    root.put("offloadedToolArtifacts", offloadedObj);
                }
                AtomicFileCodec.writeUtf8Atomic(fileFor(checkpoint.sessionId()), root.toString());
                cache.put(checkpoint.sessionId(), checkpoint);
            } catch (IOException | JSONException ex) {
                logger.e(TAG, "Failed to save compaction checkpoint sessionId=" + checkpoint.sessionId(), ex);
                // 保持内存态可用，避免主对话中断
                cache.put(checkpoint.sessionId(), checkpoint);
            }
        }

        @Override
        public synchronized void delete(@NonNull String sessionId) {
            Objects.requireNonNull(sessionId, "sessionId");
            cache.remove(sessionId);
            File file = fileFor(sessionId);
            if (file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }

        @Override
        public synchronized void clearAll() {
            cache.clear();
            File[] files = checkpointsDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile()) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        }

        @NonNull
        private File fileFor(@NonNull String sessionId) {
            String safe = sessionId.replaceAll("[^A-Za-z0-9._-]", "_");
            if (safe.isBlank()) {
                safe = "default";
            }
            return new File(checkpointsDir, safe + ".json");
        }
    }
}
