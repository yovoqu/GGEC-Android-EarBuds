package com.yovo.biz_agent.internal.kernel.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.CheckpointStore;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 本地原子文件 Workflow 断点持久化（v=1）。 */
public final class FileCheckpointStore implements CheckpointStore {

    private static final String TAG = "FileCheckpointStore";
    private static final int SCHEMA_VERSION = 1;

    private final File checkpointsDir;
    private final AgentLogger logger;

    public FileCheckpointStore(@NonNull File rootDir, @NonNull AgentLogger logger) {
        this.checkpointsDir = new File(Objects.requireNonNull(rootDir, "rootDir"), "checkpoints");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public synchronized void save(@NonNull Checkpoint checkpoint) {
        try {
            JSONObject root = new JSONObject();
            root.put("v", SCHEMA_VERSION);
            root.put("runId", checkpoint.runId());
            root.put("agentId", checkpoint.agentId());
            root.put("nextNodeId", checkpoint.nextNodeId());
            root.put("updatedAtMs", checkpoint.updatedAtMs());
            JSONObject state = new JSONObject();
            for (Map.Entry<String, String> entry : checkpoint.stateJsonValues().entrySet()) {
                state.put(entry.getKey(), entry.getValue());
            }
            root.put("state", state);
            AtomicFileCodec.writeUtf8Atomic(fileFor(checkpoint.runId()), root.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save checkpoint runId=" + checkpoint.runId(), ex);
        }
    }

    @Nullable
    @Override
    public synchronized Checkpoint load(@NonNull String runId) {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(fileFor(runId));
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JSONObject root = new JSONObject(raw);
            if (root.optInt("v", -1) != SCHEMA_VERSION) {
                return null;
            }
            Map<String, String> state = new LinkedHashMap<>();
            JSONObject stateObj = root.optJSONObject("state");
            if (stateObj != null) {
                Iterator<String> keys = stateObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    state.put(k, stateObj.optString(k, ""));
                }
            }
            return new Checkpoint(
                    root.getString("runId"),
                    root.getString("agentId"),
                    root.getString("nextNodeId"),
                    Map.copyOf(state),
                    root.optLong("updatedAtMs", 0L));
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to load checkpoint runId=" + runId, ex);
            return null;
        }
    }

    @Override
    public synchronized void delete(@NonNull String runId) {
        File f = fileFor(runId);
        if (f.exists()) {
            f.delete();
        }
    }

    private File fileFor(@NonNull String runId) {
        String safe = runId.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(checkpointsDir, safe + ".json");
    }
}
