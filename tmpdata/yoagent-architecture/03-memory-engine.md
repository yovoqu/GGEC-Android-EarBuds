# 引擎 03：Memory Engine（四层记忆体系、双时态事实与混合检索）

> **所属层**：L2 Agent SDK 能力与状态引擎层（`com.yovo.biz_agent.internal.kernel.memory`）  
> **对标标杆**：Letta / MemGPT（OS 分层记忆 + Sleep-Time Compute 异步巩固）、Zep / Graphiti（Bi-Temporal 双时态知识图谱与非破坏性事实失效）、Mem0（轻量事实提取与去重）、OpenClaw（本地优先 Markdown Document Vault）

---

## 一、现状源码审查与核心缺陷诊断

当前 `:biz_agent` 已经拥有不错的本地 Document Vault 基础（`DocumentVaultMemoryEngine`、`Bm25InvertedIndex`、`HybridMemoryRetriever`、`BacklinkGraph`、`VaultWal`、`SqliteHybridMemoryEngine`），但深入代码后存在 **5 个实质性断层**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `LibAiModelGateway.java` / `DefaultMemoryService.java` | **向量检索实质死代码**：`LibAiModelGateway` 未覆写 `embed()`（默认返回 `"Embedding not supported"`），且写入 `MemoryFact` / `MemoryEpisode` 时没有任何后台异步 Embedding 管线生成并落盘向量，导致混合检索退化为纯 BM25 关键词检索。 | **P0** |
| 2 | `MemoryFact.java` / `DocumentVaultMemoryEngine.java` | **缺少双时态（Bi-Temporal）与冲突消解机制**：`MemoryFact` 只有 `createdAt`/`updatedAt`，没有 `validFrom`（现实世界生效时间）、`validUntil`（失效时间）和 `supersededBy`（替代链路）。当用户从“我在北京”变成“我搬到上海了”，新旧事实会同时被召回造成自相矛盾。 | **P1** |
| 3 | `WorkingBeliefState.java` | **短期工作记忆易失**：`WorkingBeliefState` 仅驻留 JVM 内存，App 后台被杀或切换进程即完全丢失当前任务进度与未完成意图。 | **P1** |
| 4 | `MemoryCuratorPlugin.java` | **记忆提取过于简陋**：依赖硬编码正则/关键词规则（如“我喜欢…”），无法从自然对话中提取隐含事实、实体关系、用户偏好演变，也缺乏去重合并与矛盾检测。 | **P1** |
| 5 | `MemoryApi.java` / `MemoryPolicy.java` | **缺少记忆隐私治理与程序性记忆层**：缺少按主题/时间范围遗忘（Right-to-be-Forgotten Cascade）、敏感字段脱敏存储、以及“用户纠正过的操作偏好（Procedural Memory）”独立分层。 | **P2** |

---

## 二、业界标杆对标与四层认知记忆模型

融合 **Letta OS 分层** + **Zep Graphiti 双时态** + **Mem0 事实去重** + **OpenClaw 本地透明 Vault**，将记忆严格划分为四层：

