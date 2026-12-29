# Agent 模块全量深度复审报告（YoAgent Harness × YoBot PA × `:lib_ai` × Device Nodes）

> **复审日期**：2026-12-29  
> **复审范围**：`:biz_agent` 全量内核与插件层（`runtime`/`core`/`turn`/`realtime`/`wakeup`/`perception`/`pipeline`/`cognition`/`background`/`storage`/`context`/`memory`/`skill`/`tool`/`security`/`mcp`/`workflow`/`model`/`android`/`agents`）、`:lib_ai` 协议层与门禁、`:lib_device_skill`、`:biz_ggec_{record,hs,wy}` 设备技能实现、`:app` 宿主集成（`provider/biz_agent`、`provider/biz_ggec_*`、`domain/ai`、`ui/ai`、`platform/ai/voice`）  
> **复审方法**：5 路并行逐行源码审计 + 12 大业界标杆架构深度对标（Anthropic Claude Code / Agent SDK、LangGraph / DeepAgents、OpenAI Agents SDK & Dots、Google ADK、Meta Muse、New Computer Dot、xAI Grok Voice / grok-build ACP、OpenClaw、Nous Research Hermes Agent、BasedHardware Omi、Letta / Zep Graphiti、LiveKit Agents v1 / Pipecat）  
> **配套目标架构蓝图**：[tmpdata/yoagent-architecture/README.md](../../../tmpdata/yoagent-architecture/README.md)（v4.0 纯净目标蓝图，不含复审内容）  
> **证据等级说明**：本文所有缺陷结论均绑定具体文件路径、符号名与行号（代码实证）；未接真机运行复现的 BLE/音频硬件行为标注为「代码级已读到」。

---

## 0. 执行摘要与 11 子系统健康度诊断矩阵

经过逐行源码交叉核验，当前 Agent 体系虽然已经搭出了较为完整的包分层框架与 9 项 `:biz_agent` 自动化门禁，但距离**稳定、统一、生产可用的 Personal Agent（PA）基座**仍有结构性差距。最核心的病根集中在四点：

1. **五组新旧引擎裂脑**：多套新引擎（`RunCoordinator`、`ToolEngineImpl`、`SkillEngineImpl`、`SuperstepWorkflowEngine`、`SleepTimeConsolidator`）已写入仓库甚至通过单测，但**生产主路径仍大量走旧引擎或被旁路**，造成治理能力名实不符。
2. **职责边界严重越界**：`AgentRuntimeCore`（1,748 行）包揽全引擎装配/审批级联/Workflow 同步适配；`RealtimeSessionBridge`（862 行）将私有状态机、模式降级策略、多设备仲裁与持久化写入泄漏到 `:app/provider/biz_agent`；内核 `AmbientCoreArbiter` 硬编码品牌与耳机业务词。
3. **高危并发、死锁与协议稳定性漏洞**：4 线程共享 `ioExecutor` 存在嵌套阻塞与 MCP 长连 GET SSE 占满导致的**全平台饥饿死锁**；同进程双 `AudioFocusRequest` 互抢自毁；打断竞态与 `GoAway` 状态卡死；Anthropic / OpenAI Responses / Chat / Gemini / Gemini Live 存在多处多轮工具调用必报 HTTP 400 或内存泄漏隐患。
4. **YoBot PA 定位不彻底**：文本对话硬编码走 `GeneralChatPlugin`（无硬件控制权限、缺全局开关护栏），语音走 `YoBotAgentPlugin`，跨通道上下文与记忆彻底断链；`memoryEnabled(false)` 锁死记忆；`:app` 未接通任何 HITL 审批、MCP、Skill、Memory 与 Activity View 入口。

| # | 子系统 | 关键位置 | 当前核心问题摘要 | 最高风险级 |
|---|---|---|---|---|
| 1 | **Execution Core** | `core/*`, `turn/*`, `runtime/*` | `RunCoordinator` 生产 0 调用；主路 `TurnRunner` 绕过预算/死循环/取消树/Failover；悬空 `tool_call_id`；`SubAgentRunner` HITL 必死锁；4 线程 `ioExecutor` 饥饿死锁 | **P0** |
| 2 | **Context Engine** | `internal/kernel/context/*` | `ConversationCompactor` 生产未接 `llmSummaryInvoker`；`CalibratedTokenMeter` 漏算工具 Schema 致系数漂移；黄区滑动窗口逐轮击穿 KV Cache | **P0** |
| 3 | **Memory Engine** | `internal/kernel/memory/*`, `storage/sqlite/*` | `ModelPoolEmbeddingAdapter.dimensions()==0` 死锁；`AsyncEmbeddingWorker` O(N²) 重入队风暴；SQLite `CONFLICT_REPLACE` 损坏 FTS5；Vault 单日 >200 条漏读且 WAL 为空桩；`MemoryCuratorPlugin` 无限重扫前 50 条 | **P0** |
| 4 | **Skill Engine** | `internal/kernel/skill/*`, `DefaultSkillRegistry` | `DeviceSkillRegistrar` 写入已架空的 `DefaultSkillRegistry`（死代码）；LLM 无法 `activate_skill` 激活设备技能；`assets/skills` 不存在；`allowed_modalities` 未执行 | **P0** |
| 5 | **Tool & Security** | `internal/kernel/tool/*`, `security/*` | `ExtensionApi`/`MemoryApi` 旁路 `ToolEngineImpl`；MCP 工具名双重前缀畸变；HITL 60s 超时致主循环永久挂死；护栏多处绕过与 Fail-Open；`SecretRedactor` 漏匹配 JSON 键值 | **P0** |
| 6 | **MCP Adapter** | `internal/kernel/mcp/*`, `StreamableHttpMcpTransport` | 长连 GET SSE 占满 4 线程 `ioExec` 死锁；锁外 `clearBridgedCapabilities()` TOCTOU 竞态；SSE EOF 拆毁全会话；Elicitation/Sampling 传 `null`、Prompt 未接 SkillEngine | **P0** |
| 7 | **Workflow Engine** | `internal/kernel/workflow/*` | 旧 `WorkflowRunner` 静默丢弃 `appendCoreBlock` 且破坏强类型；新 `SuperstepWorkflowEngine` 并行分叉 `interrupt()` 丢兄弟分支、`resume()` 无锁重入竞态、取消不走 Saga | **P0** |
| 8 | **Realtime & Wakeup** | `realtime/*`, `wakeup/*`, `perception/*`, `pipeline/*` | 绕过 5 大新引擎；打断后迟到帧倒灌且不取消在途工具；`GoAway` 卡死 `TurnEngine`；`AmbientCoreArbiter` 远端删除 NO-OP + 业务词硬编码；双音频焦点互抢 + `vadEmbedded()` 滥用；`PreRoll` 自清空 | **P0** |
| 9 | **Model Provider** | `LibAiModelGateway`, `:lib_ai` | Anthropic 丢 Thinking Signature 且未合并并行工具 `user` turn；OpenAI Chat 丢第 2+ 个 `ToolOutput`；Responses 错用 `prompt_cache_options`；DeepSeek/Qwen 剥离思考参数；Gemini 丢 `thoughtSignature` 且互斥字段共存；`GeminiLiveProtocol` 单例串台泄漏 | **P0** |
| 10 | **YoBot PA 层** | `agents/yobot/*`, `agents/chat/*`, `agents/memory_curator/*` | 文本与语音双 Agent 割裂；`HostPersonaOverride` 无条件污染文本与 JSON 工作流；缺少记忆工作台、双轨主动性、个人技能库、HITL/Activity View 等原生 PA 能力 | **P0** |
| 11 | **Host & DeviceSkill** | `provider/biz_agent/*`, `lib_device_skill/*`, `biz_ggec_*` | `RealtimeSessionBridge`（862 行）重度业务状态机与持久化泄漏；`DeviceSignalBridge` 高频狂刷 `session.update`；`lib_device_skill` 混杂 Skill 与 Tool 且缺超时/once-guard；`HsDeviceSkill` 可产出非法 `"enum":[]` | **P0** |

