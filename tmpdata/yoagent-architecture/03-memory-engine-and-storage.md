# 03 记忆引擎与解耦双存储后端（Memory Engine & Pluggable Storage）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.memory` + 可选 `internal.android.storage.sqlite`）  
> **默认配置**：`YoBot` 默认采用 **`MarkdownVaultStorageBackend`（纯文本 Markdown + YAML + 真 WAL + 二进制向量分片）**，同时保持 **`SqliteHybridStorageBackend`** 通过同一 SPI 完全解耦、契约 100% 对等。

---

## 一、四层认知记忆金字塔

| 层级 | 认知定位 | 内容形态 | 注入 / 检索策略 |
|---|---|---|---|
| **L0 Working Memory** | 当前会话焦点与实时态势 | 活跃目标、未决子任务、最新多模态感知摘要、双脑洞见（`WorkingBeliefState`） | 单一写者维护，后台防抖异步落盘；每轮注入 **Context Zone C** |
| **L1 Core Memory Blocks** | 长期精炼人设与生活画像 | `SOUL`（身份风格）、`USER`（核心画像 / Living Profile）、`ACTIVE_CONTEXT`（当前重点事项） | 稳定注入 **Context Zone B**（享受 KV Cache）；支持用户在记忆工作台直接编辑 |
| **L2 Episodic Memory** | 跨通道情景时间线 | 按日期归档的对话经历、环境感知事件、重要摘要（带单调 `consolidated` 水位线标记） | 混合 RRF 检索 + 时间倒序游标分页 |
| **L3 Semantic & Procedural Memory** | 双时态原子事实 + 图谱 + 程序性习惯 | 三元组事实（`subject`/`predicate`/`objectValue` + `BiTemporalSpan`）、`KnowledgeRelation` 图谱边、用户纠正过的行为偏好（`PROCEDURAL`） | 默认仅召回 `ACTIVE`（`validUntil == null`）事实；支持 `searchAsOf(query, ts)` 历史回溯；程序性经验经 Dreaming 蒸馏为 `SKILL.md` |

---

## 二、彻底解耦的双存储后端架构图

```mermaid
flowchart TB
    subgraph L4_API["对外门面与工具 (MemoryApi & Workbench)"]
        MApi["MemoryApi\nsearch / searchAsOf / upsertFact / editFact / forgetByTopic\nlistCoreBlocks / updateCoreBlock / listEpisodes / triggerSleepConsolidation"]
        MTools["内置记忆工具 (经 ToolPort 注册)\nmemory_search / memory_save / memory_forget / core_block_update"]
    end

    subgraph L3_COG["记忆认知内核 (100% 存储后端无关 · Pure Java 21)"]
        Svc["MemoryEngineImpl (统一门面 + 隐私脱敏 + 初始 Defaults 保障)"]
        Resolver["BiTemporalConflictResolver\n事实去重 / 槽位冲突消解 / 联动失效旧图谱边"]
        Extractor["UnifiedMemoryExtractor\nLLM 结构化抽取为主 + 统一规则抽取兜底"]
        Sleep["SleepTimeConsolidator\n空闲/消息双触发 + 抢占让路 + 水位线单调推进"]
        Embed["AsyncEmbeddingWorker\n懒维度探测 + 状态去重队列 + 模型版本重建 + LRU 缓存"]
        RRF["HybridRetrievalCoordinator\nBM25 + Vector + 1-2 Hop Graph RRF + 艾宾浩斯衰减 + 可选 Rerank"]
    end

    subgraph SPI["严格解耦的存储后端 SPI (MemoryStorageBackend)"]
        Port["MemoryStorageBackend\n(CoreBlock / BiTemporalFact / Relation / Episode+Cursor / Vector / Maintenance)"]
    end

    subgraph BACKENDS["契约 100% 对等的双存储后端实现"]
        subgraph MD["默认: MarkdownVaultStorageBackend (Pure Java 21)"]
            MD_Files["人类可读 Vault 目录\ncore/*.md | facts/*.md | episodes/YYYY-MM-DD.md | relations.jsonl"]
            MD_Wal["Payload-Complete WAL\n(跨进程 FileLock + 启动完整重放)"]
            MD_Idx["HybridTokenizer (CJK 1/2-gram + Latin) BM25\nBacklinkGraph + 增量 vectors.bin 分片"]
        end
        subgraph SQ["可选: SqliteHybridStorageBackend (Android SQLite)"]
            SQ_Tables["INTEGER PRIMARY KEY 表 + 事务化 FTS5\n(显式 DELETE+INSERT 同步, 6 字段 + CJK 分词辅助列)"]
            SQ_Vec["向量 BLOB 表 (embedding_model, dimensions, float32_blob)"]
        end
    end

    MApi --> Svc
    MTools --> Svc
    Svc --> Resolver
    Svc --> RRF
    Svc --> Sleep
    Sleep --> Extractor
    Sleep --> Resolver
    Sleep --> Embed
    Resolver --> Embed
    Resolver --> Port
    RRF --> Port
    Embed --> Port
    Port -.YoBot 默认启用.-> MD
    Port -.可选高规模启用.-> SQ
```

