# YoAgent 平台基座与 YoBot Personal Agent 全模块架构设计总纲

> **版本**：v2.0（彻底重构版 — 零历史兼容包袱）  
> **生效范围**：`:biz_agent`（通用 Agent 平台基座 + 独立 Agent 插件）、`:app/provider/biz_agent`（宿主薄适配网关）、`:biz_ggec_*`（硬件能力收敛层）

---

## 一、核心架构哲学：严格区分「Agent 基座」与「具体 Agent 插件」

本系统由两个**严格单向依赖、物理与编译期双隔离**的层次构成：

1. **Agent 基座（`YoAgent Platform` — `:biz_agent` 公共内核）**：
   - 定位：**通用、设备无关、模态无关、零业务品牌感知的多 Agent 操作系统内核**（纯 Java 21 核心 + 薄 Android 壳）。
   - 职责：提供可复用的底层运行时基础设施——Actor 串行调度、多角色模型路由与熔断、统一媒体感知管线、三正交实时流状态机、多轮上下文压缩与 ReAct 执行循环、大小脑双认知协同、四维工具与 MCP 资源治理、三层本地个人记忆 OS、确定性状态图工作流、泛化终端唤醒与主动触达引擎。
   - **铁律**：基座的 `api/`、`spi/`、`model/`、`internal/`、`YoAgentPlatform` **严禁 import 或提及任何具体 Agent 插件（如 `YoBot`、`GeneralChat`、`MemoryCurator`）或任何具体硬件（如吊坠、耳机、摄像头、BLE）**！

2. **Agent 插件层（`com.yovo.biz_agent.agents.*` — 可插拔垂直智能体）**：
   - 定位：运行在 Agent 基座之上的**独立特性插件**，每个子包仅暴露唯一 `public final class *Plugin implements AgentPlugin`，内部协作者全为包私有，且插件之间严禁互相 import。
   - **`YoBotAgentPlugin`（`agents/yobot/`）**：面向个人的旗舰多模态 **Personal Agent（YoBot）**，是基座上运行的 Agent 之一（支持实时伴随、语音通话、单轮问答、多轮深思、大小脑协同与长期个人记忆；对外品牌可由宿主通过 `HostPersonaOverride` 覆写为如 `GGEC Bot`）。
   - **`GeneralChatPlugin`（`agents/chat/`）**：通用纯文本多轮助手插件。
   - **`MemoryCuratorPlugin`（`agents/memory_curator/`）**：后台 Sleep-Time 记忆巩固与压缩 `WorkflowGraph` 插件。
   - 未来任意新智能体（会议纪要、同传翻译、运动教练等）均以同等插件形态接入基座，**零侵入修改内核**。

---

## 二、全系统五层解耦全景图

```mermaid
flowchart TB
    subgraph L4["L4 表现层 (:app/ui — Compose / Activity / 悬浮球)"]
        UI_Voice["语音/陪伴交互页 & 全局悬浮球"]
        UI_Chat["多轮文本/多模态对话页"]
        UI_Gov["HITL 审批确认 / 记忆工作台 / 模型管理"]
    end

    subgraph L3["L3 宿主网关适配层 (:app/provider/biz_agent — 零业务逻辑, 纯协议翻译)"]
        Providers["AgentPlatformProviders (薄装配门面)"]
        MediaBridge["AgentMediaBridge<br/>硬件音视频/图片流 -> MediaInputSource"]
        ToolReg["DeviceToolRegistrar<br/>端点能力 -> 4D ToolSpec (按 endpointId 隔离)"]
        SessionBr["RealtimeSessionBridge / TextChatBridge<br/>按 Endpoint DispatchProfile 策略分发"]
    end

    subgraph L2_Plugins["L2-B 独立 Agent 插件层 (:biz_agent/agents/* — 互不依赖, 仅通过 SPI 消费基座)"]
        P_YoBot["YoBotAgentPlugin (agent.yobot)<br/>Personal Agent: 语音/陪伴/深思/大小脑"]
        P_Chat["GeneralChatPlugin (agent.chat.general)<br/>通用多轮对话"]
        P_Curator["MemoryCuratorPlugin (agent.memory.curator)<br/>Sleep-Time 记忆巩固工作流"]
    end

    subgraph L2_Base["L2-A Agent 基座 (:biz_agent/api + spi + model + internal — 纯 Java 21 通用操作系统内核)"]
        M1["01 运行时与治理内核<br/>Actor 泳道 / ModelRouter / Guardrails / EventBus / Tracer"]
        M2["02 统一媒体感知管线<br/>MediaInputSource -> MediaPerceptionHub -> MediaProcessor SPI"]
        M3["03 三层解耦实时状态机与唤醒路由<br/>LogicalSession(3) x Transport(4) x TurnEngine(3x4) + 4平面原语"]
        M4["04 四维工具与 MCP 资源治理<br/>7域 x 3执行级 x 4注解 x 3风险 + HITL/重试/截断"]
        M5["05 大小脑协同与工作流引擎<br/>WorkingBeliefState / DualBrainCoordinator / BackgroundLoop / Workflow"]
        M6["06 多轮对话与记忆 OS<br/>TurnExecutionLoop / ConversationCompactor / PromptComposer / DocumentVault"]
    end

    subgraph L1["L1 硬件驱动与私有协议层 (:biz_ggec_record / :biz_ggec_hs / :biz_ggec_wy)"]
        HW_Rec["RecordAgentEndpoint (AI 吊坠: BLE AV 流 / 拍照 / 物理按键)"]
        HW_Ear["Hs / Wy Earbuds Endpoints (AI 耳机: 显式语音直连)"]
    end

    subgraph L0["L0 统一 AI 传输与协议层 (:lib_ai)"]
        LibAi["OpenAI GA / Live / Qwen Omni / Chat / Messages / Model Catalog"]
    end

    L4 --> L3
    L1 --> L3
    L3 --> L2_Base
    L3 -.按需注册插件.-> L2_Plugins
    L2_Plugins -->|仅依赖 api/spi/model| L2_Base
    L2_Base --> L0
```