---

## 1. 业界标杆深度调研与三层职责黄金边界

### 1.1 十二大标杆项目架构精华与借鉴落点

| 标杆项目 / 文献 | 核心架构机制 | 对 YoAgent + YoBot 的直接借鉴落点 |
|---|---|---|
| **Anthropic Claude Code / Agent SDK / Long-Running Harness** | 前缀稳定 Prompt Caching（`Tools → Static System → Dynamic`）；Deferred Tool Loading（`defer_loading` 存根）；Tool Result Clearing 与 Microcompact；确定性 Hook 链（`PreToolUse`/`PostToolUse`/`Stop`）与权限评估链（`Hooks → Deny → Ask → Mode → Allow`）；Subagent 隔离上下文 | Context 三区冻结、锚定式缓存安全清理、全通道唯一 `ToolPort` + 确定性权限评估、子代理独立上下文与结果收敛 |
| **LangChain LangGraph / DeepAgents** | Pregel Superstep 状态图调度、Durable Checkpoint（同步/异步落盘）、一等 `interrupt()` / `Command(resume=...)` 幂等恢复、`PatchToolCallsMiddleware` 修补悬空工具调用、Virtual Filesystem (VFS) 大载荷卸载 | 统一 `SuperstepWorkflowEngine`、强类型保真检查点、并行分支中断状态保留、`ArtifactSpillStore` 与悬空 `tool_call_id` 原子保护 |
| **OpenAI Agents SDK & Dots** | `Agent` / `Runner` / `Handoffs` / 并行与阻塞式 `Guardrails` / `Tracing`；Dots 持续后台代理、**Read-Only 后台研究默认沙箱**、显式 Action Gates 与面向用户的 **Activity View** | 统一 `RunCoordinator` + 真实 Handoff；无人值守后台默认只读；Sentinel 审批闸门 + Activity View 活动时间线 |
| **Google ADK** | `InvocationContext` 贯穿调用树、`LiveRequestQueue` + `run_live()` 双向流、`EventActions` 不可变事件增量（`state_delta`/`artifact_delta`）、`SessionService` / `ArtifactService` / `MemoryService` 三分离 | 统一运行上下文与不可变事件流；严格隔离 UI Transcript / Model Working Context / Durable Memory |
| **Meta Muse (+ Charm / Ray-Ban)** | Per-user Secure VM、Host-side **Sentinel** 读写出口门禁（Surrogate Credential 凭证隔离）、跨会话记忆、主动任务推进、穿戴设备作为轻交互入口无缝衔接主脑 | 确定性 Sentinel 网关与敏感凭据隔离；穿戴终端只做低功耗感官与快交互入口 |
| **New Computer Dot** | **确定性结构化卡片 + 概率性 LLM**；Living Profile 持续演化个人画像；跨模态生活流（语音/照片/笔记）统一沉淀 | YoBot Living Profile 记忆工作台与结构化个人事实/偏好卡片 |
| **xAI Grok Voice API & `grok-build`** | Native S2S WebSocket + `conversation-item-truncate` 精确打断截断 + Session Resumption；`grok-build` 通过 **ACP（Agent Client Protocol）** JSON-RPC 2.0 解耦 Host UI 与 Agent Core，并物理隔离可见聊天/模型上下文/长期记忆存储 | 精确已播放时长 `truncateItem` + `turnEpoch` 防倒灌；预留 ACP 标准协议缝支持未来云端/桌面协同 |
| **OpenClaw** | Gateway 控制平面、**Session Lane Queue**（`Interrupt`/`Steer`/`Followup` 串行化并发策略）、Workspace Markdown 记忆（`SOUL.md`/`USER.md`/`MEMORY.md`）、**Heartbeat（`HEARTBEAT_OK` 静默脉冲）vs Cron（隔离定时任务）**、分布式 **Device Nodes（`role: node`, `node.invoke`）** | 单会话串行泳道仲裁；Markdown 纯文本记忆默认真源；双轨主动性引擎；多穿戴硬件抽象为热插拔 Device Node |
| **Nous Research Hermes Agent** | 闭环自演进学习（从成功多步轨迹蒸馏程序性 `SKILL.md`）、异步 **Dreaming** 整理、SQLite FTS5 + Embeddings + 分层记忆 | 明确区分事实记忆（Memory）与做法技能（Procedural `SKILL.md`），夜间 Sleep-Time 异步巩固提炼 |
| **BasedHardware Omi** | BLE 穿戴持续采集 → 端侧桥接 → Silero VAD 过滤静音 → 流式 STT → Second Brain 情景库 → 主动 Webhook / 原生 **MCP Server** | 穿戴环境流先过门控与静音过滤，再入异步情景沉淀与语义仲裁，仅高价值信号唤醒主助理 |
| **Letta (MemGPT) & Zep Graphiti** | OS 级 Core/Recall/Archival 分层记忆 + **Sleep-Time Compute** 异步巩固；**Bi-Temporal 双时态知识图谱**（`t_valid` / `t_invalidation`）非破坏性冲突消解 | 四层认知记忆金字塔；事实覆盖同步失效旧事实与旧图谱边，支持历史时间点回溯 |
| **LiveKit Agents v1 & Pipecat** | 双分支声学+语义 Turn Detection、抢先生成（Preemptive Generation）、Backchannel 感知打断；**`SystemFrame`/`ControlFrame`/`DataFrame` 类型化帧管道**与正交音频门控（`UserMuteStartedFrame`） | 快媒体面与慢认知面物理隔离；毫秒级越队清空下行音频帧队列与正交 `AudioGateState` |

### 1.2 三层职责黄金边界矩阵

> **黄金判定准则**：把「YoBot 个人助理」替换成「车载助手」或「工业巡检 Agent」后，无需改一行代码就能复用的归 **Agent Harness**；定义了「你是谁、如何理解用户生活、何时主动关怀、如何沉淀个人经验」的归 **Personal Agent (PA)**；强耦合 Android SDK / BLE 协议 / 音频硬件 / 手机 UI 的归 **Host / Wearable Edge Layer**。