### 双存储后端能力对等契约矩阵

| 契约维度 | `MarkdownVaultStorageBackend`（YoBot 默认） | `SqliteHybridStorageBackend`（可选） |
|---|---|---|
| **人类可读性与可导出** | 原生 Markdown + YAML Frontmatter，直接可审查/编辑/备份 | 通过标准 `exportMarkdownVault()` 与 Vault 互转 |
| **崩溃原子性与并发安全** | 带完整操作载荷的 JSONL WAL + 跨进程 `FileLock` + 启动完整重放 | SQLite WAL 模式 + 显式事务边界 |
| **全文检索（6 字段 + 中英）** | `HybridTokenizer`（CJK 1/2-gram + 英文词干）覆盖 `title/content/tags/subject/predicate/objectValue` | `memory_facts_fts` 覆盖全部 6 字段 + CJK 分词辅助列 + 安全操作符转义（`-`, `+`, `:`, `AND/OR/NOT/NEAR`） |
| **FTS 索引一致性** | 单写者同步更新内存倒排索引并支持启动校验重建 | 表主键使用 `INTEGER PRIMARY KEY` + **显式 `DELETE` 旧索引 / `INSERT` 新索引**（事务内完成） |
| **向量持久化性能** | 增量二进制分片 `vectors.bin`（记录 ID 偏移表 + 原始 little-endian float32），单条更新无需全量重写 JSON | `fact_vectors` BLOB 表按 `fact_id` 点更新，记录 `(model_id, dimensions)` |
| **情景时间倒序与水位线** | 文件倒序 + 文件内行倒序游标分页（安全转义换行与分隔符），支持 `listUnconsolidatedEpisodes(cursor, limit)` 与 `markEpisodesConsolidated(ids)` | `WHERE consolidated = 0 ORDER BY timestamp_ms ASC, id ASC LIMIT ?` 索引游标 |
| **访问刷新与删除联动** | `recordFactAccess` 后台批量落盘；`deleteFact` 同步清理 `BacklinkGraph` 与 WAL | 事务更新 `last_accessed_at` 与 `access_count`；级联清理图谱边与向量 |
| **无损迁移（`MemoryMigrator`）** | 支持无上限分页流式迁移至 SQLite，完整保留 `consolidated`、`temporal`、`embeddingModelId` 与 `relations` | 同左，双向无损互通 |

---

## 三、四大核心状态机设计

### 3.1 双时态事实生命周期 FSM（`FactLifecycleState`）

