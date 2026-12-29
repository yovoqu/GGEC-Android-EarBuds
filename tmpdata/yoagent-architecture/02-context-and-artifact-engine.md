# 02 上下文与产物引擎（Context & Artifact Engine）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.context`）  
> **设计原则**：三区存储物理隔离 · 前缀绝对稳定 · 缓存锚定清理 · 精确 Token 校准 · 产物安全卸载

---

## 一、模块定位与职责边界

上下文与产物引擎负责在每轮模型推理前，从多源信息端口组装出**高信噪比、严格前缀稳定、预算受控**的模型工作上下文，并将超大中间载荷安全卸载至产物存储。

- **三区存储物理隔离**：
  1. **Visible Chat Transcript（`SessionStore`）**：面向 UI 渲染与用户审计的完整不可变流水，永不被摘要或清理动作破坏。
  2. **Model Working Context（`AssembledPrompt`）**：按模型窗口预算动态投影的请求视图，承载 Prompt Cache 断点、工具清理占位符与检查点摘要。
  3. **Durable Memory / Skill Store**：跨会话长期演化的记忆与技能知识库，按需注入 `Zone B`/`Zone C`。
- **统一服务全通道**：文本对话、实时语音建连/热切换、Sub-Agent 委派与 Workflow LLM 节点均通过统一的 `ContextPort.assemble(AssemblyRequest)` 与 `ContextPort.forkForSubAgent(SubAgentViewSpec)` 获取上下文。

---

## 二、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_PORT["对外契约 (ContextPort)"]
        CPort["ContextPort\nassemble(AssemblyRequest) -> AssembledPrompt\nforkForSubAgent(SubAgentViewSpec) -> AssembledPrompt\nrecordActualUsage(modelId, estimated, actual)\nspillArtifact(sessionId, runId, bytes, mime) -> ArtifactRef"]
    end

    subgraph L3_PIPELINE["四级缓存安全组装管线"]
        Engine["ContextEngineImpl (总编排器)"]
        Composer["StructuredPromptComposer\n三区 PromptBlock + Cache 断点预算器 (maxBreakpoints=4)"]
        Defer["DeferredToolCatalog\n轻量工具存根 (defer_loading) + 按需 Schema 展开"]
        Cleaner["AnchoredToolResultCleaner\n基于稳定锚点的批量清理 (保护前缀 KV Cache)"]
        Compactor["IncrementalCompactor\nLLM 摘要为主 + 结构化启发式兜底 + 持久化 Checkpoint"]
        GroupGuard["AtomicTurnGroupGuard\n确保 assistant(tool_calls) 与全部 tool_results 成对完整"]
    end

    subgraph L2_METER["精确计量与产物卸载层"]
        Planner["TokenBudgetPlanner\n动态划分 System / Tools / Memory / History / Output 配额"]
        Meter["CalibratedTokenMeter\n完整计入 System + Tools Schema + History + Media\nEMA 真实 Usage 校准 + 可选 TokenCounterPort 精确计数"]
        Spill["ArtifactSpillStore\n路径: artifacts/<sessionId>/<runId>/<seq>.ext\n会话隔离校验 + LRU/TTL 磁盘配额回收 + read_artifact 工具"]
    end

    subgraph L1_INPUTS["上游信息源端口 (Internal Ports)"]
        Inst["InstructionProvider (分通道分层人格)"]
        Skill["SkillPort (Level 1 索引 + Level 2 已激活正文)"]
        Mem["MemoryPort (Core Blocks + Recalled Facts/Episodes)"]
        Belief["WorkingBeliefSupplier (L0 实时信念)"]
        Sess["SessionStore (原始消息 + CompactionCheckpoint)"]
        Model["ModelGatewayPort (COMPACTOR 角色摘要调用)"]
    end

    CPort --> Engine
    Engine --> Planner --> Meter
    Engine --> Composer
    Composer --> Defer
    Engine --> Cleaner --> GroupGuard
    Engine --> Compactor --> GroupGuard
    Cleaner --> Spill
    Engine --> Inst
    Engine --> Skill
    Engine --> Mem
    Engine --> Belief
    Engine --> Sess
    Compactor --> Model