| 维度 | L1 Agent Harness（`:biz_agent` 通用底座，纯 Java 21） | L2 Personal Agent（`YoBot` 本体，`agent.yobot`） | L3 Host / Wearable Edge Layer（`:app` + Device Nodes） |
|---|---|---|---|
| **核心定位** | 领域无关的运行时内核 | 面向个人的唯一 PA 认知与代理本体 | 感官、四肢、实时通道与 UI 交互宿体 |
| **执行与调度** | `RunCoordinator`、`ReasoningLoop`、`SessionLaneQueue`、`SuperstepWorkflowEngine`、隔离线程池、`CancellationScope` | 跨通道意图路由（快聊/深思/后台研究）、子代理分工、个人目标与任务收敛 | 音频采集/回放、BLE 链路、断网监听、Android 前台保活、UI 渲染 |
| **上下文与缓存** | 三区 `PromptBlock`、Cache 断点规划、`CalibratedTokenMeter`、工具清理、增量压缩、`ArtifactSpillStore` | `SOUL`/`USER`/`ACTIVE_CONTEXT` 内容策略、分通道表达风格、个人记忆切片偏好 | 原始音频/视频帧预处理、图像分辨率初筛、静音过滤 |
| **记忆与存储** | `MemoryService`、`BiTemporalConflictResolver`、`AsyncEmbeddingWorker`、`SleepTimeConsolidator`、`MemoryStorageBackend` SPI（Markdown / SQLite 双后端） | 生活记忆本体、Living Profile 字段语义、个人遗忘与隐私分级规则 | 原始音频/环境流本地缓冲、设备端侧脱敏、存储目录与备份管理 |
| **工具/技能/协议** | `ToolPort` 治理中枢、`SkillEngineImpl`、`ToolNamespaceResolver`、`McpClientManager`、ACP 协议缝 | 个人能力编排、夜间技能提炼规则、个人领域 `SKILL.md` | 热插拔 Device Node（`lib_device_skill` → Tool + 动态 SkillSource）、手机系统能力适配器 |
| **安全与审批** | 确定性 Sentinel 评估链、`GuardrailChain`、`SecretRedactor`、`HitlPolicyEngine` 票据状态机 | 个人信任策略（后台只读、外发/涉财/改设置确认等级） | 手机确认弹窗、指纹/生物认证、耳机物理按键确认 |
| **主动性与后台** | 通用 `HeartbeatScheduler` 与 `CronScheduler`、`ProactivityEngine` 仲裁原语 | 晨报/会议提醒/环境异常关怀策略与免打扰偏好 | `ForegroundService` / `WorkManager`、通知通道投递、低功耗唤醒 |

### 1.3 十大不可妥协架构不变量

1. **Single-Lane Serialization**：同一逻辑会话任意时刻最多一个活跃状态写者，新输入经 `INTERRUPT` / `STEER` / `FOLLOWUP` 显式队列仲裁。
2. **Partitioned Stores**：`Visible Chat Transcript` ≠ `Model Working Context` ≠ `Durable Memory / Skill Store` 三区物理隔离。
3. **Static-First Prompt Prefix Stability**：`Zone A` 绝对冻结，严禁混入时间戳、随机 ID 或动态增删工具；工具清理与压缩锚定断点，禁止逐轮滑动篡改前缀。
4. **Sentinel Egress Gate & Read-Only Background**：权限裁决在 LLM 外部由确定性代码执行；无人值守后台默认只读；高危写操作必走 `interrupt()` 审批；凭证永不进 LLM 上下文。
5. **Durable Supersteps & Idempotency**：Turn/Superstep 边界强类型落盘；可重放副作用工具强制幂等键；历史中绝不允许出现悬空 `tool_call_id`。
6. **Fast Media Plane vs Slow Cognitive Plane**：音频流、VAD、Barge-In 与帧清空在毫秒级独立运行，绝不被慢工具、记忆反思或网络抖动阻塞。
7. **Sleep-Time Asynchronous Consolidation**：记忆抽取、双时态消解、向量构建与技能提炼全部异步离线推进，零阻塞前台对话。
8. **Subagent Isolation & Artifact Offloading**：高噪音探索、长日志、Cron 汇总在隔离上下文执行；大载荷落盘 `ArtifactSpillStore`，主循环仅保留引用与摘要。
9. **Protocolized Host / Device Node Boundary**：Harness 零硬件与品牌词；外设以标准 Device Node 联邦接入，预留 ACP 契约支持端云/桌面协同。
10. **Silent-by-Default Proactivity & Inspectable Agency**：无高价值信号输出 `HEARTBEAT_OK` 静默丢弃；所有工具调用、记忆写入与主动行为均可追溯、可撤销、可遗忘。

---

## 2. 五组新旧引擎裂脑全景诊断

```mermaid
flowchart LR
    subgraph CALLERS["生产调用入口"]
        ChatUI["TextChatBridge\n(GeneralChatPlugin)"]
        VoiceUI["RealtimeSessionBridge\n(YoBotAgentPlugin)"]
        DevBridge["DeviceSkillRegistrar"]
        Routine["BackgroundLoopRunner\n(30m Memory Routine)"]
        Unused["YoAgentPlatform.runs()\n(生产 0 调用)"]
    end

    subgraph SPLIT["现状裂脑：新旧双轨并行且互不通气"]
        direction TB
        S1_Old["旧 TurnRunner + TurnExecutionLoop"]
        S1_New["新 RunCoordinator + ReasoningLoop (休眠)"]

        S2_Old["旧 ToolDispatcher + 直连 ToolRegistry"]
        S2_New["新 ToolEngineImpl (被 Realtime/Extension/Memory 旁路)"]

        S3_Old["旧 DefaultSkillRegistry (ContextAssembler 死分支)"]
        S3_New["新 SkillEngineImpl (assets/skills 不存在)"]

        S4_Old["旧 WorkflowRunner (丢 appendCoreBlock / 破强类型)"]
        S4_New["新 SuperstepWorkflowEngine (并行 interrupt 丢分支)"]

        S5_Old["MemoryCuratorPlugin 无参规则抽取 (不推水位线)"]
        S5_New["SleepTimeConsolidator (LLM=null, 调度 0 调用)"]
    end

    ChatUI --> S1_Old
    ChatUI --> S2_New
    Unused -.无人调用.-> S1_New
    VoiceUI --> S2_Old
    DevBridge --> S2_Old
    DevBridge --> S3_Old
    Routine --> S4_Old
    S4_Old --> S5_Old
    S5_New -.无人触发.-> S5_Old
```

1. **执行引擎裂脑（`RunCoordinator` vs `TurnRunner`）**：
   - `AgentRuntimeCore.buildConversationApi()`（`AgentRuntimeCore.java:819-968`）100% 路由至旧 `TurnRunner` + `TurnExecutionLoop`。
   - `AgentRuntimeCore.runs()`（`AgentRuntimeCore.java:699, 759`）与 `YoAgentPlatform.runs()`（`YoAgentPlatform.java:149-150`）暴露 `RunCoordinator`，但全仓 `biz_agent/src/main` 与 `app/src/main` **生产调用次数为 0**。
   - 结果：生产主对话完全绕过 `BudgetGovernor`（无墙钟/Token/总工具次数上限）、`LoopDetector`、`HandoffRouter`、`CancellationScope` 取消树、`SubAgentRunner` 与首字前 Failover。
2. **工具引擎裂脑（`ToolEngineImpl` vs `ToolDispatcher` + 直连 `ToolRegistry`）**：
   - `RealtimeRunner` / `RealtimeInboundRouter`（`AgentRuntimeCore.java:525, 532`、`RealtimeInboundRouter.java:631, 663`）仍直连旧 `ToolRegistry` + `ToolDispatcher`，缺失 JSON Schema 校验、熔断器、限流器、因果读写屏障、零信任提权、审批超时、输出护栏、产物 Spill、取消传播、生命周期事件等全部 **10 项治理能力**。
   - `AgentRuntimeCore.buildExtensionApi()`（`AgentRuntimeCore.java:1137-1155`）、`MemoryApi.setEnabled()`（`AgentRuntimeCore.java:1262, 1275`）与 `YoAgentPlatform.java:351-353` 均直写 `toolRegistry`，全面旁路 `toolEngine.registerSourceTools(...)` 与 `ToolNamespaceResolver`，且不触发 `toolEngine.onToolCatalogChanged(syncSkillTools)`。
