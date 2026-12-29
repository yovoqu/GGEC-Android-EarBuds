package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunCheckpoint;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基于本地 JSON 文件的原子写 {@link RunCheckpointStore} 实现（先写临时文件再原子重命名，防掉电损坏）。
 */
public final class FileRunCheckpointStore implements RunCheckpointStore {

    private static final String TAG = "FileRunCheckpointStore";
    private static final String SUFFIX = ".json";

    private final File rootDir;
    private final AgentLogger logger;

    public FileRunCheckpointStore(@NonNull File rootDir, @NonNull AgentLogger logger) {
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public synchronized void save(@NonNull RunCheckpoint checkpoint) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        if (!rootDir.exists() && !rootDir.mkdirs() && !rootDir.isDirectory()) {
            logger.w(TAG, "Failed to create checkpoint directory: " + rootDir.getAbsolutePath());
            return;
        }
        String safeName = sanitizeRunId(checkpoint.runId());
        Path target = new File(rootDir, safeName + SUFFIX).toPath();
        Path temp = new File(rootDir, safeName + ".tmp").toPath();
        try {
            byte[] payload = encode(checkpoint).toString().getBytes(StandardCharsets.UTF_8);
            Files.write(temp, payload);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | JSONException ex) {
            logger.w(TAG, "Failed to persist checkpoint runId=" + checkpoint.runId() + ": " + ex.getMessage());
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // ignore cleanup error
            }
        }
    }

    @Nullable
    @Override
    public synchronized RunCheckpoint load(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        File file = new File(rootDir, sanitizeRunId(runId) + SUFFIX);
        if (!file.isFile()) {
            return null;
        }
        return readFile(file);
    }

    @Override
    public synchronized void delete(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        Path target = new File(rootDir, sanitizeRunId(runId) + SUFFIX).toPath();
        try {
            Files.deleteIfExists(target);
        } catch (IOException ex) {
            logger.w(TAG, "Failed to delete checkpoint runId=" + runId + ": " + ex.getMessage());
        }
    }

    @NonNull
    @Override
    public synchronized List<RunCheckpoint> listAll() {
        if (!rootDir.isDirectory()) {
            return List.of();
        }
        File[] files = rootDir.listFiles((dir, name) -> name.endsWith(SUFFIX));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<RunCheckpoint> result = new ArrayList<>(files.length);
        for (File f : files) {
            RunCheckpoint cp = readFile(f);
            if (cp != null) {
                result.add(cp);
            }
        }
        return List.copyOf(result);
    }

    @Nullable
    private RunCheckpoint readFile(@NonNull File file) {
        try {
            String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            return decode(new JSONObject(raw));
        } catch (IOException | JSONException | IllegalArgumentException ex) {
            logger.w(TAG, "Failed to read checkpoint file=" + file.getName() + ": " + ex.getMessage());
            return null;
        }
    }

    @NonNull
    private static JSONObject encode(@NonNull RunCheckpoint cp) throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("runId", cp.runId());
        obj.put("sessionId", cp.sessionId());
        obj.put("activeAgentId", cp.activeAgentId());
        obj.put("state", cp.state().name());
        obj.put("stepCount", cp.stepCount());
        obj.put("toolCallsUsed", cp.toolCallsUsed());
        obj.put("handoffCount", cp.handoffCount());
        if (cp.pausedReason() != null) {
            obj.put("pausedReason", cp.pausedReason());
        }
        if (cp.dynamicContextNote() != null) {
            obj.put("dynamicContextNote", cp.dynamicContextNote());
        }
        obj.put("updatedAtMs", cp.updatedAtMs());
        return obj;
    }

    @NonNull
    private static RunCheckpoint decode(@NonNull JSONObject obj) throws JSONException {
        String pausedReason = obj.has("pausedReason") && !obj.isNull("pausedReason")
                ? obj.getString("pausedReason") : null;
        String dynamicNote = obj.has("dynamicContextNote") && !obj.isNull("dynamicContextNote")
                ? obj.getString("dynamicContextNote") : null;
        return new RunCheckpoint(
                obj.getString("runId"),
                obj.getString("sessionId"),
                obj.getString("activeAgentId"),
                AgentRunState.valueOf(obj.getString("state")),
                obj.optInt("stepCount", 0),
                obj.optInt("toolCallsUsed", 0),
                obj.optInt("handoffCount", 0),
                pausedReason,
                dynamicNote,
                obj.optLong("updatedAtMs", 0L));
    }

    @NonNull
    private static String sanitizeRunId(@NonNull String runId) {
        String sanitized = runId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return sanitized.isEmpty() ? "checkpoint" : sanitized;
    }
}