---

## 三、业界标杆深度调研取舍矩阵

| 调研来源 | 吸收的核心架构模式（取其精华） | 明确舍弃的反模式（去其糟粕） | 对应本架构文档 |
|---|---|---|---|
| **Pipecat (`pipecat-ai/pipecat`)** | `SystemFrame`/`DataFrame`/`ControlFrame` 帧分层 + `FrameProcessor` 插件化流水线 + 打断级联丢弃 + 节点独立背压 | Python 进程协程模型与无强类型接口 | [02-media-perception-pipeline.md](./02-media-perception-pipeline.md) |
| **LiveKit Agents (`livekit/agents`)** | `RoomIO`（媒体 I/O）与 `AgentSession`（会话状态）解耦 + `VideoSampler` 独立节流 | 强绑 WebRTC SFU 房间协议 | [02-media-perception-pipeline.md](./02-media-perception-pipeline.md)、[03-realtime-and-wakeup-fsm.md](./03-realtime-and-wakeup-fsm.md) |
| **BasedHardware / Omi** | 穿戴固件哑采流 + 宿主网关转译 + MCP/插件外设能力注册 | 纯 STT 级联高延迟链路、App 业务耦合设备 | [07-yobot-personal-agent-and-host-integration.md](./07-yobot-personal-agent-and-host-integration.md) |
| **DeepMind Talker-Reasoner** | System 1（快脑实时交互）+ System 2（慢脑深思规划）+ **Shared Belief State（共享信念板）**异步耦合 | 缺少移动端断网/功耗/主动打扰预算控制 | [05-dual-brain-cognition-and-workflow.md](./05-dual-brain-cognition-and-workflow.md) |
| **Letta / MemGPT (`letta-ai/letta`)** | OS 三层记忆（Core Blocks / Recall / Archival）+ **Sleep-Time Compute** 后台潜意识巩固 | 早期主对话同步改记忆导致语音延迟抖动 | [06-multiturn-context-and-memory-os.md](./06-multiturn-context-and-memory-os.md) |
| **MCP Specification** | **Tools vs Resources vs Skills** 控制权三分法 + `ToolAnnotations`（只读/破坏性/幂等/开放世界） | 盲信外部工具注解不做风险分层校验 | [04-tools-and-mcp-governance.md](./04-tools-and-mcp-governance.md) |
| **Anthropic Context Engineering** | 原子回合组防拆散 `tool_call`/`tool_result` + **Tool Result Pruning** + **Compaction** + 子任务上下文隔离 | 全量历史直灌导致注意力衰减与 400 错 | [06-multiturn-context-and-memory-os.md](./06-multiturn-context-and-memory-os.md) |
| **OpenClaw + Dot + Muse + Grok** | 本地优先 Document Vault（`SOUL`/`USER`/`ACTIVE_CONTEXT`）、串行泳道、HITL 高危审批、克制主动陪伴、Prompt Cache 静态前缀 | 桌面高危无沙箱 Shell / 纯云端重型 VM | [01-platform-kernel-and-runtime.md](./01-platform-kernel-and-runtime.md)、[07-yobot-personal-agent-and-host-integration.md](./07-yobot-personal-agent-and-host-integration.md) |
| **LangGraph + OpenAI Agents SDK** | Checkpointer（线程内）vs Store（跨线程）、动态 `interrupt()` 断点续跑、三阶段 Guardrail、Handoff | 重型服务端编排框架体量 | [01-platform-kernel-and-runtime.md](./01-platform-kernel-and-runtime.md)、[05-dual-brain-cognition-and-workflow.md](./05-dual-brain-cognition-and-workflow.md) |