```mermaid
stateDiagram-v2
    [*] --> CANDIDATE : 抽取候选事实 (recordedAt=now, validFrom=t_event)

    CANDIDATE --> ACTIVE : 无槽位冲突 -> 写入后端 + 同步图谱边 + 投递 Embedding
    CANDIDATE --> MERGED : 语义等价 -> 强化已有事实 confidence 与 evidenceCount
    CANDIDATE --> REJECTED : 置信度不足 / 敏感词过滤 / 噪音

    ACTIVE --> ACTIVE : 再次佐证(reinforce) 或 检索命中(refresh lastAccessedAt)
    ACTIVE --> SUPERSEDED : 同 (subject, predicate) 新值冲突 -> 旧事实设 validUntil=new.validFrom & supersededBy=new.id\n并联动将旧 KnowledgeRelation 边标记 INVALIDATED
    ACTIVE --> EXPIRED : 超过 TTL 或衰减阈值归档
    ACTIVE --> FORGOTTEN : 用户编辑遗忘/按主题级联遗忘 (墓碑化 + 清理向量/倒排/图谱边)

    SUPERSEDED --> FORGOTTEN : 彻底抹除历史轨迹
    EXPIRED --> ACTIVE : 新对话再次提及唤醒
    EXPIRED --> FORGOTTEN : 定期清理

    MERGED --> [*]
    REJECTED --> [*]
    FORGOTTEN --> [*]
```

### 3.2 Sleep-Time 异步巩固状态机（6 态）

```mermaid
stateDiagram-v2
    [*] --> DORMANT : 初始化 (支持运行时启用时补做 bootstrapCoreDefaults)

    DORMANT --> SCHEDULED : 满足任一触发条件:\n(空闲 >= 3min) OR (未巩固情景 >= 10) OR (充电定时周期) OR (手动触发)
    SCHEDULED --> DORMANT : 用户发起新语音/文本活动 (立即让路, 零抢占)
    SCHEDULED --> EXTRACTING : 在 BackgroundPool 低优先级泳道启动

    EXTRACTING --> RESOLVING : 调用 DEFAULT_FAST_UTILITY LLM 抽取 (离线/失败自动降级统一规则抽取器)
    RESOLVING --> EMBEDDING : BiTemporalConflictResolver 去重 / 冲突失效 / 图谱更新 / 推进 consolidated 水位线
    EMBEDDING --> CORE_SYNCING : 批量补齐缺失向量并刷新检索索引
    CORE_SYNCING --> DORMANT : 增量更新 USER / ACTIVE_CONTEXT 核心块 & 触发技能提炼候选评估 & 提交水位线

    EXTRACTING --> DORMANT : 异常/预算耗尽 -> 退避重排 (不推进水位线)
    RESOLVING --> DORMANT : 被用户活动抢占 -> 保存已提交批次后让路
```

### 3.3 Embedding 空间版本演进与懒探测 FSM

```mermaid
stateDiagram-v2
    [*] --> UNPROBED : 启动或切换 DEFAULT_EMBEDDING 模型 (维度未知, 不阻塞首次探测)

    UNPROBED --> PROBING : 收到首批待向量化批次或检索请求 (携带模型可用性检查)
    PROBING --> READY : embedBatch 返回有效向量 -> 锁定 (modelId, dimensions)
    PROBING --> UNAVAILABLE : 未配置 Embedding 模型或端点不可达 (优雅降级为 BM25+Graph RRF)

    READY --> REINDEXING : 检测到活跃 modelId 变化或维度变化 -> 异步标记旧向量 STALE
    REINDEXING --> READY : 按 inFlightSet 去重分批重建完成 (O(1) 重复入队判定)
    READY --> COOLDOWN_429 : 收到 HTTP 429 Retry-After -> 通知 ModelRouter 限流冷却
    COOLDOWN_429 --> READY : 冷却窗口结束
    UNAVAILABLE --> UNPROBED : 模型池配置变更通知
```

### 3.4 Markdown Vault WAL 崩溃恢复 FSM

