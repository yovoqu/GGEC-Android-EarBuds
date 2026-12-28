package com.yovo.biz_agent.internal.android.storage.sqlite;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.memory.BiTemporalFactStore;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 模式 B：完整本地 SQLite 混合记忆引擎（WAL + FTS5 + 触发器同步 + float32 向量 BLOB + 双时态索引 + 知识图谱）。
 * <p>作为 `:biz_agent` SDK 的一等可选后端完整实现；只有当宿主显式选择
 * {@link MemoryBackendMode#SQLITE_HYBRID} 时才会实例化与打开数据库文件。</p>
 */
public final class SqliteHybridMemoryEngine implements MemoryStore, BiTemporalFactStore, AutoCloseable {

    private static final String DB_NAME = "yo_agent_memory.db";
    private static final int DB_VERSION = 2;

    private final Helper helper;

    public SqliteHybridMemoryEngine(@NonNull Context context) {
        this(context, DB_NAME);
    }

    public SqliteHybridMemoryEngine(@NonNull Context context, @NonNull String dbName) {
        this.helper = new Helper(Objects.requireNonNull(context, "context").getApplicationContext(), dbName);
    }

    @NonNull
    @Override
    public MemoryBackendMode backendMode() {
        return MemoryBackendMode.SQLITE_HYBRID;
    }

    @NonNull
    @Override
    public synchronized String loadRules() {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("memory_meta", new String[]{"val"}, "k=?", new String[]{"procedural_rules"}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : "";
        }
    }

    @Override
    public synchronized void saveRules(@NonNull String rulesMarkdown) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("k", "procedural_rules");
        cv.put("val", rulesMarkdown);
        db.insertWithOnConflict("memory_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @NonNull
    @Override
    public synchronized List<CoreMemoryBlock> listCoreBlocks() {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<CoreMemoryBlock> out = new ArrayList<>();
        try (Cursor c = db.query("core_memory_blocks", null, null, null, null, null, "block_key ASC")) {
            while (c.moveToNext()) {
                out.add(new CoreMemoryBlock(
                        c.getString(c.getColumnIndexOrThrow("block_key")),
                        c.getString(c.getColumnIndexOrThrow("content")),
                        c.getInt(c.getColumnIndexOrThrow("max_chars")),
                        c.getLong(c.getColumnIndexOrThrow("updated_at"))));
            }
        }
        return List.copyOf(out);
    }

    @Nullable
    @Override
    public synchronized CoreMemoryBlock loadCoreBlock(@NonNull String key) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("core_memory_blocks", null, "block_key=?", new String[]{key}, null, null, null)) {
            if (!c.moveToFirst()) {
                return null;
            }
            return new CoreMemoryBlock(
                    c.getString(c.getColumnIndexOrThrow("block_key")),
                    c.getString(c.getColumnIndexOrThrow("content")),
                    c.getInt(c.getColumnIndexOrThrow("max_chars")),
                    c.getLong(c.getColumnIndexOrThrow("updated_at")));
        }
    }

    @Override
    public synchronized void saveCoreBlock(@NonNull CoreMemoryBlock block) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("block_key", block.key());
        cv.put("content", block.content());
        cv.put("max_chars", block.maxChars());
        cv.put("updated_at", block.updatedAtMs());
        db.insertWithOnConflict("core_memory_blocks", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override
    public synchronized void appendEpisode(@NonNull MemoryEpisode episode) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("episode_id", episode.id());
        cv.put("session_id", episode.sessionId());
        cv.put("agent_id", episode.agentId());
        cv.put("modality", episode.modality().name());
        cv.put("role", episode.role());
        cv.put("content", episode.content());
        cv.put("importance", episode.importance());
        cv.put("consolidated", episode.consolidated() ? 1 : 0);
        cv.put("created_at", episode.createdAtMs());
        db.insertWithOnConflict("memory_episodes", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listUnconsolidatedEpisodes(int limit) {
        return queryEpisodes("consolidated=0", null, limit);
    }

    @Override
    public synchronized void markEpisodesConsolidated(@NonNull List<String> episodeIds) {
        if (episodeIds.isEmpty()) {
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues cv = new ContentValues();
            cv.put("consolidated", 1);
            for (String id : episodeIds) {
                db.update("memory_episodes", cv, "episode_id=?", new String[]{id});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listAllEpisodes(int limit) {
        return queryEpisodes(null, null, limit);
    }

    private List<MemoryEpisode> queryEpisodes(@Nullable String selection, @Nullable String[] args, int limit) {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<MemoryEpisode> out = new ArrayList<>();
        try (Cursor c = db.query("memory_episodes", null, selection, args, null, null,
                "created_at DESC", String.valueOf(Math.max(1, limit)))) {
            while (c.moveToNext()) {
                out.add(new MemoryEpisode(
                        c.getString(c.getColumnIndexOrThrow("episode_id")),
                        c.getString(c.getColumnIndexOrThrow("session_id")),
                        c.getString(c.getColumnIndexOrThrow("agent_id")),
                        Modality.valueOf(c.getString(c.getColumnIndexOrThrow("modality"))),
                        c.getString(c.getColumnIndexOrThrow("role")),
                        c.getString(c.getColumnIndexOrThrow("content")),
                        c.getDouble(c.getColumnIndexOrThrow("importance")),
                        c.getInt(c.getColumnIndexOrThrow("consolidated")) != 0,
                        c.getLong(c.getColumnIndexOrThrow("created_at"))));
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void upsertFact(@NonNull MemoryFact fact) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("fact_id", fact.id());
        cv.put("scope", fact.scope().wireValue());
        cv.put("category", fact.category().name());
        cv.put("title", fact.title());
        cv.put("content", fact.content());
        cv.put("subject", fact.subject());
        cv.put("predicate", fact.predicate());
        cv.put("object_value", fact.objectValue());
        cv.put("tags_csv", String.join(",", fact.tags()));
        cv.put("links_csv", String.join(",", fact.links()));
        cv.put("confidence", fact.confidence());
        cv.put("importance", fact.importance());
        cv.put("evidence_count", fact.evidenceCount());
        cv.put("access_count", fact.accessCount());
        cv.put("last_accessed_at", fact.lastAccessedAtMs());
        cv.put("source_episode_id", fact.sourceEpisodeId());
        cv.put("source_episode_ids_csv", String.join(",", fact.sourceEpisodeIds()));
        cv.put("superseded_by_id", fact.supersededById());
        float[] vec = fact.embeddingCopy();
        if (vec != null && vec.length > 0) {
            cv.put("embedding_blob", encodeFloatArray(vec));
            cv.put("embedding_dim", vec.length);
            cv.put("embedding_model_id", fact.embeddingModelId());
        } else {
            cv.putNull("embedding_blob");
            cv.put("embedding_dim", 0);
            cv.putNull("embedding_model_id");
        }
        cv.put("status", fact.status().name());
        cv.put("lifecycle_state", fact.lifecycleState().name());
        cv.put("valid_from", fact.temporal().validFromMs());
        if (fact.temporal().validUntilMs() != null) {
            cv.put("valid_until", fact.temporal().validUntilMs());
        } else {
            cv.putNull("valid_until");
        }
        cv.put("recorded_at", fact.temporal().recordedAtMs());
        if (fact.temporal().invalidatedAtMs() != null) {
            cv.put("invalidated_at", fact.temporal().invalidatedAtMs());
        } else {
            cv.putNull("invalidated_at");
        }
        cv.put("created_at", fact.createdAtMs());
        cv.put("updated_at", fact.updatedAtMs());
        db.insertWithOnConflict("memory_facts", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Nullable
    @Override
    public synchronized MemoryFact loadFact(@NonNull String factId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.query("memory_facts", null, "fact_id=?", new String[]{factId}, null, null, null)) {
            return c.moveToFirst() ? readFact(c) : null;
        }
    }

    @NonNull
    @Override
    public synchronized List<MemoryFact> listActiveFacts(@Nullable MemoryScope scopeFilter) {
        SQLiteDatabase db = helper.getReadableDatabase();
        String sel = scopeFilter == null
                ? "status='ACTIVE' AND lifecycle_state='ACTIVE' AND valid_until IS NULL"
                : "status='ACTIVE' AND lifecycle_state='ACTIVE' AND valid_until IS NULL AND scope=?";
        String[] args = scopeFilter == null ? null : new String[]{scopeFilter.wireValue()};
        List<MemoryFact> out = new ArrayList<>();
        try (Cursor c = db.query("memory_facts", null, sel, args, null, null, "updated_at DESC")) {
            while (c.moveToNext()) {
                out.add(readFact(c));
            }
        }
        return List.copyOf(out);
    }

    /** 返回全部事实（含历史 SUPERSEDED / EXPIRED），用于双时态迁移与级联遗忘。 */
    @NonNull
    public synchronized List<MemoryFact> listAllFacts(@Nullable MemoryScope scopeFilter) {
        SQLiteDatabase db = helper.getReadableDatabase();
        String sel = scopeFilter == null ? null : "scope=?";
        String[] args = scopeFilter == null ? null : new String[]{scopeFilter.wireValue()};
        List<MemoryFact> out = new ArrayList<>();
        try (Cursor c = db.query("memory_facts", null, sel, args, null, null, "updated_at DESC")) {
            while (c.moveToNext()) {
                out.add(readFact(c));
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void markFactSuperseded(@NonNull String oldFactId, @NonNull String newFactId, long nowMs) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", MemoryStatus.SUPERSEDED.name());
        cv.put("lifecycle_state", FactLifecycleState.SUPERSEDED.name());
        cv.put("superseded_by_id", newFactId);
        cv.put("valid_until", nowMs);
        cv.put("invalidated_at", nowMs);
        cv.put("updated_at", nowMs);
        db.update("memory_facts", cv, "fact_id=?", new String[]{oldFactId});
    }

    @Override
    public synchronized void deleteFact(@NonNull String factId) {
        helper.getWritableDatabase().delete("memory_facts", "fact_id=?", new String[]{factId});
    }

    /** 级联删除与主题相关的知识图谱边。 */
    @Override
    public synchronized int removeRelationsMatching(@NonNull String topic) {
        return deleteRelationsMatching(topic);
    }

    /** 级联删除与主题相关的知识图谱边。 */
    public synchronized int deleteRelationsMatching(@NonNull String topic) {
        if (topic.isBlank()) {
            return 0;
        }
        String pattern = "%" + topic.trim().toLowerCase(Locale.ROOT) + "%";
        return helper.getWritableDatabase().delete(
                "kg_relations",
                "LOWER(source_entity) LIKE ? OR LOWER(target_entity) LIKE ? OR LOWER(relation_type) LIKE ?",
                new String[]{pattern, pattern, pattern});
    }

    @Override
    public synchronized void recordFactAccess(@NonNull String factId, long accessedAtMs) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.execSQL("UPDATE memory_facts SET access_count = access_count + 1, last_accessed_at = ? WHERE fact_id = ?",
                new Object[]{accessedAtMs, factId});
    }

    @Override
    public synchronized void upsertRelation(@NonNull KnowledgeRelation relation) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("source_entity", relation.sourceEntity());
        cv.put("relation_type", relation.relationType());
        cv.put("target_entity", relation.targetEntity());
        cv.put("confidence", relation.confidence());
        cv.put("updated_at", relation.updatedAtMs());
        db.insertWithOnConflict("kg_relations", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> findNeighbors(@NonNull String entityName) {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<KnowledgeRelation> out = new ArrayList<>();
        try (Cursor c = db.query("kg_relations", null,
                "LOWER(source_entity)=LOWER(?) OR LOWER(target_entity)=LOWER(?)",
                new String[]{entityName, entityName}, null, null, null)) {
            while (c.moveToNext()) {
                out.add(readRelation(c));
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> listAllRelations() {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<KnowledgeRelation> out = new ArrayList<>();
        try (Cursor c = db.query("kg_relations", null, null, null, null, null, null)) {
            while (c.moveToNext()) {
                out.add(readRelation(c));
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchLexical(@NonNull MemoryQuery query, int limit) {
        SQLiteDatabase db = helper.getReadableDatabase();
        String cleaned = query.queryText().replaceAll("[\"'()*^]", " ").trim();
        if (cleaned.isEmpty()) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        List<MemoryHit> out = new ArrayList<>();
        String temporalWhere = asOf == null
                ? "f.status = 'ACTIVE' AND f.lifecycle_state = 'ACTIVE' AND f.valid_until IS NULL"
                : "f.lifecycle_state != 'FORGOTTEN' AND f.lifecycle_state != 'CANDIDATE' "
                + "AND f.valid_from <= " + asOf + " AND (f.valid_until IS NULL OR f.valid_until > " + asOf + ")";
        String sql = "SELECT f.*, bm25(memory_facts_fts) AS score "
                + "FROM memory_facts_fts fts "
                + "JOIN memory_facts f ON f.rowid = fts.rowid "
                + "WHERE memory_facts_fts MATCH ? AND " + temporalWhere + " "
                + "ORDER BY score LIMIT ?";
        try (Cursor c = db.rawQuery(sql, new String[]{cleaned, String.valueOf(Math.max(1, limit * 3))})) {
            while (c.moveToNext()) {
                MemoryFact fact = readFact(c);
                if (!matchesTemporalFilter(fact, asOf)) {
                    continue;
                }
                if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                    continue;
                }
                double score = Math.abs(c.getDouble(c.getColumnIndexOrThrow("score"))) + 0.01;
                out.add(new MemoryHit(fact, score, "sqlite_fts5"));
                if (out.size() >= limit) {
                    break;
                }
            }
        } catch (RuntimeException ignored) {
            List<MemoryFact> pool = asOf == null ? listActiveFacts(null) : listAllFacts(null);
            String lower = cleaned.toLowerCase(Locale.ROOT);
            for (MemoryFact fact : pool) {
                if (!matchesTemporalFilter(fact, asOf)) {
                    continue;
                }
                if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                    continue;
                }
                String hay = (fact.title() + " " + fact.content() + " " + fact.subject() + " " + fact.objectValue())
                        .toLowerCase(Locale.ROOT);
                if (hay.contains(lower)) {
                    out.add(new MemoryHit(fact, 1.0, "sqlite_like"));
                    if (out.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchVector(@NonNull MemoryQuery query, int limit) {
        float[] qVec = query.queryEmbeddingCopy();
        if (qVec == null || qVec.length == 0) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        String queryModelId = query.embeddingModelId();
        List<MemoryFact> pool = asOf == null ? listActiveFacts(null) : listAllFacts(null);
        List<MemoryHit> hits = new ArrayList<>();
        for (MemoryFact fact : pool) {
            if (!matchesTemporalFilter(fact, asOf)) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            if (!fact.matchesEmbeddingSpace(queryModelId, qVec.length)) {
                continue;
            }
            float[] fVec = fact.embeddingCopy();
            if (fVec == null) {
                continue;
            }
            double sim = cosineSimilarity(qVec, fVec);
            if (sim > 0.05) {
                hits.add(new MemoryHit(fact, sim, "sqlite_vector"));
            }
        }
        hits.sort(Comparator.comparingDouble(MemoryHit::score).reversed());
        return hits.size() > limit ? List.copyOf(hits.subList(0, limit)) : List.copyOf(hits);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchGraph(@NonNull MemoryQuery query, int limit) {
        if (!query.includeGraphNeighbors()) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        List<MemoryHit> seeds = searchLexical(query, 3);
        Set<String> seen = new HashSet<>();
        Set<String> neighborNames = new HashSet<>();
        for (MemoryHit h : seeds) {
            seen.add(h.fact().id());
            for (KnowledgeRelation rel : findNeighbors(h.fact().title())) {
                neighborNames.add(rel.sourceEntity().toLowerCase(Locale.ROOT));
                neighborNames.add(rel.targetEntity().toLowerCase(Locale.ROOT));
            }
            if (!h.fact().subject().isBlank()) {
                for (KnowledgeRelation rel : findNeighbors(h.fact().subject())) {
                    neighborNames.add(rel.sourceEntity().toLowerCase(Locale.ROOT));
                    neighborNames.add(rel.targetEntity().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (neighborNames.isEmpty()) {
            return List.of();
        }
        List<MemoryFact> pool = asOf == null ? listActiveFacts(null) : listAllFacts(null);
        List<MemoryHit> out = new ArrayList<>();
        for (MemoryFact f : pool) {
            if (seen.contains(f.id()) || !matchesTemporalFilter(f, asOf)) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(f.scope())) {
                continue;
            }
            if (neighborNames.contains(f.title().toLowerCase(Locale.ROOT))
                    || (!f.subject().isBlank() && neighborNames.contains(f.subject().toLowerCase(Locale.ROOT)))
                    || (!f.objectValue().isBlank() && neighborNames.contains(f.objectValue().toLowerCase(Locale.ROOT)))) {
                out.add(new MemoryHit(f, 0.8 * f.importance(), "sqlite_kg"));
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void compact(long nowMs) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.execSQL("PRAGMA wal_checkpoint(TRUNCATE)");
    }

    @Override
    public synchronized void clearAll() {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("memory_episodes", null, null);
            db.delete("memory_facts", null, null);
            db.delete("core_memory_blocks", null, null);
            db.delete("kg_relations", null, null);
            db.delete("memory_meta", null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Override
    public void close() {
        helper.close();
    }

    private static boolean matchesTemporalFilter(@NonNull MemoryFact fact, @Nullable Long asOfTimestampMs) {
        return asOfTimestampMs == null ? fact.isCurrentlyActive() : fact.isValidAt(asOfTimestampMs);
    }

    private static MemoryFact readFact(Cursor c) {
        byte[] blob = c.getBlob(c.getColumnIndexOrThrow("embedding_blob"));
        float[] vec = blob != null && blob.length > 0 ? decodeFloatArray(blob) : null;
        MemoryStatus status = MemoryStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status")));
        long createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        long updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"));
        String subject = getStringOr(c, "subject", "");
        String predicate = getStringOr(c, "predicate", "");
        String objectValue = getStringOr(c, "object_value", "");
        int evidenceCount = getIntOr(c, "evidence_count", 1);
        long validFrom = getLongOr(c, "valid_from", createdAt);
        Long validUntil = getNullableLong(c, "valid_until");
        long recordedAt = getLongOr(c, "recorded_at", createdAt);
        Long invalidatedAt = getNullableLong(c, "invalidated_at");
        String lifecycleRaw = getStringOr(c, "lifecycle_state", "");
        FactLifecycleState lifecycleState = lifecycleRaw.isBlank()
                ? FactLifecycleState.fromMemoryStatus(status)
                : FactLifecycleState.valueOf(lifecycleRaw);
        String embeddingModelId = getNullableString(c, "embedding_model_id");
        int embeddingDim = vec != null ? vec.length : getIntOr(c, "embedding_dim", 0);
        List<String> sourceEpIds = splitCsv(getNullableString(c, "source_episode_ids_csv"));
        return new MemoryFact(
                c.getString(c.getColumnIndexOrThrow("fact_id")),
                MemoryScope.parse(c.getString(c.getColumnIndexOrThrow("scope"))),
                MemoryCategory.valueOf(c.getString(c.getColumnIndexOrThrow("category"))),
                c.getString(c.getColumnIndexOrThrow("title")),
                c.getString(c.getColumnIndexOrThrow("content")),
                splitCsv(c.getString(c.getColumnIndexOrThrow("tags_csv"))),
                splitCsv(c.getString(c.getColumnIndexOrThrow("links_csv"))),
                c.getDouble(c.getColumnIndexOrThrow("confidence")),
                c.getDouble(c.getColumnIndexOrThrow("importance")),
                c.getInt(c.getColumnIndexOrThrow("access_count")),
                c.getLong(c.getColumnIndexOrThrow("last_accessed_at")),
                c.getString(c.getColumnIndexOrThrow("source_episode_id")),
                c.getString(c.getColumnIndexOrThrow("superseded_by_id")),
                vec,
                status,
                createdAt,
                updatedAt,
                subject,
                predicate,
                objectValue,
                evidenceCount,
                new BiTemporalSpan(validFrom, validUntil, recordedAt, invalidatedAt),
                lifecycleState,
                embeddingModelId,
                embeddingDim,
                sourceEpIds);
    }

    private static String getStringOr(Cursor c, String col, String def) {
        int idx = c.getColumnIndex(col);
        if (idx < 0 || c.isNull(idx)) {
            return def;
        }
        return c.getString(idx);
    }

    @Nullable
    private static String getNullableString(Cursor c, String col) {
        int idx = c.getColumnIndex(col);
        return (idx < 0 || c.isNull(idx)) ? null : c.getString(idx);
    }

    private static int getIntOr(Cursor c, String col, int def) {
        int idx = c.getColumnIndex(col);
        return (idx < 0 || c.isNull(idx)) ? def : c.getInt(idx);
    }

    private static long getLongOr(Cursor c, String col, long def) {
        int idx = c.getColumnIndex(col);
        return (idx < 0 || c.isNull(idx)) ? def : c.getLong(idx);
    }

    @Nullable
    private static Long getNullableLong(Cursor c, String col) {
        int idx = c.getColumnIndex(col);
        return (idx < 0 || c.isNull(idx)) ? null : c.getLong(idx);
    }

    private static KnowledgeRelation readRelation(Cursor c) {
        return new KnowledgeRelation(
                c.getString(c.getColumnIndexOrThrow("source_entity")),
                c.getString(c.getColumnIndexOrThrow("relation_type")),
                c.getString(c.getColumnIndexOrThrow("target_entity")),
                c.getDouble(c.getColumnIndexOrThrow("confidence")),
                c.getLong(c.getColumnIndexOrThrow("updated_at")));
    }

    private static List<String> splitCsv(@Nullable String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static byte[] encodeFloatArray(float[] arr) {
        ByteBuffer buf = ByteBuffer.allocate(arr.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : arr) {
            buf.putFloat(v);
        }
        return buf.array();
    }

    private static float[] decodeFloatArray(byte[] bytes) {
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[bytes.length / 4];
        for (int i = 0; i < out.length; i++) {
            out[i] = buf.getFloat();
        }
        return out;
    }

    private static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        double denom = Math.sqrt(na) * Math.sqrt(nb);
        return denom <= 1e-9 ? 0.0 : dot / denom;
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, String name) {
            super(context, name, null, DB_VERSION);
        }

        @Override
        public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            db.enableWriteAheadLogging();
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE memory_meta (k TEXT PRIMARY KEY, val TEXT NOT NULL)");
            db.execSQL("CREATE TABLE core_memory_blocks ("
                    + "block_key TEXT PRIMARY KEY, content TEXT NOT NULL, max_chars INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE memory_episodes ("
                    + "episode_id TEXT PRIMARY KEY, session_id TEXT NOT NULL, agent_id TEXT NOT NULL, "
                    + "modality TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, "
                    + "importance REAL DEFAULT 0.5, consolidated INTEGER DEFAULT 0, created_at INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE memory_facts ("
                    + "fact_id TEXT PRIMARY KEY, scope TEXT NOT NULL, category TEXT NOT NULL, "
                    + "title TEXT NOT NULL, content TEXT NOT NULL, "
                    + "subject TEXT DEFAULT '', predicate TEXT DEFAULT '', object_value TEXT DEFAULT '', "
                    + "tags_csv TEXT, links_csv TEXT, "
                    + "confidence REAL DEFAULT 0.8, importance REAL DEFAULT 0.5, "
                    + "evidence_count INTEGER DEFAULT 1, access_count INTEGER DEFAULT 0, "
                    + "last_accessed_at INTEGER NOT NULL, source_episode_id TEXT, "
                    + "source_episode_ids_csv TEXT DEFAULT '', superseded_by_id TEXT, "
                    + "embedding_blob BLOB, embedding_dim INTEGER DEFAULT 0, embedding_model_id TEXT, "
                    + "status TEXT NOT NULL, lifecycle_state TEXT DEFAULT 'ACTIVE', "
                    + "valid_from INTEGER DEFAULT 0, valid_until INTEGER, "
                    + "recorded_at INTEGER DEFAULT 0, invalidated_at INTEGER, "
                    + "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX idx_memory_facts_slot "
                    + "ON memory_facts(scope, subject, predicate, lifecycle_state)");
            db.execSQL("CREATE INDEX idx_memory_facts_temporal "
                    + "ON memory_facts(valid_from, valid_until)");
            db.execSQL("CREATE VIRTUAL TABLE memory_facts_fts USING fts5("
                    + "title, content, tags_csv, content='memory_facts', content_rowid='rowid', tokenize='unicode61')");
            db.execSQL("CREATE TRIGGER memory_facts_ai AFTER INSERT ON memory_facts BEGIN "
                    + "INSERT INTO memory_facts_fts(rowid, title, content, tags_csv) VALUES (new.rowid, new.title, new.content, new.tags_csv); END");
            db.execSQL("CREATE TRIGGER memory_facts_ad AFTER DELETE ON memory_facts BEGIN "
                    + "INSERT INTO memory_facts_fts(memory_facts_fts, rowid, title, content, tags_csv) "
                    + "VALUES ('delete', old.rowid, old.title, old.content, old.tags_csv); END");
            db.execSQL("CREATE TRIGGER memory_facts_au AFTER UPDATE ON memory_facts BEGIN "
                    + "INSERT INTO memory_facts_fts(memory_facts_fts, rowid, title, content, tags_csv) "
                    + "VALUES ('delete', old.rowid, old.title, old.content, old.tags_csv); "
                    + "INSERT INTO memory_facts_fts(rowid, title, content, tags_csv) "
                    + "VALUES (new.rowid, new.title, new.content, new.tags_csv); END");
            db.execSQL("CREATE TABLE kg_relations ("
                    + "source_entity TEXT NOT NULL, relation_type TEXT NOT NULL, target_entity TEXT NOT NULL, "
                    + "confidence REAL DEFAULT 0.8, updated_at INTEGER NOT NULL, "
                    + "PRIMARY KEY(source_entity, relation_type, target_entity))");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN subject TEXT DEFAULT ''");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN predicate TEXT DEFAULT ''");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN object_value TEXT DEFAULT ''");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN evidence_count INTEGER DEFAULT 1");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN source_episode_ids_csv TEXT DEFAULT ''");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN embedding_model_id TEXT");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN lifecycle_state TEXT DEFAULT 'ACTIVE'");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN valid_from INTEGER DEFAULT 0");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN valid_until INTEGER");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN recorded_at INTEGER DEFAULT 0");
                db.execSQL("ALTER TABLE memory_facts ADD COLUMN invalidated_at INTEGER");
                db.execSQL("UPDATE memory_facts SET valid_from = created_at, recorded_at = created_at, "
                        + "lifecycle_state = CASE status "
                        + "WHEN 'SUPERSEDED' THEN 'SUPERSEDED' "
                        + "WHEN 'ARCHIVED' THEN 'EXPIRED' "
                        + "WHEN 'DELETED' THEN 'FORGOTTEN' "
                        + "ELSE 'ACTIVE' END, "
                        + "valid_until = CASE WHEN status = 'ACTIVE' THEN NULL ELSE updated_at END, "
                        + "invalidated_at = CASE WHEN status = 'ACTIVE' THEN NULL ELSE updated_at END");
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_memory_facts_slot "
                        + "ON memory_facts(scope, subject, predicate, lifecycle_state)");
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_memory_facts_temporal "
                        + "ON memory_facts(valid_from, valid_until)");
            }
        }
    }
}