---

## 四、全模块详细架构设计文档目录

| 编号 | 模块文档 | 核心覆盖范围 |
|---|---|---|
| **01** | [01-platform-kernel-and-runtime.md](./01-platform-kernel-and-runtime.md) | 基座运行时、四线程并发与 Actor 泳道、多角色模型路由与熔断状态机、Guardrails、EventBus、Tracer |
| **02** | [02-media-perception-pipeline.md](./02-media-perception-pipeline.md) | 统一媒体感知层（彻底解耦视觉/音频/视频/文档/传感）：`MediaInputSource`、`MediaPerceptionHub`、`MediaProcessor` SPI、背压与功耗状态机、MCP 资源暴露 |
| **03** | [03-realtime-and-wakeup-fsm.md](./03-realtime-and-wakeup-fsm.md) | 逻辑会话（`STANDBY/RUNNING/PAUSED` + 90s 热保温与续传句柄）、物理通道（4 态 + `GoAway` 无感换轨）、极简回合引擎（3×4 态）、四平面原子 `SessionSignal` 与独立 `:app` GGEC Bot 7 态前端表现层 |
| **04** | [04-tools-and-mcp-governance.md](./04-tools-and-mcp-governance.md) | 四维工具分类体系（7 域 × 3 执行级 × 4 MCP 注解 × 3 风险 + 4 来源）、Tools/Resources/Skills 三分法、`ToolPolicy`、`ToolDispatcher` 状态机（幂等重试/HITL/截断） |
| **05** | [05-dual-brain-cognition-and-workflow.md](./05-dual-brain-cognition-and-workflow.md) | 大小脑双认知协同（`WorkingBeliefState`、`DualBrainCoordinator`）、后台任务与 Heartbeat 例程（`BackgroundLoopRunner`）、确定性状态图与 Checkpoint 续跑（`WorkflowRunner`） |
| **06** | [06-multiturn-context-and-memory-os.md](./06-multiturn-context-and-memory-os.md) | 多轮对话 `TurnRunner` / `TurnExecutionLoop` 状态机、`ConversationCompactor`（原子回合组/旧工具裁剪/滚动压缩）、`PromptComposer` 缓存分区、三层本地记忆 OS |
| **07** | [07-yobot-personal-agent-and-host-integration.md](./07-yobot-personal-agent-and-host-integration.md) | `YoBotAgentPlugin` Personal Agent 设计、基座 vs 插件零耦合规则、宿主 `:app` 网关与硬件边界收敛、旧代码彻底清理清单 |

---

## 五、8 项编译期自动化架构门禁（`biz_agent/build.gradle`）

| # | Gradle 门禁任务 | 强制约束 |
|---|---|---|
| 1 | `checkBizAgentCorePureJava` | `api/spi/model/agents/internal/port/internal/kernel` 必须为纯 Java 21，严禁 import `android.*`、`com.yovo.lib_ai.*`、`com.yovo.lib_common.*` |
| 2 | `checkBizAgentPublicBoundary` | `api/spi/model/agents` 严禁 import `internal.*`；外部模块严禁 import `biz_agent.internal.*` |
| 3 | `checkBizAgentEncapsulation` | 每个 `agents/<feature>` 包最多暴露 1 个 `public *Plugin` 类，内部协作者必须包私有 |
| 4 | `checkBizAgentFeatureIsolation` | 平台基座严禁 import `agents.*`；`agents/<A>` 严禁 import `agents/<B>`；基座代码严禁硬编码具体 Agent 名称（如 `YoBot` / `Lingmou`） |
| 5 | `checkBizAgentNoDeviceTerms` | `:biz_agent` 全模块零设备/硬件词汇（`pendant`/`earbuds`/`headset`/`ble`/`hallSensor`/`biz_ggec` 等） |
| 6 | `checkBizAgentPerceptionDecoupling`（新增） | `internal/kernel/realtime/`、`internal/kernel/turn/`、`internal/kernel/wakeup/` 严禁直接引用图像采样、视觉专有类型或具体模态处理器实现 |
| 7 | `checkBizAgentExplicitImports` | 禁止通配符 `import .*` |
| 8 | `checkBizAgentLogSeam` | 禁止绕过 `AgentLogger` 直接调用 `android.util.Log` |