```

---

## 三、三区前缀稳定 `PromptBlock` 与多厂商缓存映射

| 分区 | 包含内容 | 变动频率 | Cache Breakpoint 与映射规则 |
|---|---|---|---|
| **Zone A（绝对冻结前缀）** | 1. 平台安全护栏规则<br>2. Agent 核心静态指令（按通道裁剪）<br>3. `defer_loading` 轻存根目录与工具命名策略（**不重复渲染已随原生 `tools` 字段发送的完整 JSON Schema**）<br>4. Skill Level 1 发现索引（按名称字典序稳定排列） | 跨多轮完全不变 | 标记 `cacheBreakpoint=true`（占用 1 个断点）。Anthropic 在末尾挂载 `ephemeral`；工具列表末尾按剩余断点预算挂载；OpenAI 使用顶层 `prompt_cache_key`；Gemini 仅在显式创建 `cachedContents/{id}` 时启用并剥离重复 `systemInstruction`/`tools` |
| **Zone B（半静态会话前缀）** | 1. `CoreMemoryBlock`（`SOUL` / `USER` / `ACTIVE_CONTEXT`）<br>2. 用户静态自定义指令（`userCustomInstructions`）<br>3. 会话已激活 Skill Level 2 正文（严格按激活时间追加，永不重排）<br>4. 持久化的 `CompactionCheckpoint` 结构化摘要块 | 仅在激活新技能或触发压缩时单调追加 | 标记 `cacheBreakpoint=true`（占用 1–2 个断点，严格遵守 Anthropic 单请求 `<= 4` 断点总预算） |
| **Zone C（动态每轮上下文）** | 1. 当前时间、连接设备实时状态与能力变更提醒<br>2. 本轮混合检索召回的 `MemoryHit` 列表<br>3. `WorkingBeliefState` 动态信念快照<br>4. 活跃滑动窗口消息与当前用户输入 | 每轮变化 | `cacheBreakpoint=false`，紧随 Zone B 断点之后 |

---

## 四、核心状态机：自适应上下文压力与缓存锚定压缩 FSM

```mermaid
stateDiagram-v2
    [*] --> MEASURING : assemble(request) 计算 system + toolsSchema + history + media 总量

    MEASURING --> COMPOSE_READY : ratio <= 0.65 (HEALTHY 绿区)
    MEASURING --> CLEARING_TOOL_RESULTS : 0.65 < ratio <= 0.80 (黄区)
    MEASURING --> COMPACTING_LLM : ratio > 0.80 (橙区)

    CLEARING_TOOL_RESULTS --> COMPOSE_READY : 锚点清理可释放 >= clearAtLeastTokens -> 推进并持久化 clearingAnchorId
    CLEARING_TOOL_RESULTS --> CLEARING_SKIPPED : 可释放 < clearAtLeastTokens (保持前缀缓存不变)
    CLEARING_SKIPPED --> COMPOSE_READY : ratio <= 0.80
    CLEARING_SKIPPED --> COMPACTING_LLM : ratio > 0.80

    COMPACTING_LLM --> CHECKPOINT_SAVED : COMPACTOR 模型成功产出结构化增量摘要
    COMPACTING_LLM --> COMPACTING_HEURISTIC : 离线 / 超时 / 无可用模型 -> 自动降级
    COMPACTING_HEURISTIC --> CHECKPOINT_SAVED : 提炼目标 / 决策 / 未决待办 / 关键实体 / 产物 URI

    CHECKPOINT_SAVED --> COMPOSE_READY : 更新持久化 CompactionCheckpoint 后 ratio <= 0.85
    CHECKPOINT_SAVED --> EMERGENCY_TRIM : ratio > 0.85 (红区)
    CHECKPOINT_SAVED --> SINGLE_GROUP_OVERFLOW : totalGroups <= 1 且仍 > 0.80

    SINGLE_GROUP_OVERFLOW --> EMERGENCY_TRIM : 针对当前超长组内旧工具结果强制卸载至 ArtifactSpillStore

    EMERGENCY_TRIM --> COMPOSE_READY : 按 AtomicTurnGroup 裁剪最老整组至 <= 0.85 (报告真实 trimmed 状态)

    COMPOSE_READY --> [*] : 输出 AssembledPrompt(blocks, messages, budgetReport, cacheKey)
