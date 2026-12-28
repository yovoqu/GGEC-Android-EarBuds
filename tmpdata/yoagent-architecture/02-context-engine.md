# 引擎 02：Context Engine（上下文构建、缓存注入、清理与增量压缩）

> **所属层**：L2 Agent SDK 能力与状态引擎层（`com.yovo.biz_agent.internal.kernel.context`）  
> **对标标杆**：Anthropic Effective Context Engineering（Prompt Caching 断点、Tool Result Clearing、Compaction、Just-In-Time Context）、Claude Code Context Harness、Google ADK Context View

---

## 一、现状源码审查与核心缺陷诊断

逐行审查 `ContextAssembler.java`、`PromptComposer.java`、`ConversationCompactor.java` 后，发现当前 Context Engine 虽然雏形正确（已有原子回合组和 Zone A/B/C 概念），但存在 **5 个直接影响生产质量与成本的严重缺陷**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `PromptComposer.java` | **Prompt Cache 断点完全未打通**：`compose()` 最终拼成一整段扁平 `String`，没有保留结构化的 `PromptBlock(zone, cacheable, content)`；下游 `LibAiModelGateway` 根本不知道哪里该挂 Anthropic `cache_control: {"type":"ephemeral"}`！更严重的是：`activatedSkillBodies` 被混在 Zone A 且方法签名里的 `discoverableSkills` **完全未被使用**。 | **P0** |
| 2 | `ConversationCompactor.java` | **压缩策略过于简陋且每轮击穿缓存**：仅靠 `clip(txt, 90)` 做暴力字符串截断，没有任何语义提炼；且每次 `assemble()` 都从头重算压缩摘要并塞进消息数组，**导致每一轮的历史前缀都在变化，Prompt Cache 命中率归零**。 | **P0** |
| 3 | `ConversationCompactor.java` / `ContextAssembler.java` | **缺少 Tool Result Clearing（轻量工具结果清理）**：在触发重度压缩之前，没有优先清理历史回合中占 80%+ Token 的冗长旧工具输出（保留最近 K 条 + `excludeTools` 白名单），导致有效对话很快被无用的历史 JSON 挤爆。 | **P0** |
| 4 | `ConversationCompactor.java` | **Token 计量过于粗糙**：全局写死 `text.length() / 2.5`，既未校准真实 API 返回的 `AgentUsage.inputTokens`，也未接入 `:lib_ai` 现成的 `YoTokenCounter`（Anthropic / OpenAI 精确计数），在中英文/代码/多模态图片混合场景误差高达 3x。 | **P1** |
| 5 | `ContextAssembler.java` / `ToolDispatcher.java` | **缺少溢出产物卸载（Artifact Spilling）与子 Agent 视图隔离**：超长上下文或工具大结果直接截断丢失，没有生成可按 URI 分段重读的 `ArtifactRef`；也无法为 `SubAgent` 构造裁剪后的独立上下文视图。 | **P1** |

---

## 二、业界标杆对标与设计原则

吸收 Anthropic Context Engineering 黄金法则，确立 **四级防御流水线** 与 **严格前缀不变性（Prefix Stability）**：