3. **技能引擎裂脑（`SkillEngineImpl` vs `DefaultSkillRegistry`）**：
   - `DeviceSkillRegistrar.java:76-82` 调用 `extensions.registerSkill(...)`，写入旧 `DefaultSkillRegistry`（`AgentRuntimeCore.java:1160`）。
   - `ContextAssembler.java:291-297`（新入口）写成 `if (skillPort != null) { ... } else if (legacySkillRegistry != null) { ... }`；因 `skillPort` 恒非空，`legacySkillRegistry` 为 **100% 死代码**。
   - `ContextAssembler.java:562-570`（旧入口，服务 Realtime）配合 `PromptComposer.resolveSkillCatalog()`（`PromptComposer.java:562-586`）互斥早返回，一旦 `SkillEngineImpl` 有任一技能即静默丢弃全部设备技能。
   - `SkillActivationTools.java:69-125` 仅绑定 `SkillPort`，LLM 调用 `activate_skill` 激活设备技能必报 `SKILL_NOT_FOUND`；且仓库中 `assets/skills` 目录本身不存在。
4. **工作流引擎裂脑（`SuperstepWorkflowEngine` vs `WorkflowRunner`）**：
   - `BackgroundLoopRunner.onRoutineTriggered`（`AgentRuntimeCore.java:413-417, 453-456`）与 `WorkflowApi.launch/resume`（`AgentRuntimeCore.java:984-1006`）仍绑定旧 `WorkflowRunner` + `FileCheckpointStore`。
   - `MemoryCuratorPlugin.java:113-139` 仅实现旧 `WorkflowGraph`，未迁移至 `WorkflowDefinition`；且 `WorkflowRunner.java:151-183` 的匿名 `MemoryApi` 未覆写 `appendCoreBlock`（`MemoryApi.java:50` 默认空方法），导致 `SyncCoreBlocksNode`（`MemoryCuratorPlugin.java:274`）写入 `USER` / `ACTIVE_CONTEXT` **全部静默丢失**；`stringifyState()`（`WorkflowRunner.java:125, 226-233`）将 `List<MemoryFact>` 强转为字符串，断点恢复必损坏强类型。
5. **记忆巩固裂脑（`SleepTimeConsolidator` vs `MemoryCuratorPlugin` 无参规则抽取）**：
   - `AgentRuntimeCore.java:391-402` 构造 `SleepTimeConsolidator` 时第 4 参 `ConsolidationLlmInvoker` 硬编码为 `null`；`scheduleIfEligible()`（`SleepTimeConsolidator.java:197-205`）全仓 **0 调用方**。
   - `AgentPlatformProviders.java:89, 93` 以无参 `new MemoryCuratorPlugin()` 注册，每 30 分钟运行 `ExtractEpisodesNode`（`MemoryCuratorPlugin.java:190-270`），调用 `listUnconsolidatedEpisodes(50)` 却从不推进水位线，导致**无限重扫同一批前 50 条情景**（不断抬高置信度至 0.99），第 51 条之后永不巩固。

---

## 3. 全模块逐行源码缺陷台账（P0 / P1 / P2）

### 3.1 执行调度、核心编排与并发竞态

| 级别 | 位置 | 缺陷描述与直接后果 |
|---|---|---|
| **P0** | `YoAgentPlatform.java:293-297, 328, 330, 385`<br>`ReasoningLoop.java:1058`<br>`DualBrainCoordinator.java:205`<br>`RealtimeRunner.java:654`<br>`AgentRuntimeCore.java:1609, 1638, 1659`<br>`StreamableHttpMcpTransport.java:162-164, 358-360` | **4 线程共享 `ioExecutor` 嵌套阻塞 + 长连 SSE 占满死锁**：同一 `Executors.newFixedThreadPool(4)` 被 `LibAiClientPool`、`LibAiModelGateway`、`ToolEngineImpl`、`RunCoordinator`、`SubAgentRunner`、`DualBrainCoordinator`、`Workflow` 与 `StreamableHttpMcpTransport`（`readTimeout=0` 永久占用 1 线程/Server）共用。发生嵌套 `future.get()`/`latch.await()` 或连接 4 个 MCP Server 时，触发确定性**全平台线程池饥饿死锁**。 |
| **P0** | `RealtimeSessionState.java:36`<br>`RealtimeRunner.java:196-219`<br>`AgentRuntimeCore.java:563-574` | **`RealtimeSessionState` 跨线程非 `volatile` 数据竞争**：字段无同步仅靠注释假设单线程，但 `WakeupEngine.Actions` 在音频采集线程/BLE 线程直读 `isRunning()`/`isPaused()`/`isTurnInFlight()`/`activeSessionId()`，存在 JMM 可见性与撕裂读风险。 |
| **P0** | `TurnExecutionLoop.java:146-153, 155-177, 427, 468-473`<br>`TurnHistoryReducer.java:43-58, 105-128` | **`TurnExecutionLoop` 悬空 `tool_call_id` 必触发 HTTP 400**：① 工具执行前即落盘 `COMPLETE` 态 `assistant(tool_calls)`，`cancel()` 不回滚也不补 `tool_result(cancelled)`，且不调 `toolPort.cancelPendingForSession(sessionId)` 泄漏票据；② `resolveApproval()` 审批完成后直接结束工具轮，**丢弃写屏障/HITL 之后的 `remainingCalls`**；③ 达到 `maxToolRoundsPerTurn` 静默丢弃工具调用；④ `deleteMessage()` 单独删除 `ROLE.TOOL` 不清理前驱 `ToolInvocation`。 |
| **P0** | `SubAgentRunner.java:106, 132-147`<br>`BudgetGovernor.java:183`<br>`AgentRuntimeCore.java:1029-1042` | **`SubAgentRunner` HITL 审批必死锁 + 无预算裁剪/递归上限**：子代理新建局部 `new ReasoningLoop.ApprovalBridge(toolPort)` 未注册至 `RunCoordinator` 或 `AgentRuntimeCore`，触发审批后 `ticketFutures` 永不完成直至超时；`BudgetGovernor.deriveChildBudget()` 全仓 0 调用；子代理可无限递归派发；`SubAgentToolFactory.java:32` 无生产接线。 |
| **P1** | `WorkingBeliefState.java:105, 120, 142, 154, 206-212`<br>`MediaPerceptionHub.java:202-218`<br>`WakeupEngine.java:153, 245`<br>`BackgroundLoopRunner.java:116-120`<br>`FileSessionStore.java:78-89, 245-248, 319-335`<br>`AtomicFileCodec.java:24-36` | **锁内同步 `fsync()` / DB I/O 与持久化缺陷**：`WorkingBeliefState` 每次变更都在 `synchronized` 内执行 `fsync()`，且被 `MediaPerceptionHub` 锁内回调于单线程 `actorExecutor`；`WakeupEngine` 锁内写 SQLite 记忆并跑 ML 检测；`BackgroundLoopRunner` 在单线程 `timerExecutor` 直接执行 Routine（阻塞全平台 Watchdog/重连/180ms 排空轮询）；`FileSessionStore` 双 `fsync()` 跑在 `actorExecutor`，且 `encodeMessage` 写 `image_meta` 而 `decodeMessage` **漏掉该分支导致图片重载静默丢失**；`AtomicFileCodec` 失败未清理 `.tmp.*`。 |
| **P1** | `AgentRuntimeCore.java:123, 170, 186-306, 361, 395-404, 436-450, 771-784, 862-901, 1455-1470` | **`AgentRuntimeCore`（1,748 行）上帝类与协调缺陷**：① 40+ 字段、3 个 20+ 参数构造器、包揽 18 组件装配与 10 个 API 匿名门面；② `buildConversationApi` 忽略 `sessionId` 参数；③ `coreEscalator` 假异步立即返回 `taskId` 字符串；④ `instanceof DefaultMemoryService` 打破端口抽象；⑤ `openRealtimeInternal` 漏处理 `ChannelArbiter.Decision.PreemptAndSuspend`；⑥ `shutdown()` 未关闭 `toolEngine`/`mediaPerceptionHub`。 |
| **P1** | `DualBrainCoordinator.java:100-112, 147, 172, 205`<br>`WorkingBeliefState.java:140`<br>`RunCoordinator.java:214-224`<br>`ReasoningLoop.java:570, 629-640`<br>`FileSessionStore.java` | **双写污染、泄漏与逻辑缺口**：`DualBrainCoordinator`（`s2_*`）与 `BackgroundLoopRunner`（`bg_*`）向 `WorkingBeliefState` 重复双写同一任务与洞见；`consumeInsight()` 零调用；`DualBrainCoordinator` 硬编码 `enableReasoning=false`、无工具/护栏、超时未取消 `AgentSubscription`；`AgentRuntimeCore.java:402-404` 裸拼接 `ProactiveEvent` JSON 未转义；`onProactiveEventAllowed` 无法触达文本会话；`RunCoordinator.recentRuns` 淘汰仍在运行的长任务后永久泄漏；`ReasoningLoop` Handoff 后错标 `tool_result` 的 `activeAgentId`；`TurnRunner` 与 `RunCoordinator` 并发写 `FileSessionStore` 无乐观锁。 |

