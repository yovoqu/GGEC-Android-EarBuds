package com.yovo.biz_agent.internal.kernel.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 统一跨 Agent 本地原子文件会话仓库（v=1 严格版本化 JSON，全量取代旧 AiConversationRepositoryImpl）。
 */
public final class FileSessionStore implements SessionStore {

    private static final String TAG = "FileSessionStore";
    private static final int SCHEMA_VERSION = 1;

    private final File sessionsDir;
    private final File mediaDir;
    private final File indexFile;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Map<String, Long> sessionVersions = new LinkedHashMap<>();
    private final Object ioLock = new Object();

    public FileSessionStore(
            @NonNull File rootDir,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this.sessionsDir = new File(Objects.requireNonNull(rootDir, "rootDir"), "sessions");
        this.mediaDir = new File(sessionsDir, "media");
        this.indexFile = new File(sessionsDir, "index.json");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    @Override
    public List<AgentSessionSummary> listSummaries() {
        synchronized (ioLock) {
            Map<String, AgentSessionSummary> map = loadIndexMap();
            List<AgentSessionSummary> list = new ArrayList<>(map.values());
            list.sort(Comparator.comparing(AgentSessionSummary::pinned).reversed()
                    .thenComparing(Comparator.comparingLong(AgentSessionSummary::updatedAtMs).reversed()));
            return List.copyOf(list);
        }
    }

    @Nullable
    @Override
    public AgentSessionRecord load(@NonNull String sessionId) {
        synchronized (ioLock) {
            File file = sessionFile(sessionId);
            try {
                String raw = AtomicFileCodec.readUtf8OrNull(file);
                if (raw == null || raw.isBlank()) {
                    return null;
                }
                JSONObject root = new JSONObject(raw);
                AgentSessionRecord record = decodeSession(root);
                sessionVersions.put(sessionId, root.optLong("rev", 0L));
                return record;
            } catch (IOException | JSONException | IllegalArgumentException ex) {
                logger.e(TAG, "Corrupt session quarantined id=" + sessionId, ex);
                AtomicFileCodec.quarantineCorrupt(file, clock.nowMs());
                sessionVersions.remove(sessionId);
                return null;
            }
        }
    }

    @Override
    public void save(@NonNull AgentSessionRecord record) {
        Objects.requireNonNull(record, "record");
        synchronized (ioLock) {
            saveWithExpectedVersionInternal(record, null);
        }
    }

    /** 乐观版本校验保存：仅当磁盘版本与 {@code expectedRevision} 一致时原子写入，防止并发覆盖。 */
    public boolean saveIfVersionMatches(@NonNull AgentSessionRecord record, long expectedRevision) {
        Objects.requireNonNull(record, "record");
        synchronized (ioLock) {
            return saveWithExpectedVersionInternal(record, expectedRevision);
        }
    }

    public long currentVersion(@NonNull String sessionId) {
        synchronized (ioLock) {
            return sessionVersions.getOrDefault(sessionId, 0L);
        }
    }

    private boolean saveWithExpectedVersionInternal(
            @NonNull AgentSessionRecord record,
            @Nullable Long expectedRevision) {
        String sid = record.sessionId();
        long currentRev = sessionVersions.getOrDefault(sid, readDiskRevision(sid));
        if (expectedRevision != null && currentRev != expectedRevision) {
            logger.w(TAG, "Optimistic version conflict saving session=" + sid
                    + " expected=" + expectedRevision + " actual=" + currentRev);
            return false;
        }
        long nextRev = currentRev + 1L;
        try {
            JSONObject json = encodeSession(record, nextRev);
            AtomicFileCodec.writeUtf8Atomic(sessionFile(sid), json.toString());
            sessionVersions.put(sid, nextRev);
            Map<String, AgentSessionSummary> index = loadIndexMap();
            index.put(sid, record.toSummary());
            saveIndexMap(index);
            return true;
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save session id=" + sid, ex);
            return false;
        }
    }

    private long readDiskRevision(@NonNull String sessionId) {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(sessionFile(sessionId));
            if (raw == null || raw.isBlank()) {
                return 0L;
            }
            return new JSONObject(raw).optLong("rev", 0L);
        } catch (IOException | JSONException ignored) {
            return 0L;
        }
    }