1. **黄金法则一：严格冻结静态前缀（Zone A）**：系统指令、工具 JSON Schema 列表、Level 1 技能索引目录构成完全不变的 Zone A；**严禁在 Zone A 内注入当前时间戳、动态信念、最新记忆或随机 RequestId**，以确保 Anthropic/OpenAI/Gemini 服务端 KV Cache 稳定命中（成本降低 75%–90%，首字延迟降低 50%+）。
2. **黄金法则二：先卸载（Spill）→ 再清旧工具（Clear）→ 最后增量压缩（Compact）**：
   - **L0 产物卸载（Spill）**：单条工具输出 > `8 KB` 时自动落盘至 `ArtifactSpillStore`，上下文仅保留 `ArtifactRef` + 首尾预览。
   - **L1 轻量工具清理（Tool Result Clearing）**：总占用 > `65%` 窗口预算时，清理 `keepRecentToolResults = 3` 之外的历史工具输出，替换为 `[tool_result cleared; artifact=artifact://...; summary=...]`。
   - **L2 持久化增量压缩（Incremental Compaction）**：总占用 > `80%` 窗口预算时，调用轻量 `COMPACTOR` 模型对最老的若干原子回合组生成结构化增量摘要，并**持久化为 `CompactionCheckpoint(upToMessageId, summary)`**——后续回合直接复用该检查点，不再每轮重算！断网/预算不足时自动回退至高质量启发式压缩。
   - **L3 硬窗口保护（Emergency Trim）**：极端情况下按原子回合组（保证 `assistant(tool_calls)` + `tool_results` 绝不被拆散）安全丢弃最老历史。

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_PORT["引擎对外契约 (ContextPort)"]
        CPort["ContextPort<br/>assemble(ContextRequest) -> AssembledPrompt<br/>forkForSubAgent(SubAgentViewSpec)<br/>spillArtifact(bytes, mime) -> ArtifactRef"]
    end

    subgraph L3_PIPELINE["四级上下文组装管线 (Context Assembly Pipeline)"]
        Assembler["ContextEngineImpl (总编排器)"]
        Composer["StructuredPromptComposer<br/>生成有序 List&lt;PromptBlock&gt; (Zone A / B / C)"]
        Cleaner["ToolResultCleaner<br/>按 trigger/keep/clearAtLeast/excludeTools 清理旧工具载荷"]
        Compactor["IncrementalCompactor<br/>双轨摘要: LLM Compactor + Heuristic Fallback<br/>持久化 CompactionCheckpoint 防重复压缩"]
        GroupGuard["AtomicTurnGroupGuard<br/>保障 assistant(tool_calls) 与 tool_results 永不拆散"]
    end

    subgraph L2_BUDGET["预算、计量与产物层 (Budget, Metering & Spill)"]
        Budgeter["TokenBudgetPlanner<br/>按模型 ContextWindow 动态划分 System/Tools/Memory/History/Output 配额"]
        Estimator["CalibratedTokenMeter<br/>EMA 真实 Usage 校准 + 可选 TokenCounterPort 精确计数 + 图片/音频固定成本模型"]
        SpillStore["ArtifactSpillStore<br/>超长载荷落盘 artifact://session/run/id + 分页读取工具支持"]
    end

    subgraph L1_INPUTS["上游信息源端口 (Context Contributors)"]
        In_Inst["InstructionProvider (Persona / Policy)"]
        In_Skill["SkillPort (Level 1 索引 + Level 2 激活正文)"]
        In_Mem["MemoryPort (Core Blocks + Recalled Facts)"]
        In_Belief["WorkingBeliefState (动态实时信念)"]
        In_Sess["SessionStore (原始消息历史 + CompactionCheckpoint)"]
    end

    CPort --> Assembler
    Assembler --> Budgeter
    Assembler --> Composer
    Assembler --> Cleaner
    Assembler --> Compactor
    Cleaner --> GroupGuard
    Compactor --> GroupGuard
    Budgeter --> Estimator
    Cleaner --> SpillStore
    Assembler --> In_Inst
    Assembler --> In_Skill
    Assembler --> In_Mem
    Assembler --> In_Belief
    Assembler --> In_Sess
```

### Prompt 三分区与缓存断点规范（`Zone A / B / C`）

| 分区 | 包含内容 | 变化频率 | Cache Breakpoint 策略 |
|---|---|---|---|
| **Zone A（冻结前缀）** | 1. 平台安全护栏指令<br>2. Agent Persona 静态指令<br>3. 工具定义目录（按名称字典序稳定排序）<br>4. Skill Level 1 索引目录（`name` + `description`） | 跨多轮完全不变 | **强制挂载 `CacheBreakpoint(EPHEMERAL_5M)`**（Anthropic 挂在最后一个静态 System Block 与最后一个 Tool 上；OpenAI/Gemini 自动或显式命中前缀缓存） |
| **Zone B（半静态会话前缀）** | 1. `CoreMemoryBlock`（`SOUL` / `USER` / `ACTIVE_CONTEXT`）<br>2. 当前会话已激活的 Skill Level 2 正文（按激活顺序追加，永不重排已有块）<br>3. 持久化的 `CompactionCheckpoint` 摘要块 | 仅在激活新技能或触发压缩时追加变化 | **挂载第二个 `CacheBreakpoint(EPHEMERAL_5M)`**（置于最后一个稳定历史检查点末尾） |
| **Zone C（动态每轮上下文）** | 1. 当前时间 / 设备可用能力摘要（通过末尾 System Reminder 或 User 消息前导块注入，**绝不放进 Zone A**）<br>2. 本轮召回的 `MemoryHit` 列表<br>3. `WorkingBeliefState` 快照<br>4. 活跃滑动窗口历史消息与当前用户输入 | 每轮变化 | **不设缓存断点**（紧随 Zone B 断点之后，保证前缀 100% 命中） |

---

## 四、核心状态机设计：自适应上下文压力与压缩 FSM

```mermaid
stateDiagram-v2
    [*] --> MEASURING : 收到 assemble(sessionId, modelLimits)

    MEASURING --> COMPOSE_READY : totalTokens <= 65% budget (健康绿区)
    MEASURING --> CLEARING_TOOL_RESULTS : 65% < totalTokens <= 80% budget (轻度压力黄区)
    MEASURING --> COMPACTING_LLM : totalTokens > 80% budget (重度压力橙区)

    CLEARING_TOOL_RESULTS --> COMPOSE_READY : 清理旧工具载荷后 <= 75% budget
    CLEARING_TOOL_RESULTS --> COMPACTING_LLM : 清理后仍 > 75% budget (释放量不足)

    COMPACTING_LLM --> CHECKPOINT_SAVED : COMPACTOR 模型返回结构化增量摘要
    COMPACTING_LLM --> COMPACTING_HEURISTIC : 离线 / 模型超时 / 预算不足降级

    COMPACTING_HEURISTIC --> CHECKPOINT_SAVED : 启发式提炼(保留目标/决策/错误/待办/实体)

    CHECKPOINT_SAVED --> COMPOSE_READY : 更新持久化 CompactionCheckpoint 后 <= 85% budget
    CHECKPOINT_SAVED --> EMERGENCY_TRIM : 仍 > 85% budget (极端超长单轮或红区)

    EMERGENCY_TRIM --> COMPOSE_READY : 按 AtomicTurnGroup 丢弃最老整组至 <= 85% budget

    COMPOSE_READY --> [*] : 输出 AssembledPrompt(blocks, messages, budgetReport, cacheKeys)