| 记忆层级 | 认知定位 | 存储介质 | 生命周期 | 注入/检索策略 |
|---|---|---|---|---|
| **L0 Working Memory（工作记忆）** | 当前会话目标、实时多模态环境信念、未完成任务槽位 | 内存 + 轻量 JSON 快照持久化 | Session 级（支持重启恢复） | 每轮自动注入 **Context Zone C** |
| **L1 Core Memory Blocks（核心人格/画像块）** | `SOUL`（身份基调）、`USER`（核心用户画像）、`ACTIVE_CONTEXT`（当前重点事项） | 本地可读 Markdown (`vault/core/*.md`) | 长期持久化（低频修订） | 稳定注入 **Context Zone B**（享受 KV Cache） |
| **L2 Episodic Memory（情景记忆）** | 按日期/会话归档的对话经历、重要事件摘要、多模态抓拍描述 | `vault/episodes/YYYY-MM-DD.md` + SQLite 索引 | 长期持久化 + 艾宾浩斯衰减 | 按查询触发 **Hybrid RRF 检索** |
| **L3 Semantic & Procedural Memory（语义事实 + 程序性记忆）** | 双时态原子事实（实体-属性-值 + 生效区间）、关系三元组、用户反复确认的做事习惯/偏好规则 | `vault/facts/*.md` + 关系图 + 向量索引 | 永久演化（非破坏性失效 `SUPERSEDED`） | 默认仅检索 `validUntil == null`（当前有效）事实，支持历史时间点回溯 |

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外接口与工具 (MemoryApi & Agent Tools)"]
        MApi["MemoryApi (remember / recall / forget / inspect / consolidate)"]
        MTools["内置记忆工具 (memory_search / memory_save / memory_forget / core_block_update)"]
    end

    subgraph L3_SERVICES["记忆治理与异步巩固层 (Governance & Sleep-Time Compute)"]
        MemSvc["MemoryEngineImpl (统一门面 + Scope/Privacy 策略校验)"]
        Resolver["BiTemporalConflictResolver<br/>事实去重 / 语义冲突检测 / 非破坏性失效 (validUntil + supersededBy)"]
        SleepWorker["SleepTimeConsolidator (异步后台潜意识巩固)<br/>空闲/会话结束触发: 情景提炼 -> 事实抽取 -> 图谱建边 -> 衰减归档"]
        EmbedWorker["AsyncEmbeddingWorker<br/>批量队列 + 断点补偿 + 向量维度校验"]
    end

    subgraph L2_RETRIEVAL["多路混合检索与重排引擎 (Hybrid Retrieval Engine)"]
        QueryPlanner["QueryPlanner (时间范围解析 + 实体抽取 + Scope 过滤)"]
        BM25["Bm25InvertedIndex (中英混合分词 + 字段加权)"]
        VecIdx["VectorIndex (余弦相似度 + 维度隔离)"]
        GraphIdx["BiTemporalRelationGraph (1-2 跳实体关系扩展)"]
        Fusion["RRF Fusion + Ebbinghaus Decay + Temporal Filter + Optional Rerank"]
    end

    subgraph L1_STORAGE["双引擎本地持久化层 (Local-First Storage)"]
        Vault["DocumentVaultMemoryEngine (Markdown + YAML Frontmatter + WAL 崩溃恢复)"]
        Sqlite["SqliteHybridMemoryEngine (FTS5 + Vector Blob + Bi-Temporal 索引表)"]
        WorkSnap["WorkingBeliefSnapshotStore (L0 工作记忆轻量快照)"]
    end

    subgraph L0_PORTS["外部模型端口 (Internal Ports)"]
        Ports["EmbeddingPort | ModelGatewayPort (Sleep-Time LLM) | RerankPort"]
    end

    MApi --> MemSvc
    MTools --> MemSvc
    MemSvc --> Resolver
    MemSvc --> QueryPlanner
    MemSvc --> SleepWorker
    Resolver --> EmbedWorker
    Resolver --> Vault
    Resolver --> Sqlite
    MemSvc --> WorkSnap
    QueryPlanner --> BM25
    QueryPlanner --> VecIdx
    QueryPlanner --> GraphIdx
    BM25 --> Fusion
    VecIdx --> Fusion
    GraphIdx --> Fusion
    EmbedWorker --> Ports
    SleepWorker --> Ports
    Fusion -.可选精排.-> Ports
```

---

## 四、核心状态机设计

### 4.1 双时态事实生命周期状态机（`BiTemporalFactFsm`）

杜绝暴力覆盖与历史幻觉，所有语义事实遵循 **Zep Graphiti 风格的非破坏性状态演进**：

```mermaid
stateDiagram-v2
    [*] --> CANDIDATE : 从对话/工具/Sleep-Time 提取候选事实 (recordedAt=now, validFrom=t_event)

    CANDIDATE --> ACTIVE : 冲突检测通过 (无同主体同槽位冲突) -> 写入 Vault/SQLite & 投递 Embedding 队列
    CANDIDATE --> MERGED_INTO_EXISTING : 语义等价且置信度更高 -> 强化已有事实 confidence & evidenceCount
    CANDIDATE --> REJECTED : 置信度过低 / 命中隐私黑名单 / 明显噪音

    ACTIVE --> ACTIVE : 被再次佐证 (reinforce) 或检索命中 (refresh lastAccessedAt)
    ACTIVE --> SUPERSEDED : 新事实在同 (subject, predicate) 上产生时间冲突 -> 旧事实设 validUntil=new.validFrom, supersededBy=new.id
    ACTIVE --> EXPIRED : 到达显式 TTL 或长期零访问且重要性低于归档阈值
    ACTIVE --> FORGOTTEN : 用户显式执行 forget(id/topic) (硬删除或墓碑化 + 清理向量/倒排)

    SUPERSEDED --> FORGOTTEN : 用户要求彻底遗忘历史轨迹
    EXPIRED --> ACTIVE : 被新对话重新提及唤醒 (reactivate)
    EXPIRED --> FORGOTTEN : 定期清理

    MERGED_INTO_EXISTING --> [*]
    REJECTED --> [*]
    FORGOTTEN --> [*]
