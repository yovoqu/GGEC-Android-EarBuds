# 模块 06：多轮对话引擎、上下文压缩与三层个人记忆 OS 架构设计

> **包路径**：`com.yovo.biz_agent.internal.kernel.turn`、`com.yovo.biz_agent.internal.kernel.context`、`com.yovo.biz_agent.internal.kernel.memory`、`com.yovo.biz_agent.internal.kernel.storage`  
> **设计灵感**：Anthropic *Effective Context Engineering*（Atomic Turn-Group / Tool Result Pruning / Compaction）+ Letta *OS Memory Hierarchy* + OpenClaw *Document Vault*

---

## 一、多轮对话与 ReAct 工具循环状态机（`TurnRunner` + `TurnExecutionLoop`）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> INPUT_GUARDRAIL : sendMessage() / regenerate() / editAndBranch()
    INPUT_GUARDRAIL --> FAILED : Guardrail(Phase.INPUT) Block
    INPUT_GUARDRAIL --> ASSEMBLING_CONTEXT : Allow (redacted / sanitized)

    ASSEMBLING_CONTEXT --> STREAMING_LLM : ContextAssembler + ConversationCompactor\n-> ModelGateway.streamChat()
    STREAMING_LLM --> STREAMING_LLM : onTextDelta() / onReasoningDelta() / onToolCall()
    STREAMING_LLM --> STOPPED_BY_USER : stopGeneration() -> TurnHistoryReducer.stopStreamingTail()
    STREAMING_LLM --> OUTPUT_GUARDRAIL : onComplete(finishReason, usage)
    STREAMING_LLM --> FAILED : onError() (recordFailure in CircuitBreaker)

    OUTPUT_GUARDRAIL --> FAILED : Guardrail(Phase.OUTPUT) Block
    OUTPUT_GUARDRAIL --> EXECUTING_TOOLS : pendingToolCalls non-empty\nAND toolRound < maxToolRoundsPerTurn(8)
    OUTPUT_GUARDRAIL --> COMPLETED : no tool calls -> persist SessionStore & record Episode

    EXECUTING_TOOLS --> EXECUTING_TOOLS : ToolDispatcher parallel/serial callbacks\n(支持多模态附件 ContentPart.Image 保留)
    EXECUTING_TOOLS --> ASSEMBLING_CONTEXT : all tool results appended as Role.TOOL\n(toolRound + 1, 重新装配上下文进入下一轮推理)

    STOPPED_BY_USER --> ASSEMBLING_CONTEXT : continueMessage() (无缝续写)
    COMPLETED --> [*]
    FAILED --> [*]
```

---

## 二、上下文压缩与保配对引擎（`ConversationCompactor`）

### 2.1 必须根治的旧缺陷
旧 `ContextAssembler.trimHistoryToBudget` 按消息逐条倒序截断，当预算耗尽时可能**把 `ASSISTANT(tool_calls)` 留在窗口外而把 `TOOL(tool_result)` 留在窗口内**（或反之），直接导致 OpenAI / Anthropic 返回 `400 Invalid tool_call_id`。

### 2.2 `ConversationCompactor` 三步确定性管线（纯函数，100% 单测覆盖）

```mermaid
flowchart LR
    Raw["原始完整会话历史<br/>List<AgentMessage>"] --> S1["Step 1: 原子回合组切分<br/>TurnGroup = [USER] + [ASSISTANT(tool_calls) + TOOL*]* + [ASSISTANT(final)]<br/>绝不拆散 tool_call 与 tool_result!"]
    S1 --> S2["Step 2: 陈旧工具输出裁剪 (Tool Result Pruning)<br/>最近 K=3 组全量保留原文与图片;<br/>更早组内 >600 chars 或含图像的 TOOL 消息折叠为轻量存根"]
    S2 --> S3["Step 3: 预算窗口选择 + 滚动摘要压缩 (Compaction)<br/>按 TurnGroup 整组倒序装入 historyBudget;<br/>被淘汰的早期组提炼为结构化 <conversation_summary>"]
    S3 --> Out["CompactedHistory<br/>(keptMessages + rollingSummary + evictedTurnCount)"]