    @Override
    public void delete(@NonNull String sessionId) {
        synchronized (ioLock) {
            File file = sessionFile(sessionId);
            if (file.exists()) {
                file.delete();
            }
            deleteSessionMediaBlobs(sessionId);
            sessionVersions.remove(sessionId);
            Map<String, AgentSessionSummary> index = loadIndexMap();
            if (index.remove(sessionId) != null) {
                saveIndexMap(index);
            }
        }
    }

    private void deleteSessionMediaBlobs(@NonNull String sessionId) {
        if (!mediaDir.exists() || !mediaDir.isDirectory()) {
            return;
        }
        String prefix = sanitizeFileSegment(sessionId) + "_";
        File[] files = mediaDir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith(prefix)) {
                f.delete();
            }
        }
    }

    @NonNull
    private static String sanitizeFileSegment(@NonNull String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private File sessionFile(@NonNull String sessionId) {
        return new File(sessionsDir, sanitizeFileSegment(sessionId) + ".json");
    }

    private Map<String, AgentSessionSummary> loadIndexMap() {
        Map<String, AgentSessionSummary> map = new LinkedHashMap<>();
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(indexFile);
            if (raw == null || raw.isBlank()) {
                return map;
            }
            JSONObject root = new JSONObject(raw);
            if (root.optInt("v", -1) != SCHEMA_VERSION) {
                return map;
            }
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) {
                return map;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                AgentSessionSummary summary = new AgentSessionSummary(
                        o.getString("sessionId"),
                        o.getString("primaryAgentId"),
                        o.isNull("title") ? null : o.optString("title", null),
                        o.isNull("preview") ? null : o.optString("preview", null),
                        o.optInt("messageCount", 0),
                        o.optLong("createdAtMs", 0L),
                        o.optLong("updatedAtMs", 0L),
                        o.optBoolean("pinned", false));
                map.put(summary.sessionId(), summary);
            }
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Index read failed; quarantining index.json", ex);
            AtomicFileCodec.quarantineCorrupt(indexFile, clock.nowMs());
        }
        return map;
    }

    private void saveIndexMap(@NonNull Map<String, AgentSessionSummary> index) {
        try {
            JSONObject root = new JSONObject();
            root.put("v", SCHEMA_VERSION);
            JSONArray arr = new JSONArray();
            for (AgentSessionSummary s : index.values()) {
                JSONObject o = new JSONObject();
                o.put("sessionId", s.sessionId());
                o.put("primaryAgentId", s.primaryAgentId());
                o.put("title", s.title());
                o.put("preview", s.preview());
                o.put("messageCount", s.messageCount());
                o.put("createdAtMs", s.createdAtMs());
                o.put("updatedAtMs", s.updatedAtMs());
                o.put("pinned", s.pinned());
                arr.put(o);
            }
            root.put("items", arr);
            AtomicFileCodec.writeUtf8Atomic(indexFile, root.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save session index", ex);
        }
    }

    private JSONObject encodeSession(@NonNull AgentSessionRecord record, long revision) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("v", SCHEMA_VERSION);
        root.put("rev", revision);
        root.put("sessionId", record.sessionId());
        root.put("primaryAgentId", record.primaryAgentId());
        root.put("title", record.title());
        root.put("createdAtMs", record.createdAtMs());
        root.put("updatedAtMs", record.updatedAtMs());
        root.put("pinned", record.pinned());
        JSONObject meta = new JSONObject();
        for (Map.Entry<String, String> e : record.metadata().entrySet()) {
            meta.put(e.getKey(), e.getValue());
        }
        root.put("metadata", meta);
        JSONArray messages = new JSONArray();
        for (AgentMessage m : record.messages()) {
            messages.put(encodeMessage(record.sessionId(), m));
        }
        root.put("messages", messages);
        return root;
    }

    private JSONObject encodeMessage(@NonNull String sessionId, @NonNull AgentMessage m) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", m.id());
        o.put("role", m.role().name());
        o.put("origin", m.origin().name());
        o.put("status", m.status().name());
        o.put("agentId", m.agentId());
        o.put("modelLabel", m.modelLabel());
        o.put("createdAtMs", m.createdAtMs());
        o.put("updatedAtMs", m.updatedAtMs());
        if (m.finishReason() != null) {
            o.put("finishReason", m.finishReason().name());
        }
        if (!m.usage().isEmpty()) {
            JSONObject u = new JSONObject();
            u.put("in", m.usage().inputTokens());
            u.put("out", m.usage().outputTokens());
            u.put("total", m.usage().totalTokens());
            u.put("reasoning", m.usage().reasoningTokens());
            o.put("usage", u);
        }
        if (m.error() != null) {
            JSONObject e = new JSONObject();
            e.put("kind", m.error().kind().name());
            e.put("code", m.error().code());
            e.put("detail", m.error().detail());
            e.put("retryable", m.error().retryable());
            o.put("error", e);
        }
        JSONArray parts = new JSONArray();
        List<ContentPart> rawParts = m.parts();
        for (int partIdx = 0; partIdx < rawParts.size(); partIdx++) {
            ContentPart p = rawParts.get(partIdx);
            JSONObject po = new JSONObject();
            if (p instanceof ContentPart.Text t) {
                po.put("type", "text");
                po.put("text", t.text());
            } else if (p instanceof ContentPart.Reasoning r) {
                po.put("type", "reasoning");
                po.put("text", r.text());
                if (r.signature() != null) {
                    po.put("signature", r.signature());
                }
            } else if (p instanceof ContentPart.RedactedReasoning rr) {
                po.put("type", "redacted_reasoning");
                po.put("data", rr.data());
            } else if (p instanceof ContentPart.AudioTranscript a) {
                po.put("type", "audio_transcript");
                po.put("text", a.transcript());
                po.put("finalized", a.finalized());
            } else if (p instanceof ContentPart.ToolInvocation ti) {
                po.put("type", "tool_call");
                po.put("callId", ti.callId());
                po.put("toolName", ti.toolName());
                po.put("args", ti.argumentsJson());
                if (ti.thoughtSignature() != null) {
                    po.put("thoughtSignature", ti.thoughtSignature());
                }
            } else if (p instanceof ContentPart.ToolOutput to) {
                po.put("type", "tool_output");
                po.put("callId", to.callId());
                po.put("toolName", to.toolName());
                po.put("result", to.resultJson());
                po.put("error", to.error());
            } else if (p instanceof ContentPart.ToolTrace tt) {
                po.put("type", "tool_trace");
                po.put("callId", tt.callId());
                po.put("toolName", tt.toolName());
                po.put("displayName", tt.displayName());
                po.put("category", tt.category().name());
                po.put("origin", tt.origin().name());
                po.put("status", tt.status().name());
                po.put("args", tt.payload().argumentsJson());
                if (tt.payload().resultJson() != null) {
                    po.put("result", tt.payload().resultJson());
                }
                if (tt.payload().summary() != null) {
                    po.put("summary", tt.payload().summary());
                }
                if (tt.failure() != null) {
                    if (tt.failure().code() != null) {
                        po.put("errorCode", tt.failure().code());
                    }
                    if (tt.failure().message() != null) {
                        po.put("errorMessage", tt.failure().message());
                    }
                }
                po.put("startedAtMs", tt.metrics().startedAtMs());
                po.put("durationMs", tt.metrics().durationMs());
                po.put("retryCount", tt.metrics().retryCount());
            } else if (p instanceof ContentPart.DataRef dr) {
                po.put("type", "data_ref");
                po.put("uri", dr.uri());
                po.put("mimeType", dr.mimeType());
                po.put("label", dr.label());
            } else if (p instanceof ContentPart.Image img) {
                po.put("type", "image_meta");
                po.put("mimeType", img.mimeType());
                po.put("capturedAtMs", img.capturedAtMs());
                po.put("sizeBytes", img.data().length);
                if (img.data().length > 0) {
                    String blobName = persistMediaBlob(sessionId, m.id(), partIdx, img.data());
                    if (blobName != null) {
                        po.put("blobFile", blobName);
                    }
                }
            }
            parts.put(po);
        }
        o.put("parts", parts);
        return o;
    }

    @Nullable
    private String persistMediaBlob(
            @NonNull String sessionId,
            @NonNull String messageId,
            int partIndex,
            @NonNull byte[] data) {
        String name = sanitizeFileSegment(sessionId) + "_"
                + sanitizeFileSegment(messageId) + "_" + partIndex + "_" + shortSha256(data) + ".img";
        File target = new File(mediaDir, name);
        try {
            if (!target.exists() || target.length() != data.length) {
                AtomicFileCodec.writeBytesAtomic(target, data);
            }
            return name;
        } catch (IOException ex) {
            logger.w(TAG, "Failed to persist media blob " + name + ": " + ex.getMessage());
            return null;
        }
    }

    @NonNull
    private static String shortSha256(@NonNull byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6 && i < hash.length; i++) {
                sb.append(String.format("%02x", hash[i] & 0xFF));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }

    @Nullable
    private byte[] readMediaBlob(@Nullable String blobFile) {
        if (blobFile == null || blobFile.isBlank()) {
            return null;
        }
        String safeName = new File(blobFile).getName();
        if (safeName.isEmpty() || !safeName.equals(blobFile)) {
            return null;
        }
        try {
            return AtomicFileCodec.readBytesOrNull(new File(mediaDir, safeName));
        } catch (IOException ex) {
            logger.w(TAG, "Failed to read media blob " + safeName + ": " + ex.getMessage());
            return null;
        }
    }

    private AgentSessionRecord decodeSession(@NonNull JSONObject root) throws JSONException {
        if (root.optInt("v", -1) != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported session schema version");
        }
        Map<String, String> meta = new LinkedHashMap<>();
        JSONObject metaObj = root.optJSONObject("metadata");
        if (metaObj != null) {
            Iterator<String> keys = metaObj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                meta.put(k, metaObj.optString(k, ""));
            }
        }
        List<AgentMessage> messages = new ArrayList<>();
        JSONArray arr = root.optJSONArray("messages");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                messages.add(decodeMessage(arr.getJSONObject(i)));
            }
        }
        return new AgentSessionRecord(
                root.getString("sessionId"),
                root.getString("primaryAgentId"),
                root.isNull("title") ? null : root.optString("title", null),
                messages,
                meta,
                root.optLong("createdAtMs", 0L),
                root.optLong("updatedAtMs", 0L),
                root.optBoolean("pinned", false));
    }

    private AgentMessage decodeMessage(@NonNull JSONObject o) throws JSONException {
        AgentUsage usage = AgentUsage.EMPTY;
        JSONObject u = o.optJSONObject("usage");
        if (u != null) {
            usage = new AgentUsage(
                    u.optInt("in", 0), u.optInt("out", 0),
                    u.optInt("total", 0), u.optInt("reasoning", 0));
        }
        AgentError error = null;
        JSONObject e = o.optJSONObject("error");
        if (e != null) {
            error = new AgentError(
                    AgentError.Kind.valueOf(e.getString("kind")),
                    e.getString("code"),
                    e.isNull("detail") ? null : e.optString("detail", null),
                    e.optBoolean("retryable", false));
        }
        AgentMessage.FinishReason finish = o.isNull("finishReason") || !o.has("finishReason")
                ? null : AgentMessage.FinishReason.valueOf(o.getString("finishReason"));
        List<ContentPart> parts = new ArrayList<>();
        JSONArray arr = o.optJSONArray("parts");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject po = arr.getJSONObject(i);
                String type = po.optString("type", "text");
                switch (type) {
                    case "text" -> parts.add(new ContentPart.Text(po.optString("text", "")));
                    case "reasoning" -> parts.add(new ContentPart.Reasoning(
                            po.optString("text", ""),
                            po.isNull("signature") ? null : po.optString("signature", null)));
                    case "redacted_reasoning" -> parts.add(new ContentPart.RedactedReasoning(
                            po.optString("data", "")));
                    case "audio_transcript" -> parts.add(new ContentPart.AudioTranscript(
                            po.optString("text", ""), po.optBoolean("finalized", true)));
                    case "tool_call" -> parts.add(new ContentPart.ToolInvocation(
                            po.getString("callId"),
                            po.getString("toolName"),
                            po.optString("args", "{}"),
                            po.isNull("thoughtSignature") ? null : po.optString("thoughtSignature", null)));
                    case "tool_output" -> parts.add(new ContentPart.ToolOutput(
                            po.getString("callId"), po.getString("toolName"),
                            po.optString("result", "{}"), po.optBoolean("error", false)));
                    case "tool_trace" -> parts.add(decodeToolTrace(po));
                    case "data_ref" -> parts.add(new ContentPart.DataRef(
                            po.getString("uri"), po.optString("mimeType", "application/octet-stream"),
                            po.isNull("label") ? null : po.optString("label", null)));
                    case "image_meta" -> {
                        String mime = po.optString("mimeType", "image/jpeg");
                        long ts = po.optLong("capturedAtMs", 0L);
                        String blobFile = po.isNull("blobFile") ? null : po.optString("blobFile", null);
                        byte[] blobBytes = readMediaBlob(blobFile);
                        if (blobBytes != null && blobBytes.length > 0) {
                            parts.add(new ContentPart.Image(blobBytes, mime, ts));
                        } else {
                            int sizeBytes = po.optInt("sizeBytes", 0);
                            String label = sizeBytes > 0
                                    ? "image (" + sizeBytes + " bytes, capturedAtMs=" + ts + ")"
                                    : "image (capturedAtMs=" + ts + ")";
                            parts.add(new ContentPart.DataRef("inline://image/" + ts, mime, label));
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        AgentMessage.Role role = AgentMessage.Role.valueOf(o.getString("role"));
        AgentMessage.MessageOrigin origin = parseEnumOrDefault(
                AgentMessage.MessageOrigin.class,
                o.isNull("origin") ? null : o.optString("origin", null),
                AgentMessage.defaultOriginForRole(role));
        return new AgentMessage(
                o.getString("id"),
                role,
                parts,
                AgentMessage.Status.valueOf(o.getString("status")),
                o.isNull("agentId") ? null : o.optString("agentId", null),
                o.isNull("modelLabel") ? null : o.optString("modelLabel", null),
                usage,
                error,
                finish,
                o.optLong("createdAtMs", 0L),
                o.optLong("updatedAtMs", 0L),
                origin);
    }

    @NonNull
    private static ContentPart.ToolTrace decodeToolTrace(@NonNull JSONObject po) throws JSONException {
        String callId = po.getString("callId");
        String toolName = po.getString("toolName");
        String displayName = po.optString("displayName", toolName);
        ToolCategory category = parseEnumOrDefault(
                ToolCategory.class, po.optString("category", ""), ToolCategory.EXTERNAL_SERVICE);
        ToolOrigin origin = parseEnumOrDefault(
                ToolOrigin.class, po.optString("origin", ""), ToolOrigin.HOST_ENDPOINT);
        String rawStatus = po.optString("status", "");
        ToolTraceStatus status = "RUNNING".equals(rawStatus)
                ? ToolTraceStatus.EXECUTING
                : parseEnumOrDefault(ToolTraceStatus.class, rawStatus, ToolTraceStatus.COMPLETED);
        String errCode = po.isNull("errorCode") ? null : po.optString("errorCode", null);
        String errMsg = po.isNull("errorMessage") ? null : po.optString("errorMessage", null);
        return new ContentPart.ToolTrace(
                callId,
                toolName,
                displayName,
                category,
                origin,
                status,
                new ContentPart.ToolTrace.Payload(
                        po.optString("args", "{}"),
                        po.isNull("result") ? null : po.optString("result", null),
                        po.isNull("summary") ? null : po.optString("summary", null)),
                (errCode != null || errMsg != null)
                        ? new ContentPart.ToolTrace.FailureDetail(errCode, errMsg)
                        : null,
                new ContentPart.ToolTrace.Metrics(
                        po.optLong("startedAtMs", 0L),
                        po.optLong("durationMs", 0L),
                        po.optInt("retryCount", 0)));
    }

    @NonNull
    private static <E extends Enum<E>> E parseEnumOrDefault(
            @NonNull Class<E> enumType,
            @Nullable String raw,
            @NonNull E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw.trim());
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