```mermaid
stateDiagram-v2
    [*] --> LOCKING : 获取 vault/.lock 跨进程 FileLock
    LOCKING --> SCANNING_WAL : 读取 wal.jsonl
    SCANNING_WAL --> READY : 无未提交事务
    SCANNING_WAL --> REPLAYING : 发现含完整 Payload 的 PENDING 操作记录
    REPLAYING --> COMPACTING_WAL : 按序幂等重放 UPSERT_FACT / DELETE_FACT / APPEND_EPISODE / UPDATE_CORE
    COMPACTING_WAL --> READY : 截断清空已提交 WAL 并刷新索引
    READY --> [*]
```

---

## 四、关键不变量与 Java 21 接口契约

1. **懒探测防死锁**：`EmbeddingPort` 提供显式 `isConfigured()` 状态；首次 `embedBatch()` 允许在 `dimensions() == 0` 时发出并在响应后锁定维度；切换模型时清空旧维度缓存。
2. **O(1) 去重入队**：`AsyncEmbeddingWorker` 维护 `inFlightFactIds` / `inFlightEpisodeIds` 集合，严禁每次入队触发全表扫描；内存向量缓存采用有界 LRU（默认最多缓存最近 512 条情景向量）。
3. **图谱边与事实强一致**：`BiTemporalConflictResolver` 在替代旧事实时，必须在同一逻辑操作内失效对应的 `(subject, predicate, oldObjectValue)` 图谱边。
4. **单调水位线推进**：每批情景巩固完成后，严格调用 `storage.markEpisodesConsolidated(processedIds)`；任何失败路径均不推进水位线，确保零遗漏且零无限重扫。
5. **动态开启完备性**：运行时从关闭切换至开启（`MemoryApi.setEnabled(true)`）时，自动补做 `bootstrapCoreDefaults()`、通过 `ToolPort.registerSourceTools("builtin.memory", BUILTIN_CORE, ...)` 注册工具、触发向量空间核对并注册巩固周期任务。
6. **统一哈希与时钟**：所有内部 ID 与哈希计算使用无符号掩码 `hash & 0x7fffffff`（避免负数），所有时间戳严格注入 `AgentClock`。

```java
package com.yovo.biz_agent.spi;

public interface MemoryStorageBackend extends AutoCloseable {
    MemoryBackendMode mode();

    // L1 Core Blocks
    List<CoreMemoryBlock> listCoreBlocks();
    Optional<CoreMemoryBlock> getCoreBlock(String key);
    void upsertCoreBlock(CoreMemoryBlock block);

    // L2 Episodic (支持严格水位线游标分页)
    void appendEpisode(MemoryEpisode episode);
    List<MemoryEpisode> listEpisodesPage(@Nullable String cursor, int limit);
    List<MemoryEpisode> listUnconsolidatedEpisodes(int limit);
    void markEpisodesConsolidated(Collection<String> episodeIds);

    // L3 Bi-Temporal Semantic & Procedural Facts
    void upsertFact(MemoryFact fact);
    Optional<MemoryFact> getFact(String factId);
    List<MemoryFact> listActiveFactsBySlot(String subject, String predicate);
    List<MemoryFact> listFactsByState(@Nullable FactLifecycleState state, @Nullable String cursor, int limit);
    void deleteFact(String factId);
    void recordFactAccessBatch(Map<String, Long> accessTimestamps);

    // Knowledge Relations (带双时态生效/失效)
    void upsertRelation(KnowledgeRelation relation);
    void invalidateRelation(String subject, String predicate, String objectValue, long invalidatedAtMs);

    // Embedding Vectors (增量点写)
    void putFactVector(String factId, String modelId, float[] vector);
    List<ScoredId> searchVectors(String modelId, float[] queryVector, int topK);

    // Full-Text & Maintenance
    List<ScoredId> searchLexical(String query, int topK, boolean includeHistorical);
    List<ScoredId> searchGraph(String query, int maxHops, int topK);
    void compact();
    void exportMarkdownVault(Path targetDir);
}
```