### 3.2 Realtime / Media / Wakeup 层

| 级别 | 位置 | 缺陷描述与直接后果 |
|---|---|---|
| **P0** | `RealtimeRunner.java:1264-1266`<br>`RealtimeInboundRouter.java:460-492, 508, 548-553, 603` | **打断后迟到音频/字幕帧倒灌 & 工具回调污染新回合**：`interruptPlaybackAndModel()` 将 `activeResponseId` 置 `null`，导致 `isStaleResponseFrame()` 对在途剩余帧全部返回 `false`，重新写入 `audioSink` 并把 `turnEngine` 拉回 `SPEAKING`；且不取消在途 `toolDispatcher` 任务、不递增 `gen`，旧工具回写冲撞新回合。 |
| **P0** | `RealtimeRunner.java:669-682`<br>`RealtimeInboundRouter.java:231`<br>`BaseRealtimeProtocol.java:187`<br>`GeminiLiveProtocol.java:115, 156-165, 343` | **`GoAway` 强杀导致 `TurnEngine` 永久卡死 & 续传覆盖不全**：`onGoAwayReceived()` 忽略 `timeLeftMs` 中途强杀且未重置 `turnEngine`，新连接 `onOpened` 时因 `isResponseActive()==true` 跳过重置，**永久卡死在 `SPEAKING`/`THINKING`**；仅 `GeminiLiveProtocol` 支持 `resumptionHandle`/`GoAway`；`muteInput(true)` 在 `BaseRealtimeProtocol` 与 `GeminiLiveProtocol` 均为 NO-OP。 |
| **P0** | `AmbientCoreArbiter.java:58-75, 168-221, 264-265`<br>`RealtimeRunner.java:778-780, 813-820, 874-895`<br>`GeminiLiveProtocol.java:342`<br>`OpenAiLiveProtocol.java:172` | **`AmbientCoreArbiter` 多重严重缺陷**：① 依赖 `deleteConversationItem` 清理环境语音，但在 `GeminiLiveProtocol` 与 `OpenAiLiveProtocol` 上直接返回 `null`（静默 NO-OP，污染远端上下文）；② 在通用内核硬编码品牌与耳机词（`"ggec"`/`"小g"`/`"小鸡"`/`"打开ldac"`/`"打开霍尔"`）；③ Stage B 无超时保护；④ 新转写到达立即取消前序仲裁（旁人噪声误杀用户求助）；⑤ `!supportsManualTurnControl()` 通道 Promote 时重复 `sendText` 注入已有语音。 |
| **P0** | `AndroidAudioFocusGuard.java:27-48`<br>`AndroidAudioRouter.java:328-341, 429`<br>`AgentMediaBridge.java:53, 92, 122-127`<br>`RealtimeRunner.java:261-262, 409-420`<br>`YoBotRealtimeBehaviorHook.java:39-43` | **同进程双 `AudioFocusRequest` 互抢自毁 + `vadEmbedded()` 语义滥用**：`AndroidAudioFocusGuard`（`USAGE_ASSISTANT`）与 `AndroidAudioRouter`（`USAGE_VOICE_COMMUNICATION`）互相抢焦点，轻则触发 `DUCKED` 音量压至 25%，重则触发 `AudioFocusChanged(false)` 停采音并清播报；`AgentMediaBridge` 把手机麦与吊坠的 `vadEmbedded` 全设为 `true`，导致① `YoBotRealtimeBehaviorHook` 本地能量门控彻底失效、② 纯 BLE 吊坠误申 `FOREGROUND_SERVICE_TYPE_MICROPHONE`、③ 焦点抖动误暂停外设流。 |
| **P1** | `WakeupEngine.java:101, 268-288`<br>`PreRollAudioRingBuffer.java:36-41`<br>`AudioUplinkPipeline.java:62, 65-72, 93, 117`<br>`EnergySpeechGate.java:72-84`<br>`PcmResampler.java:20-23`<br>`RealtimeRunner.java:480-492, 631-658, 946-953, 1129-1138, 1292-1305`<br>`AdaptiveCadenceMediaProcessor.java:81-94` | **媒体与唤醒边界缺陷**：① `PreRollAudioRingBuffer` 每帧 `drainAll()` 后整块 `offer` 回去，超 `maxBytes` 直接清空整个历史；② `Verdict.Accept` 到 `actorExecutor` 建连前存在 10–20ms 双触发竞态；③ `EnergySpeechGate` bypass 刷出逻辑为死代码，丢按住前首字；④ `PcmLevelMeter` 跨线程无锁共享非 volatile 字段；⑤ `PcmResampler` 无抗混叠滤波且按帧边界缩放产生爆音；⑥ `SendContent` 在 Pause 休眠重连期静默丢消息；⑦ `failSession` 未释放 `keepAlivePort`/音频/媒体源；⑧ `onPerceivedMediaFrame` 无视门控强发静音帧；⑨ `asyncBackground` 工具连 `ToolDispatcher` 也绕过；⑩ `onBackpressureReleased` 滞留末帧可能永久丢失；⑪ `ProactivityEngine` 冻结构造期时区且 `urgentBypass` 穿透 `isPaused()`。 |

### 3.3 Context / Skill / Tool / Security / Workflow 层