```

### 状态机核心不变量
1. **缓存锚定清理（Cache-Safe Anchored Clearing）**：`ToolResultCleaner` 维护持久化的 **`clearingAnchorMessageId`**（而非每轮滑动的“保留最近 3 条”）。只有当新累积满足清理条件的工具载荷总量 `>= clearAtLeastTokens`（默认 2,000 tokens）时，才将锚点一次性向前跳跃推进并落盘，避免每一轮都在历史中部篡改消息文本击穿 KV Cache。
2. **精确计量闭环**：`estimateTotalTokens()` 必须包含 `systemBlocks + nativeToolSchemas + messages + mediaCost`；`recordActualUsage()` 仅在包含同等口径时更新 EMA 校准因子（限制合理区间 `[0.5, 2.0]`），并周期性调用 `TokenCounterPort` 进行基准锚定。
3. **单组防卡死**：单回合内出现海量连续工具调用（`totalGroups <= 1`）时，优先将组内早期大工具输出卸载至 `ArtifactSpillStore`，绝不出现既不压缩也不裁剪的死角。
4. **状态报告如实反映**：`PressureZone` 枚举值必须严格对应实际执行动作（未执行清理时保持 `HEALTHY`，未真实裁剪时 `emergencyTrimmed = false`）。
5. **Sub-Agent 能力继承**：`forkForSubAgent()` 必须传入子代理实际绑定的模型能力集合 `activeModelCapabilities`，确保视觉/工具指令正确保留。
6. **产物存储隔离与配额**：`ArtifactSpillStore` 根目录固定为 `<storageRootDir>/artifacts/<sessionId>/<runId>/`（单层目录无嵌套），内置 `read_artifact(uri, offset, length)` 强制校验 `uri.sessionId == context.sessionId()`，并按 LRU + TTL（默认 7 天）与总配额（默认 64 MB）自动回收。

---

## 五、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.context;

public enum PromptZone {
    ZONE_A_STATIC,       // 绝对冻结前缀
    ZONE_B_SESSION_WARM, // 半静态会话增量
    ZONE_C_DYNAMIC       // 动态每轮注入
}

public enum PressureZone {
    HEALTHY_GREEN,
    CLEARED_YELLOW,
    COMPACTED_ORANGE,
    TRIMMED_RED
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
    String clearingAnchorMessageId,
    int compactedMessageCount,
    String structuredSummary,   // Goal / Decisions / OpenTasks / KeyFacts / Artifacts
    long createdAtMs
) {}

public record ArtifactRef(
    String uri,                 // artifact://<sessionId>/<runId>/<seq>.<ext>
    String sessionId,
    String mimeType,
    long byteSize,
    String preview
) {}
```

```java
package com.yovo.biz_agent.internal.port;

public interface ContextPort {
    AssembledPrompt assemble(AssemblyRequest request);
    AssembledPrompt forkForSubAgent(SubAgentViewSpec spec);
    void recordActualUsage(String modelId, int estimatedTokens, int actualInputTokens);
    ArtifactRef spillArtifact(String sessionId, String runId, byte[] content, String mimeType, String label);

    record AssemblyRequest(
        String sessionId,
        String agentId,
        String channelType,                  // TEXT / VOICE_REALTIME / BACKGROUND
        AgentSpec agentSpec,
        Set<ModelCapability> modelCaps,
        int modelContextWindowTokens,
        int reservedOutputTokens,
        List<ToolSpec> visibleTools,
        List<AgentMessage> fullHistory,
        @Nullable String currentQueryText,
        @Nullable String userCustomInstructions,
        @Nullable String dynamicContextNote,
        @Nullable String providerCachedContentRef
    ) {}
}
```
