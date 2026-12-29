package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * L0 短期工作记忆（{@link WorkingBeliefSnapshot}）崩溃安全原子 JSON 快照持久化存储。
 * <p>通过 {@link AtomicFileCodec} 原子写盘（tmp + fsync + atomic move）并强制凭据脱敏，
 * 支持进程重启后无损恢复当前任务进度、System 2 洞见与近期感知摘要。</p>
 */
public final class WorkingBeliefSnapshotStore {

    private static final String TAG = "WorkingBeliefSnapStore";
    private static final int SCHEMA_VERSION = 1;

    private final File snapshotFile;
    private final AgentLogger logger;

    public WorkingBeliefSnapshotStore(@NonNull File snapshotFile, @NonNull AgentLogger logger) {
        this.snapshotFile = Objects.requireNonNull(snapshotFile, "snapshotFile");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public File snapshotFile() {
        return snapshotFile;
    }

    public synchronized void save(@NonNull WorkingBeliefSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("version", snapshot.version());
            root.put("updatedAtMs", snapshot.updatedAtMs());

            JSONArray tasksArr = new JSONArray();
            for (WorkingBeliefSnapshot.ActiveTaskBrief t : snapshot.runningTasks()) {
                JSONObject o = new JSONObject();
                o.put("taskId", t.taskId());
                if (t.sessionId() != null) {
                    o.put("sessionId", t.sessionId());
                }
                o.put("goal", SecretRedactor.redact(t.goal()));
                o.put("status", t.status().name());
                if (t.activeToolName() != null) {
                    o.put("activeToolName", t.activeToolName());
                }
                if (t.progressSummary() != null) {
                    o.put("progressSummary", SecretRedactor.redact(t.progressSummary()));
                }
                o.put("stepCount", t.stepCount());
                o.put("startedAtMs", t.startedAtMs());
                o.put("updatedAtMs", t.updatedAtMs());
                tasksArr.put(o);
            }
            root.put("runningTasks", tasksArr);

            JSONArray insightsArr = new JSONArray();
            for (WorkingBeliefSnapshot.InsightItem item : snapshot.pendingInsights()) {
                JSONObject o = new JSONObject();
                o.put("insightId", item.insightId());
                o.put("source", item.source());
                o.put("summary", SecretRedactor.redact(item.summary()));
                o.put("urgency", item.urgency());
                o.put("createdAtMs", item.createdAtMs());
                insightsArr.put(o);
            }
            root.put("pendingInsights", insightsArr);

            JSONArray notesArr = new JSONArray();
            for (String note : snapshot.recentPerceptionNotes()) {
                notesArr.put(SecretRedactor.redact(note));
            }
            root.put("recentPerceptionNotes", notesArr);

            AtomicFileCodec.writeUtf8Atomic(snapshotFile, root.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save working belief snapshot", ex);
        }
    }

    @Nullable
    public synchronized WorkingBeliefSnapshot loadOrNull(long nowMs) {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(snapshotFile);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JSONObject root = new JSONObject(raw);
            long version = root.optLong("version", 0L);
            long updatedAtMs = root.optLong("updatedAtMs", 0L);

            List<WorkingBeliefSnapshot.ActiveTaskBrief> tasks = new ArrayList<>();
            JSONArray tasksArr = root.optJSONArray("runningTasks");
            if (tasksArr != null) {
                for (int i = 0; i < tasksArr.length(); i++) {
                    JSONObject o = tasksArr.getJSONObject(i);
                    long taskUpdated = o.optLong("updatedAtMs", updatedAtMs);
                    long taskStarted = o.optLong("startedAtMs", taskUpdated);
                    String sid = o.has("sessionId") && !o.isNull("sessionId") ? o.optString("sessionId", null) : null;
                    String tool = o.has("activeToolName") && !o.isNull("activeToolName")
                            ? o.optString("activeToolName", null) : null;
                    String progress = o.has("progressSummary") && !o.isNull("progressSummary")
                            ? o.optString("progressSummary", null) : null;
                    tasks.add(new WorkingBeliefSnapshot.ActiveTaskBrief(
                            o.getString("taskId"),
                            sid,
                            o.getString("goal"),
                            SlowBrainTaskStatus.fromWireValue(o.optString("status", "QUEUED")),
                            tool,
                            progress,
                            o.optInt("stepCount", 0),
                            taskStarted,
                            taskUpdated));
                }
            }

            List<WorkingBeliefSnapshot.InsightItem> insights = new ArrayList<>();
            JSONArray insightsArr = root.optJSONArray("pendingInsights");
            if (insightsArr != null) {
                for (int i = 0; i < insightsArr.length(); i++) {
                    JSONObject o = insightsArr.getJSONObject(i);
                    insights.add(new WorkingBeliefSnapshot.InsightItem(
                            o.getString("insightId"),
                            o.getString("source"),
                            o.getString("summary"),
                            o.optInt("urgency", 0),
                            o.optLong("createdAtMs", updatedAtMs)));
                }
            }

            List<String> notes = new ArrayList<>();
            JSONArray notesArr = root.optJSONArray("recentPerceptionNotes");
            if (notesArr != null) {
                for (int i = 0; i < notesArr.length(); i++) {
                    String note = notesArr.optString(i, "");
                    if (!note.isBlank()) {
                        notes.add(note);
                    }
                }
            }

            return new WorkingBeliefSnapshot(version, tasks, insights, notes, updatedAtMs);
        } catch (IOException | JSONException ex) {
            logger.w(TAG, "Corrupt or unreadable working belief snapshot; quarantining: " + ex.getMessage());
            AtomicFileCodec.quarantineCorrupt(snapshotFile, nowMs);
            return null;
        }
    }

    public synchronized void clear() {
        if (snapshotFile.exists()) {
            snapshotFile.delete();
        }
    }
}