| 级别 | 位置 | 缺陷描述与直接后果 |
|---|---|---|
| **P0** | `AgentRuntimeCore.java:407-416`<br>`ConversationCompactor.java:198, 370`<br>`ContextAssembler.java:337-339, 365-374, 413, 424, 492, 567, 861-871`<br>`ToolResultCleaner.java:138`<br>`PromptComposer.java:536-547` | **Context Engine 未闭环与缓存击穿**：① 未调用 `.llmSummaryInvoker(...)`，橙区永远退化启发式；② 漏算 `visibleTools` JSON Schema token 导致 `CalibratedTokenMeter` 系数拉偏至 2.0，且 `TokenCounterPort` 死代码、Realtime 丢弃 `usage`；③ `ToolResultCleaner` 黄区滑动窗口原地篡改不写回，每轮击穿消息前缀 KV Cache；④ `userCustomInstructions` 被错塞入 Zone C；⑤ Zone A 重复渲染工具文本与原生 `tools` 双份计费；⑥ `forkForSubAgent` 传空能力集；⑦ Gemini `cachedContents` 键格式不匹配；⑧ 橙区 `totalGroups <= 1` 死角与红/黄区状态报告失真。 |
| **P0** | `McpToolBridge.java:76, 80`<br>`YoAgentPlatform.java:378`<br>`ToolNamespaceResolver.java:142-151` | **MCP 工具名双重前缀畸变**：`McpToolBridge` 先改名为 `mcp__<serverId>__<tool>` 并传 `ownerId="mcp:<serverId>"`，`ToolNamespaceResolver` 再清洗出前缀 `mcp__mcp_<serverId>__` 不匹配后重复拼接为 **`mcp__mcp_<serverId>__mcp__<serverId>__<tool>`**。 |
| **P0** | `ToolEngineImpl.java:532, 539`<br>`HitlPolicyEngine.java:318-330`<br>`TurnExecutionLoop.java:481-486` | **HITL 批次超时致永久挂死 & 无宿主 UI**：批次模式 `singleCallback` 为 `null`，60s 到期移除票据后不通知 `TurnExecutionLoop.suspendedTurn` 也不完成 `ReasoningLoop.ApprovalBridge.pendingFutures`；且 `:app` 全仓零接通 `pendingApprovals`/`resolveToolApproval`。 |
| **P0** | `SuperstepWorkflowEngine.java:191-237, 758-763, 884-890, 932` | **`SuperstepWorkflowEngine` 并行中断丢分支 & 并发重入竞态**：并行扇出中一分支触发 `interrupt()` 会丢弃已成功兄弟分支的 `succeededPatches` 与补偿记录，仅存 `Set.of(interruptedNodeId)`，`resume()` 后直跳 `joinNodeId` 永久跳过其余分支；`resume()` 无按 `runId` 锁且未原子切换状态，并发调用会拉起双执行流。 |
| **P1** | `ReasoningLoop.java:232-240`<br>`GeneralChatPlugin.java:58`<br>`TurnRunner.java:236-248, 267-315`<br>`GuardrailChain.java:97-101`<br>`ToolEngineImpl.java:702-706, 748-771, 977-985` | **护栏绕过与治理缺口**：`ReasoningLoop` `Phase.INPUT` 硬编码 `globalEnabled=true/networkAvailable=true`；`GeneralChatPlugin` 漏声明 `guardrail.global_enable`；`TurnRunner` 仅 `submitUserMessage` 走输入护栏且忽略 `sanitizedText`；`GuardrailChain` 对未知 ID Fail-Open；`ToolEngineImpl` `rebuildOutcome` 丢弃脱敏/Spill 变更；`WorkflowApi.resolveToolApproval` 无法表达 `ALLOW_SESSION`/`DENY_ALWAYS`。 |
| **P1** | `SecretRedactor.java:11, 15`<br>`CoreTextRedactor.java:13-17`<br>`FileArtifactSpillStore.java:30, 36`<br>`ReadArtifactToolFactory.java:74` | **脱敏漏网与产物越权**：密钥正则缺下划线 `_` 且无法匹配标准 JSON `"api_key": "..."`；`CoreTextRedactor` 漏 `AIza` 规则；`FileArtifactSpillStore` 双层 `artifacts/artifacts/` 且无磁盘配额/TTL；`ReadArtifactToolFactory` 未校验 `context.sessionId()` 存在跨会话读取越权。 |
| **P1** | `SuperstepWorkflowEngine.java:113, 424, 706, 945-966, 1007, 1192-1215`<br>`RetryAndSagaController.java:216`<br>`TypedJsonCheckpointCodec.java:543`<br>`AgentRuntimeCore.java:1063, 1588-1701` | **Workflow 稳定性与类型保真缺陷**：取消路径不执行 Saga 补偿；部分补偿失败仍清空 `compensationStack`；补偿器无超时保护；`ResumeSlot` 单值导致同节点多次 `interrupt()` 死循环；`nodeStates` 锁外序列化存在 `CME`；`activeRuns` 永不清理；`cancelGraph` 不清 `workflowPendingApprovals`；`Integer` 经 codec 退化为 `Long`；`invokeWorkflowModel` 丢弃取消句柄、`invokeWorkflowTool` 硬编码 `() -> false` 且遇 HITL 必超时。 |
| **P2** | `SkillEngineImpl.java:320-335, 367`<br>`SkillSchemaValidator.java:108-121`<br>`LocalDirectorySkillSource.java:111, 126, 183, 231`<br>`JsonSchemaValidator.java:216, 319, 399, 467-516` | **Skill 与 Schema 边角缺陷**：`listAvailableForAgent` 忽略 `agentId` 按子集过滤，而 `activate` 按全局工具集校验不一致；`allowed_modalities` 未执行；`LocalDirectorySkillSource` 符号链接检查方式不统一；`JsonSchemaValidator` 放行非标准 JSON、未知 `type` 默认放行、正则无 ReDoS 保护且缺组合关键字。 |

### 3.4 Memory / MCP / Model Provider（`:biz_agent` + `:lib_ai`）层