```

### 状态机核心不变式
1. **单调检查点不变式**：`CompactionCheckpoint` 绑定到单调递增的 `upToMessageId`，只有在真正进入 `COMPACTING_*` 状态时才会推进检查点，**正常绿区/黄区回合零重算、零改写检查点文本**，彻底保护 KV Cache。
2. **原子组完整不变式**：无论是 `CLEARING_TOOL_RESULTS`、`COMPACTING_*` 还是 `EMERGENCY_TRIM`，切割点必须落在 `AtomicTurnGroup` 边界上，严禁切开 `[assistant(tool_calls), tool_result_1..N]`。
3. **清旧收益门限（`clearAtLeast`）**：参照 Anthropic 最佳实践，只有当待清理历史工具结果可释放 Token ≥ `clearAtLeastTokens`（默认 2,000 tokens）时才执行清理，避免为了省几十个 Token 反而破坏尾部 KV 缓存。

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.context
public enum PromptZone {
    ZONE_A_STATIC,       // 绝对冻结前缀（Persona + Tools + Skill L1）
    ZONE_B_SESSION_WARM, // 半静态会话块（Core Memory + Activated Skills + Compaction Checkpoint）
    ZONE_C_DYNAMIC       // 动态每轮注入（Time/Recall/Belief/Live History）
}

public record PromptBlock(
    String blockId,
    PromptZone zone,
    boolean cacheBreakpoint,
    String text
) {}

public record CompactionCheckpoint(
    String sessionId,
    String upToMessageId,
    int compactedMessageCount,
    String structuredSummary,   // Goal / Decisions / OpenTasks / KeyFacts / Artifacts
    long createdAtMs
) {}

public record ArtifactRef(
    String uri,                 // e.g. artifact://sess_1/run_9/tool_42.json
    String mimeType,
    long byteSize,
    String preview              // 前 512 字符 + 后 256 字符摘要
) {}

public record AssembledPrompt(
    List<PromptBlock> systemBlocks,
    List<AgentMessage> messages,
    ContextBudgetReport budgetReport
) {}
```

---

## 六、分阶段重构清单

- **P0**：
  1. 将 `PromptComposer` 升级为输出结构化 `List<PromptBlock>`，明确标注 `ZONE_A_STATIC` / `ZONE_B_SESSION_WARM` / `ZONE_C_DYNAMIC` 与 `cacheBreakpoint`，并立即修复**忽略 `discoverableSkills` 的 Bug**。
  2. 新增 `ToolResultCleaner`（支持 `triggerRatio`、`keepRecent`、`clearAtLeastTokens`、`excludeTools`）。
  3. 改造 `ConversationCompactor` 为 `IncrementalCompactor`：支持持久化 `CompactionCheckpoint`，默认走轻量 `COMPACTOR` 模型生成结构化摘要，失败/离线时自动回退启发式压缩。
- **P1**：
  1. 实现 `CalibratedTokenMeter`（结合每轮真实 `AgentUsage.inputTokens` 做 EMA 动态系数校准 + 接入 `TokenCounterPort`）。
  2. 实现 `ArtifactSpillStore` 及内置 `read_artifact(uri, offset, length)` 分页读取工具。
  3. 实现 `ContextPort.forkForSubAgent()`，为 Sub-Agent 提供洁净上下文视图。
- **P2**：
  1. 增加 Context Telemetry 面板指标（Cache 命中率、每轮压缩节省率、Tool Clearing 触发频次）。