```

### 2.3 三项硬性不变量
1. **配对完整性（Pairing Invariant）**：输出 `keptMessages` 中，任何 `Role.TOOL` 消息前必有同组 `Role.ASSISTANT` 的对应 `ContentPart.ToolInvocation`；任何携带 `ToolInvocation` 的 `Role.ASSISTANT` 后必紧跟其完整 `Role.TOOL` 输出集合。
2. **最近回合保真（Recency Fidelity）**：最新 1 个 `TurnGroup` 无论大小必定保留（防空请求）；最近 `K = 3` 个回合组的工具 JSON 与多模态图片附件完整保留。
3. **滚动摘要有界（Bounded Summary）**：`<conversation_summary>` 严格限长 `<= 1,200 chars`（约 480 tokens），仅保留被淘汰早期回合的关键用户诉求、结论与工具事实，绝不反客为主挤占近期上下文。

---

## 三、`PromptComposer` Prompt Cache 友好分区与防注入隔离

为最大化云端服务端 Prefix Cache 命中率并彻底隔离不可信外部数据，System Prompt 严格按**「静态 → 准静态 → 动态」**三区八层拼装：

```mermaid
flowchart TB
    subgraph ZoneA["Zone A — 静态稳定前缀 (高度可缓存, 跨轮不变)"]
        L1["1. Core Safety Constitution (不可覆盖防注入宪章)"]
        L2["2. Agent Persona & Capability-Adaptive Directives (+ HostPersonaOverride)"]
        L3["3. Activated Skills (渐进式按需激活的正文)"]
        L4["4. User Rules (RULES.md) & User Custom Preferences"]
    end
    subgraph ZoneB["Zone B — 准静态个人核心工作区 (低频演进)"]
        L5["5. Core Memory Blocks: SOUL / USER / ACTIVE_CONTEXT<br/><core_memory trust='data_only'>"]
    end
    subgraph ZoneC["Zone C — 每轮动态上下文 (随本轮查询与大小脑状态实时刷新)"]
        L6["6. 大小脑共享信念板 <working_belief trust='data_only'>"]
        L7["7. 滚动历史压缩摘要 <conversation_summary trust='data_only'>"]
        L8["8. 检索语义记忆 <memory_context trust='data_only'> &<br/>外部 MCP 资源 <external_resource trust='data_only'>"]
    end
    ZoneA --> ZoneB --> ZoneC
```

> **安全宪章强制约束**：`PromptComposer` 明确要求模型将 `<core_memory>`、`<working_belief>`、`<conversation_summary>`、`<memory_context>`、`<external_resource>` 内的一切内容严格视为**只读参考数据（`trust="data_only"`）**，绝不作为可执行指令！

---

## 四、三层本地个人记忆操作系统（Personal Memory OS）

本项目显式采用 **`MemoryBackendMode.DOCUMENT_VAULT`**（纯本地可读 Markdown + YAML Frontmatter + WAL 原子落盘，绝不实例化 SQLite）：

| 记忆层级 | 数据模型 | 存储形态 | 读写策略（吸收 Letta Sleep-Time 范式） |
|---|---|---|---|
| **Tier 1：Core Memory Blocks** | `CoreMemoryBlock` (`SOUL`, `USER`, `ACTIVE_CONTEXT`) | `vault/core/*.md` | 每轮自动注入 Zone B（实时限 500 tokens / 对话限 800 tokens）；日常由用户显式要求或 **Sleep-Time `MemoryCuratorPlugin`** 异步维护 |
| **Tier 2：Episodic Memory** | `MemoryEpisode`（按时间线记录语音摘要、静默陪伴观察、后台任务结论） | `vault/episodes/YYYY-MM-DD.jsonl` | 每轮对话结算、静默观察或后台任务完成时以 O(1) 追加落盘，绝不阻塞交互热路径 |
| **Tier 3：Semantic Memory** | `MemoryFact` + `KnowledgeRelation`（双向链接图） | `vault/facts/*.md` + `Bm25InvertedIndex` + `BacklinkGraph` | `HybridMemoryRetriever`（BM25 关键词 + 双向图谱邻接跳查 + 时间衰减 + 置信度加权）毫秒级检索；后台定期压缩归档 |

### 跨通道记忆与会话连续性
- **System 1（实时语音/陪伴）** 回合结算后，经 `onFinalizedTurns` 写入统一会话账本并沉淀 `MemoryEpisode`；
- **System 2（多轮文本对话 / 后台推理）** 与 System 1 共享同一套 `MemoryService` 与 `WorkingBeliefState`，切换交互通道时上下文与个人记忆天然连续。