| 级别 | 位置 | 缺陷描述与直接后果 |
|---|---|---|
| **P0** | `ModelPoolEmbeddingAdapter.java:47, 91-94, 116, 126-128`<br>`AsyncEmbeddingWorker.java:127-157, 168-215, 397`<br>`AppModelPoolAdapter.java:60-143` | **Embedding 鸡生蛋死锁 + O(N²) 入队风暴**：`lastDimensions` 初值 0，所有调用方在调 `embedBatch()` 前却检查 `dimensions() > 0`，100% 不可达；且 `AppModelPoolAdapter` 未输出任何 `EMBEDDING` 模型或 `DEFAULT_EMBEDDING` 槽位；模型切换残留旧维度；`enqueueFact/Episode` 每次全表扫 `listAllFacts` 并重复入队全部未完成项。 |
| **P0** | `SqliteHybridMemoryEngine.java:205, 356-408, 438-473, 642-676`<br>`DocumentVaultMemoryEngine.java:258, 268-328, 398-413, 439-446, 612-618, 885-907` | **双记忆后端严重数据与性能缺陷**：SQLite 使用 `CONFLICT_REPLACE` 搭配 `TEXT PRIMARY KEY` 且未开 `recursive_triggers`，绕过 DELETE 触发器导致 **FTS5 索引永久损坏**，且缺三元组索引/中文分词/操作符转义；Vault `listUnconsolidatedEpisodes` 单日 >200 条按正序截断漏掉新情景、**WAL 恢复为空桩**、每次单条向量写回全量序列化重写整个 `vectors.json`、删事实不清 `BacklinkGraph`、访问刷新不落盘。 |
| **P0** | `McpServerSessionFsm.java:518-524, 1120-1127, 1160-1166`<br>`McpClientManager.java:119-145` | **MCP 代际竞态清空新会话工具**：三个失败/重连方法在进入 `synchronized(stateLock)` 与校验 `isCurrentGeneration(gen)` 前先调用 `clearBridgedCapabilities()`，旧回调会清空新连接已注册的全部工具/资源/提示词；`addServer` 覆盖同 `serverId` 时同理。 |
| **P0** | `LibAiModelGateway.java:491-493, 538-549, 582-599, 1261-1277, 1344-1379, 1434-1440`<br>`ResponsesCodec.java:147, 332-347`<br>`MessagesCodec.java:212-240` | **多厂商主协议高危 400 违规**：① Anthropic 丢弃 `thinking`/`redacted_thinking` 及 `signature`、未合并并行工具相邻 `role="user"` turn、`tool_result` 缺 `is_error`、未计 `systemBlocks` 已用断点（可能超过 4 断点上限）；② OpenAI Chat 单条 `TOOL` 消息仅保留首个 `ToolOutput`；③ OpenAI Responses 错传 `"prompt_cache_options"`（官方为顶层 `"prompt_cache_key"`），且漏提取 `reasoning_tokens` 与 `refusal`。 |
| **P0** | `GeminiLiveProtocol.java:40-43, 132-265, 317-335` | **`GeminiLiveProtocol` 单例串台泄漏与协议缺失**：`INSTANCE` 静态单例持有无清理 `ConcurrentHashMap toolCallNames`（泄漏+并发串台）；`inputTranscription` 缺 `finished` 字段时默认 `true` 把增量分片全当定稿；从未发射 `ResponseCreated`；手动 VAD 缺 `activityStart`；未处理 `toolCallCancellation`。 |
| **P1** | `LibAiModelGateway.java:303-318, 345-372, 709-711, 795-805, 1030-1044, 1792-1840`<br>`DeepSeekChatPolicy.java:93`, `QwenChatPolicy.java:56`<br>`ChatCodec.java:152-182`, `TokenCodec.java:43-62` | **Gemini / DeepSeek / Qwen / 图片压缩缺陷**：Gemini 丢弃 `thoughtSignature`、同时写 `thinkingLevel` 与 `thinkingBudget`（互斥 400）、带 `cachedContent` 时仍传 `systemInstruction`/`tools`（互斥 400）；DeepSeek/Qwen 剥离 `reasoning_effort` 且缺 `reasoning_content` 回传；OpenAI `countTokens` 丢弃 `tools`/`system`；`sendImage` 同步压缩阻塞调用线程且兜底未校验预算上限。 |
| **P1** | `BiTemporalConflictResolver.java:290-303`<br>`MemoryMigrator.java:66-70`<br>`StreamableHttpMcpTransport.java:280, 381, 397-402, 419, 612`<br>`YoAgentPlatform.java:385, 392-393`<br>`McpPromptBridge.java:103-119`<br>`ModelRouter.java:94-150, 256-267`<br>`TurnExecutionLoop.java:407-423` | **其余重要缺口**：事实冲突失效旧事实时未同步失效旧 `KnowledgeRelation` 图谱边；`MemoryMigrator` 截断 5000 条且丢失 `consolidated` 标记；`AsyncEmbeddingWorker.episodeVectors` 只写不读无上限泄漏；MCP SSE EOF 误拆全会话、丢弃 `WWW-Authenticate`、`McpElicitationBridge`/`McpSamplingBridge` 传 `null`、`McpPromptBridge` 零接线、`Rfc6570UriTemplateMatcher` 不支持 Level 3/4；`TurnExecutionLoop` 429 无 Failover、`ModelRouter.resolveCandidates()` 全冷却时返回空列表不兜底、`RealtimeInboundRouter`/`DualBrainCoordinator`/`ModelPoolEmbeddingAdapter` 429 误记 5xx 熔断。 |
| **P2** | `lib_ai/build.gradle:43-59, 179, 204`<br>`RealtimeWebSocketLink.java:653-656` | `lib_ai` 门禁实测零业务词泄漏（良好），但 `checkLibAiPublicBoundary` 的 `publicRoots` 漏检 `retrieval/` 与 `media/`，且 Groovy `eachLine` 行号多加 1；WebSocket 握手 429 丢失 `Retry-After`。 |

### 3.5 YoBot PA / `:app` 宿主集成 / `lib_device_skill` 层

| 级别 | 位置 | 缺陷描述与直接后果 |
|---|---|---|
| **P0** | `TextChatBridge.java:63, 65, 75, 117, 123, 134, 140`<br>`RealtimeSessionBridge.java:244, 536, 580, 683, 736`<br>`YoBotAgentPlugin.java:53-54, 98-103`<br>`GeneralChatPlugin.java:36-37, 51-58`<br>`AgentPlatformProviders.java:53-59, 89-95`<br>`AppModelPoolAdapter.java:217-219` | **YoBot 身份与记忆彻底割裂**：文本硬编码走 `GeneralChatPlugin`（排除了 `ENDPOINT_CONTROL`、不订阅设备技能资源、缺 `guardrail.global_enable`），语音走 `YoBotAgentPlugin`；双处硬编码 `memoryEnabled(false)`；`HostPersonaOverride` 是全局单例，无条件向 `GeneralChatPlugin` 与 JSON 输出的 `MemoryCuratorPlugin` 追加 1–3 句口语语音指令且与 `YoBotPromptPolicy` 重复。 |
| **P0** | `AgentPlatformProviders.java:142-151`<br>`DeviceSkillRegistrar.java:76-91, 99-109` | **设备事件风暴与工具泄漏**：`deviceSignalBridge` 兜底分支导致每次 VAD/环境流事件都反复执行 `unregister → registerSkill → registerTools`，高频向活 WebSocket 发送 `session.update`；`clearAll()` 漏删 `deviceSkill()==null` 兜底工具。 |
| **P1** | `RealtimeSessionBridge.java`（862 行）<br>`provider/biz_agent/`（单层 10 文件）<br>`AiCallViewModel.java:54-57, 80-83, 220-222, 371, 395-397`<br>`AgentRealtimeView.java:38-171` | **严重违反 `architecture-rules.md` §2.1/§2.3/§3.3/§3.5**：`RealtimeSessionBridge` 持有私有 4 态 `SessionOwnership` 与 7 个可变字段、编排单轮转 AV 与退页降级、直接写 `settingsRepository.update(...)` 并吞异常、多设备仅按列表首个仲裁、`DEVICE_AMBIENT` 失败不复位 `ownership`、切回手机麦漏停 BLE 媒体流；`AiCallViewModel` 维护重叠半份状态机与漂移计时器；`AgentRealtimeView` 保留 5 个兼容构造器。 |
| **P1** | `AgentMediaBridge.java:119, 145-148`<br>`AgentControlBridge.java:31-32, 102, 155-160`<br>`AgentValueMapper.java:148, 154-224, 258-272`<br>`BotPresentationMapper.java:36-38, 51-53, 74-76`<br>`AgentForegroundService.java:63-66, 81-87, 96-105`<br>`AndroidKeepAliveHost.java:32-39` | **宿主适配与体验缺陷**：`playedDurationMs()` 调用破坏性读取 `captureHeard()`；`AgentControlBridge` 全局开关不订阅 `governance.observe`；`AgentValueMapper` 透传英文 detail、折叠 8 种结构化错误为 `UNKNOWN`、丢弃 `TOOL` 消息与图片；`BotPresentationMapper` 将 `HOLDING` 置于 `CONNECTING`/`SPEAKING` 之前且混淆 `MUTED` 与 `PAUSED`；FGS 租约失同步、后台更新误用 `startForegroundService()` 而非 `NotificationManager.notify()`、硬编码英文通知。 |
| **P1** | `lib_device_skill/DeviceSkill.java`<br>`biz_ggec_record/api/RecordDeviceSkill.java`<br>`biz_ggec_hs/internal/skill/HsDeviceSkill.java:103-128, 309-334, 403-437, 456-490`<br>`provider/biz_ggec_record/device/RecordAgentEndpoint.java:9, 40-48, 154-183, 276`<br>`HsAiClipEndpoint.java`, `WyAiClipEndpoint.java` | **`DeviceSkill` 与端点缺陷**：混杂声明式 `SKILL.md` 与可执行 RPC；`RecordDeviceSkill` 错放 `api/`；三硬件实现均无超时兜底与 `AtomicBoolean` once-guard；`HsDeviceSkill` 空开关列表产出非法 `"enum":[]`、无匹配机型默认放开全部 9 个开关、吞 `JSONException`；`RecordAgentEndpoint` 跨 provider 引用且订阅/退订存在 TOCTOU 竞态；HS/WY 端点 118 行完全复制且不发 `ToolsChanged`。 |

---

## 4. 重新划分的四层职责边界与模块映射表

依据本次调研结论与已确认需求，目标架构严格收敛为 **4 层单向依赖 + 1 条预留协议缝**：