```

### 4.2 Sleep-Time 异步巩固状态机（零主对话延迟干扰）

```mermaid
stateDiagram-v2
    [*] --> DORMANT : 系统启动
    DORMANT --> SCHEDULED : 满足触发条件 (会话静默 >= 3min / 累计未巩固消息 >= 10 / 充电空闲)
    SCHEDULED --> DORMANT : 用户立即恢复语音或文本对话 (主动让路，零抢占)
    SCHEDULED --> EXTRACTING : 占用低优先级后台泳道，抽取未巩固情景与候选事实
    EXTRACTING --> RESOLVING : 调用 BiTemporalConflictResolver 去重/冲突失效/建边
    RESOLVING --> EMBEDDING : 批量补齐缺失向量并刷新 BM25/图谱索引
    EMBEDDING --> CORE_SYNCING : 如有高置信度画像变更，增量更新 CoreMemoryBlock (USER/ACTIVE_CONTEXT)
    CORE_SYNCING --> DORMANT : 提交巩固水位线 (watermark) & 落盘
    EXTRACTING --> DORMANT : 离线/预算耗尽 -> 退避重排，不推进水位线
```

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.memory
public enum FactLifecycleState {
    CANDIDATE, ACTIVE, SUPERSEDED, EXPIRED, FORGOTTEN
}

public record BiTemporalSpan(
    long validFromMs,            // 现实世界生效时间
    @Nullable Long validUntilMs, // null 表示当前仍然有效
    long recordedAtMs,           // 系统写入时间
    @Nullable Long invalidatedAtMs
) {}

public record MemoryFact(
    String factId,
    MemoryScope scope,
    MemoryCategory category,     // PREFERENCE, IDENTITY, RELATION, EVENT, PROCEDURAL
    String subject,              // e.g. "user"
    String predicate,            // e.g. "lives_in"
    String objectValue,          // e.g. "Shanghai"
    String canonicalText,
    double confidence,           // [0.0, 1.0]
    int evidenceCount,
    BiTemporalSpan temporal,
    FactLifecycleState state,
    @Nullable String supersededByFactId,
    List<String> sourceEpisodeIds
) {}

// com.yovo.biz_agent.internal.port
public interface EmbeddingPort {
    boolean isAvailable();
    String activeModelId();
    int dimensions();
    CompletableFuture<List<float[]>> embedBatch(List<String> texts, CancellationToken token);
}
```

### 封装边界
- `DocumentVaultMemoryEngine`、`SqliteHybridMemoryEngine`、`BiTemporalConflictResolver`、`AsyncEmbeddingWorker`、`SleepTimeConsolidator` 全部封装在 `internal/kernel/memory/` 与 `internal/android/storage/` 内部。
- 向量表必须持久化 `(embeddingModelId, dimensions)` 元数据：当用户切换 Embedding 模型时，自动标记旧向量为 `STALE` 并由 `AsyncEmbeddingWorker` 后台平滑重建，**严禁将不同模型维度的向量混算余弦相似度**。

---

## 六、分阶段重构清单

- **P0（打通向量断路）**：
  1. 在 `LibAiModelGateway` 中实现 `EmbeddingPort`（对接 `:lib_ai` 已有 `OpenAiEmbeddingsResource` / `QwenEmbeddingsResource` + 新增 Gemini Embedding）。
  2. 引入 `AsyncEmbeddingWorker`，在 `MemoryFact`/`MemoryEpisode` 写入后异步生成向量并落盘，激活 `HybridMemoryRetriever` 的真正 `BM25 + Vector + Graph` RRF 融合。
- **P1（双时态与异步巩固）**：
  1. 升级 `MemoryFact` 增加 `BiTemporalSpan`、`state`、`supersededByFactId` 字段及迁移逻辑（`MemoryMigrator`）。
  2. 实现 `BiTemporalConflictResolver` 与 `SleepTimeConsolidator`（替换当前 `MemoryCuratorPlugin` 简陋正则逻辑）。
  3. 持久化 `WorkingBeliefState` 至本地轻量快照文件，支持进程重启恢复。
- **P2（隐私与程序性记忆）**：
  1. 支持按实体/主题级联遗忘（`forgetByTopic`）与敏感字段写入前 `SecretRedactor` 脱敏。
  2. 独立建模 `PROCEDURAL` 记忆（从用户纠错中提炼可执行习惯，按需注入行为约束）。