| 层级 | 模块 / 包归属 | 唯一职责 | 严禁越界 |
|---|---|---|---|
| **L0: AI Protocol SDK** | `:lib_ai` | 多厂商纯净协议传输、流聚合、Usage/Token/Embedding/Rerank/Speech/Realtime 编解码（OpenAI / Anthropic / Gemini / DeepSeek / Qwen） | 零 Agent/PA/Memory/Skill/Workflow/设备词汇 |
| **L1: YoAgent Harness** | `:biz_agent`（纯 Java 21 内核 + 薄 Android 壳） | 9 大强封装解耦引擎：Execution Core、Context & Artifact、Memory（解耦双存储后端）、Skill、Tool & Sentinel Governance、MCP Adapter、Workflow & Proactivity、Realtime/Media/Wakeup、Model Provider Bridge；**预留 ACP 协议缝** | 零 `YoBot` 专属词、零硬件/品牌词、零跨引擎直 import 实现类 |
| **L2: YoBot Personal Agent** | `:biz_agent/agents/yobot`（唯一核心 PA 插件） | 统一承接文本/语音/穿戴陪伴/后台主动任务的单一 PA：分层人格策略、个人记忆工作台规则、双轨主动关怀（Heartbeat + Cron）、Sentinel 信任策略、Activity View 语义 | 零 `internal.*` 依赖、零硬件私有协议、零 UI 控件 |
| **L3: Device Nodes & Host App** | `:lib_device_skill` + `:biz_ggec_*` + `:app`（`domain/`、`provider/`、`platform/`、`ui/`、`wiring/`） | 硬件自治封装为热插拔 `Device Node`（Tool + 动态 SkillSource）；`:app/domain/ai/session` 承载纯 Java 会话与多节点仲裁状态机；`:app/provider/biz_agent/*` 仅做薄翻译；单一音频焦点与 FGS 保活；UI 完整投影与 HITL 交互 | Provider 零状态机/零持久化；`ui` 零直连 SDK/data；单进程零双 `AudioFocusRequest` |

---

## 5. 已确认需求边界与分波次重构路线图

### 5.1 已确认的 4 项核心架构决策

1. **A1 统一单一 PA**：`YoBot`（`agent.yobot`）作为唯一 Personal Agent，统一承接文本对话、实时语音、穿戴陪伴与后台主动任务，共享人格、记忆、技能与硬件能力，支持跨通道上下文连续。
2. **A2 四大原生 PA 能力域**：完整纳入 ① 长期个人记忆工作台、② 双轨主动性引擎（Heartbeat + Cron + `HEARTBEAT_OK` 静默抑制）、③ 个人能力与生态扩展（手机系统能力 + MCP + 可演进 `SKILL.md`）、④ 人类审批与活动审计（Sentinel HITL 弹窗/物理确认 + Activity View）。
3. **A3 解耦双记忆存储后端 + 5 角色模型槽**：Memory 认知内核与存储经 `MemoryStorageBackend` SPI 彻底解耦，能力 100% 对等实现 **`MarkdownVaultStorageBackend`（YoBot 默认纯文本架构）** 与 **`SqliteHybridStorageBackend`（可选 SQLite 架构）**；模型池补齐 `DEFAULT_REALTIME` / `DEFAULT_CHAT` / `DEFAULT_REASONER` / `DEFAULT_FAST_UTILITY` / `DEFAULT_EMBEDDING` 五类槽位与优雅降级。
4. **A4 Android 端侧完整 Harness + 热插拔多 Device Node 联邦 + 严格模块化 + ACP 预留缝**：Android 承载完整纯 Java 21 Harness；耳机/吊坠及未来硬件抽象为热插拔 Device Node 并支持双连并发仲裁；业务编排严格归位纯 Java 内核/Domain，预留 ACP 契约支持未来端云/桌面协同。

### 5.2 分波次重构路线图（Wave 0 – Wave 4）

| 波次 | 主题 | 核心落地范围 | 可判定验收指标 |
|---|---|---|---|
| **Wave 0** | **止血稳定性与协议修复** | 拆分隔离线程池拓扑（消除 4 线程饥饿死锁）；修复 `LibAiModelGateway` 与 `GeminiLiveProtocol` 全部 400/泄漏/串台缺陷；修复打断 `turnEpoch` 防倒灌与 `GoAway` 状态机重置；消除双 `AudioFocusRequest` 互抢与 `vadEmbedded()` 滥用；修复 `McpToolBridge` 双重前缀与 `McpServerSessionFsm` 代际竞态；修复 `DeviceSignalBridge` 高频 `session.update` 风暴 | 压力并发单测无死锁；Anthropic/OpenAI/Gemini/DeepSeek/Qwen 契约测试全绿；`checkLibAi*` 覆盖全部公开包 |
| **Wave 1** | **消除五组裂脑，收敛唯一 Harness 内核** | 下线 `TurnRunner`/`TurnExecutionLoop` 统一至 `RunCoordinator` + `ReasoningLoop` + `SessionLaneQueue`；Realtime 全量切入 `ToolEngineImpl`（下线 `ToolDispatcher`）；统一 `SkillEngineImpl`（下线 `DefaultSkillRegistry`）与 `SuperstepWorkflowEngine`（下线 `WorkflowRunner`）；补齐 HITL 超时唤醒、并行分支中断保留、`GuardrailChain` 与 `SecretRedactor` 闭环 | `:biz_agent` 单轨运行，零旁路注册、零悬空 `tool_call_id`、HITL 审批端到端可恢复可超时 |
| **Wave 2** | **Memory 双后端解耦与 Context 缓存闭环** | 抽离 `MemoryStorageBackend` SPI，完整重写 `MarkdownVaultStorageBackend`（真 WAL + `vectors.bin` + 倒序分页）与修复 `SqliteHybridStorageBackend`（FTS5 事务 + CJK）；打通 `AsyncEmbeddingWorker`、`SleepTimeConsolidator`（推进水位线 + LLM）、`ConversationCompactor` LLM 摘要与缓存安全清理 | 默认纯文本模式与可选 SQLite 模式跑通同一套契约测试套件；Prompt Cache 前缀稳定性单测通过 |
| **Wave 3** | **统一 YoBot PA、多 Device Node 联邦与宿主瘦身** | 升级 `YoBotAgentPlugin` 覆盖全通道，分层 `HostPersonaOverride`；重构 `lib_device_skill` 拆分 Tool 与动态 `SkillSource`；将 `RealtimeSessionBridge` 862 行编排下沉纯 Java `domain/ai/session`，拆细 `provider/biz_agent/*`；打通多设备主音频/主视觉/主控制仲裁、HITL UI、Memory Workbench、Activity View 与双轨主动性引擎 | `provider/biz_agent` 无状态机与持久化写副作用；文本与语音共享 YoBot 上下文与设备能力；耳机+吊坠双连仲裁稳定 |
| **Wave 4** | **MCP 生态闭环、自演进技能与 ACP 预留缝** | 接通 `McpElicitationBridge`、`McpSamplingBridge`、`McpPromptBridge` 与 OAuth 2.1 发现；落地 `Dreaming` 轨迹→`SKILL.md` 提炼闭环；定义并暴露 ACP 控制面契约，支持端云协同演进 | MCP 五大原语全通；ACP 契约单测通过；12 项架构门禁全绿 |

---

> **完整目标架构实现蓝图**：请查阅 [tmpdata/yoagent-architecture/README.md](../../../tmpdata/yoagent-architecture/README.md)（v4.0，含全部 11 个子系统的目标架构图、状态机 FSM 与 Java 21 接口契约）。
