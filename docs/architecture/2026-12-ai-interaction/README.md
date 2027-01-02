# GGEC Bot × AI 吊坠端到端 AI 交互架构设计

> **状态**：active（目标架构真源）  
> **适用模块**：`:biz_ggec_record`（AI 吊坠 Device Node）、`:lib_device_skill`（统一设备能力契约）、`:biz_agent`（YoAgent Harness + `YoBot` / GGEC Bot）、`:app`（宿主领域编排、薄适配层与 UI 表现层）  
> **设计基线**：严格遵循 [architecture-rules.md](../2026-11-app-rebuild/architecture-rules.md) 单向分层约束与 `YoAgent Harness` 四层架构边界。

---

## 一、核心需求对齐矩阵

本套架构设计完整覆盖以下 6 项经多轮确认的产品与工程需求：

| # | 需求域 | 已确认核心设计决策 | 规范落位文档 |
|---|---|---|---|
| **1** | **AI 吊坠持续音图流** | 吊坠持续上传音频流 + 可调频率图像流（默认 5s/帧，支持 1s/帧等任意可变采样间隔作为用户/系统可配置参数）；感知管线对帧率抽象建模，绝不硬编码固定 FPS | [01-pendant-continuous-perception-and-proactive-companion.md](./01-pendant-continuous-perception-and-proactive-companion.md) |
| **2** | **持续视觉理解与可调主动陪伴** | 抽象、可插拔的 `VisualUnderstandingStrategy`（支持异步 VLM 观察 / 原生多模态实时流 / 混合双轨）；**4 档灵敏度（关闭 / 克制 / 平衡 / 积极）+ 独立免打扰时段**；**4 大帮助领域**（安全防错 / 环境物品 / 生活效率 / 情绪陪伴）全支持开关配置；**4 种触达渠道**（语音播报 / 对话时间线卡片 / 悬浮球微气泡 / 后台系统通知）全支持选择配置 | [01-pendant-continuous-perception-and-proactive-companion.md](./01-pendant-continuous-perception-and-proactive-companion.md) |
| **3** | **摄像头能力工具抽象** | 摒弃 `pendant_take_photo` 隐式“拍照”耦合，抽象为两个正交工具：<br>① **`get_camera_image`**（只读视觉感知：新鲜流帧优先 0ms 复用，流未开或过期时按需拉起硬件取帧，绝不自动落盘相册）；<br>② **`save_image_to_album`**（显式留存工具：仅当用户明确要求拍照保存/存图时由 Agent 联动调用，同时 UI 缩略图支持大图预览与手动保存） | [02-camera-tool-abstraction-and-multi-turn-ux.md](./02-camera-tool-abstraction-and-multi-turn-ux.md) |
| **4** | **主动对话多轮工具完善展示** | 同一回合内按时间顺序完整串联「思考/中间态 → 第 1 轮工具 → 第 2 轮工具 → … → 最终回复」；默认折叠为可原地点击展开的步骤总览卡片（附全量缩略图条），设置支持切换默认全展开；采用**分级自主权**（只读自主多轮连续执行 / 低风险本机写透明执行 / 高危操作 HITL 确认） | [02-camera-tool-abstraction-and-multi-turn-ux.md](./02-camera-tool-abstraction-and-multi-turn-ux.md) |
| **5** | **GGEC Bot 英文提示词与记忆体系** | System Prompt、Tool Schema、Scene Context、Reasoning 与 Long-Term Memory **统一英文**；必要中文严格收敛于：① 跟随用户语言的对话输出；② 中文专有名词、原话引述、中文唤醒词与口语习语；③ 面向用户的 UI 本地化文案。持续画面走「内存原始帧 → 短期滚动场景缓冲 → Sleep-Time 英文高价值记忆」三层沉淀与隐私过滤 | [03-ggec-bot-prompt-and-memory-architecture.md](./03-ggec-bot-prompt-and-memory-architecture.md) |

---

## 二、端到端 AI 交互全景架构图

```mermaid
flowchart TB
    subgraph EDGE["L3 边缘感知与硬件节点 (:biz_ggec_record + :lib_device_skill)"]
        Pendant["AI Pendant (CG01)\nContinuous Audio Stream (PCM16)\nConfigurable Image Stream (5s / 1s / custom)"]
        CameraNode["Pendant Camera Capability\nget_camera_image (fresh stream reuse OR on-demand capture)\n+ Device Status / Hall / Touch Controls"]
        AlbumNode["Phone Local Media Capability\nsave_image_to_album (explicit user-requested persistence)"]
    end

    subgraph PERCEPTION["L1 持续感知与场景认知层 (:biz_agent / perception + cognition)"]
        Hub["MediaPerceptionHub\nAdaptive Frame Buffer (0ms latest fresh frame)\n+ Visual Novelty / Blur / Occlusion Filter"]
        VStrat["VisualUnderstandingStrategy (Pluggable SPI)\nAsyncVlmObserver | NativeRealtimeVision | HybridDualTrack"]
        SceneBuf["RollingSceneBuffer (English Structured Scene State)\nMinute-level TTL, Zero Raw Frame Persistence"]
    end

    subgraph PROACTIVE["L1/L2 可配置主动陪伴决策引擎 (:biz_agent / wakeup + yobot)"]
        Arbiter["MultimodalProactivityArbiter\nVisual Scene Delta + Ambient Audio + Living Profile"]
        Gate["Sensitivity & Policy Gate\n4 Levels: OFF / RESERVED / BALANCED / PROACTIVE\n+ Quiet Hours + 4 Configurable Help Domains"]
        Router["ProactiveDeliveryRouter (Configurable Channels)\nVoice Whisper | Chat Timeline Card | Orb Micro-Bubble | System Notification"]
    end

    subgraph AGENT["L1/L2 GGEC Bot 统一认知与执行核 (:biz_agent / core + context + memory + tool)"]
        Prompt["PromptComposer (English-First 3-Zone Cache)\nZone A Static | Zone B Warm Core & Skills | Zone C Dynamic Scene & Recall"]
        Loop["RunCoordinator / RealtimeRunner\nMulti-Turn Autonomous Tool Loop + Tiered Autonomy (PolicyPort / HITL)"]
        Memory["MemoryEngine (English Canonical)\nRolling Scene -> Sleep-Time Consolidator -> Bi-Temporal Facts & Living Profile"]
    end

    subgraph UI["L3 宿主多端展示层 (:app / domain + ui)"]
        ChatUI["Text Chat & Call Timeline\nSingle-Turn Chronological Multi-Tool Timeline\n(Collapsible Summary <-> Inline Expandable Steps + Media Strip + Fullscreen Preview/Save)"]
        OrbUI["Global Orb & Notification Host\nProactive Micro-Bubble + System Notifications + Settings"]
    end

    Pendant -->|"Audio + JPEG Stream"| Hub
    Hub -->|"Fresh Frame / Delta"| VStrat
    Hub -.->|"0ms Fresh Frame Reuse"| CameraNode
    VStrat -->|"Structured English Observation"| SceneBuf
    SceneBuf --> Arbiter
    SceneBuf -->|"Zone C Dynamic Context"| Prompt
    SceneBuf -.->|"High-Value Events Only (Sleep-Time)"| Memory
    Memory -->|"Zone B Core + Zone C Recall"| Prompt
    Arbiter --> Gate --> Router
    Router --> ChatUI
    Router --> OrbUI
    Prompt --> Loop
    Loop <-->|"Multi-Turn Tool Calls"| CameraNode
    Loop <-->|"Explicit Save Request"| AlbumNode
    Loop -->|"Structured TurnTimeline Events"| ChatUI
```

---

## 三、四层模块职责边界（严格符合 `architecture-rules.md`）

| 层级 | 模块归属 | 本架构中承担的唯一职责 | 严禁越界 |
|---|---|---|---|
| **L1 硬件与设备技能** | `:biz_ggec_record`、`:lib_device_skill` | 封装吊坠 BLE 音视频流、可调采样帧率参数、最新新鲜帧缓存与按需单帧拉起；暴露统一只读 `get_camera_image`（英文 Schema）与设备状态/开关工具 | 严禁包含相册落盘、主动陪伴策略、LLM 提示词或 UI 文案 |
| **L1 通用运行时底座** | `:biz_agent`（Harness 内核） | `MediaPerceptionHub`、`VisualUnderstandingStrategy` SPI、`RollingSceneBuffer`、`MultimodalProactivityArbiter`、`PromptComposer`（三区缓存）、`ToolPort`（分级自主权）、`SleepTimeConsolidator`（英文记忆巩固） | 严禁硬编码品牌名 `GGEC`、硬件型号 `CG01` 或特定 UI 交互 |
| **L2 唯一 PA 本体** | `:biz_agent/agents/yobot` + 宿主 `HostPersonaOverride` | 定义 GGEC Bot 分层英文人格、跨通道（文本/语音/陪伴/后台）行为规范、工具协同准则、主动陪伴判定准则与英文记忆规则 | 严禁依赖 Android View/Activity、BLE 私有协议或跨模块 `internal` |
| **L3 宿主领域与 UI** | `:app/domain`、`:app/data`、`:app/provider`、`:app/ui` | 持久化用户配置（帧率档位、4 档灵敏度、免打扰、4 大场景开关、4 大触达渠道开关、工具展示展开偏好）；实现本机 `save_image_to_album` 工具；渲染单回合多轮工具时间线、主动陪伴卡片、悬浮球气泡与系统通知 | Provider 零业务状态机；UI 零原始 JSON 透传；Domain 零 Android/SDK 依赖 |

---

## 四、文档索引

| 文档 | 内容提要 |
|---|---|
| [01-pendant-continuous-perception-and-proactive-companion.md](./01-pendant-continuous-perception-and-proactive-companion.md) | AI 吊坠持续图流/音流管线、抽象视觉理解策略 SPI、滚动场景缓冲、三层记忆沉淀与隐私过滤、4 档灵敏度矩阵、4 大可配置帮助场景与 4 大可配置触达渠道 |
| [02-camera-tool-abstraction-and-multi-turn-ux.md](./02-camera-tool-abstraction-and-multi-turn-ux.md) | `get_camera_image` 与 `save_image_to_album` 完整英文 Schema 与帧复用状态机、分级自主权矩阵、单回合多轮工具调用完整数据契约与 UI 折叠/展开/图文预览交互规范 |
| [03-ggec-bot-prompt-and-memory-architecture.md](./03-ggec-bot-prompt-and-memory-architecture.md) | 基于 Prompt Caching 的三区英文提示词架构、GGEC Bot 完整可直接落地的英文 Prompt 模板（System / Channel / Proactive Observer / Memory Consolidator）、英文与必要中文语言边界铁律 |
| [04-agent-bottom-up-decoupling-spec.md](./04-agent-bottom-up-decoupling-spec.md) | 自底向上解耦权威规范——工具图片消息、持续摄像头/音频流感知、显式消息溯源、YoBot 与 GGEC Bot 职责边界及 Gradle 编译期门禁 |
| [05-realtime-model-protocol-adaptation.md](./05-realtime-model-protocol-adaptation.md) | 主流多模态实时 AI 模型（OpenAI GA/Beta/Live、Qwen Omni、Gemini Live、xAI Grok Voice）协议深度调研与声明式 `RealtimeProtocolProfile` 架构适配规范 |

---

## 五、代码落地复审细化与架构门禁对齐表

在进入全量代码实现前，已对照仓库 Gradle 架构门禁与各模块现有契约完成逐项复审，锁定以下工程落位（消除模块间歧义）：

| 落位模块 | 新增 / 改造核心类 | 严格遵守的门禁与边界约束 |
|---|---|---|
| **`:biz_ggec_record`** | `api/YoRecordClient`（`acquireCameraImage` + `CameraImageFreshness` / `CameraImageSource`）<br>`internal/session/YoRecordClientImpl`（记录 `lastAiJpegTimestampMs`，`PREFER_RECENT` 0ms 复用 vs 按需采集）<br>`internal/skill/RecordDeviceSkill`（`pendant_take_photo` → `get_camera_image`，全英文 Schema/Guidance） | 仅做帧采集与新鲜帧缓存复用，绝不写入手机相册；保留 `captureLatestPhoto` 委托兼容既有内部调用 |
| **`:biz_agent`** | `model/perception/{SceneObservation,RollingSceneSnapshot,ProactiveCandidate}`<br>`model/wakeup/{ProactiveSensitivityLevel,ProactiveHelpDomain,ProactiveDeliveryChannel,CompanionPreferences,ProactiveDeliveryEvent}`<br>`spi/VisualUnderstandingStrategy`<br>`internal/kernel/perception/{FrameChangeGate,RollingSceneBuffer,ContinuousVisualObserver}`<br>`internal/kernel/wakeup/MultimodalProactivityArbiter`<br>`agents/yobot/YoBotPromptPolicy` + `internal/kernel/memory/SleepTimeConsolidator`（全英文提示词规范）<br>`api/WakeupApi` + `internal/kernel/runtime/AgentRuntimeCore` + `internal/kernel/context/PromptComposer`（Zone C `<rolling_scene_context>`） | 100% 通过 `checkBizAgentCorePureJava`、`checkBizAgentNoDeviceTerms`（零 `ggec`/`pendant`/`cg01`/`小G`）、`checkBizAgentEncapsulation`、`checkBizAgentExplicitImports`、`checkBizAgentPerceptionDecoupling`、`checkBizAgentEngineIsolation` |
| **`:app`（Domain / Data / Platform / Provider）** | `domain/ai/model/AiCompanionPreferences` + `data/ai/json/AiSettingsJson`<br>`platform/ai/media/AlbumImageSaver`（`MediaStore` 落盘至 `Pictures/GGEC`）<br>`provider/biz_agent/node/{SessionImageRefRegistry,LocalAlbumToolRegistrar}`（`save_image_to_album` 工具）<br>`provider/biz_agent/node/DeviceNodeBridgeAdapter`（自动登记 `image_ref_id`）<br>`provider/biz_agent/runtime/AgentRuntimeAssembler`（GGEC Bot 全英文 `HostPersonaOverride` + `AmbientPolicySpi`）<br>`provider/biz_agent/governance/AgentControlAdapter` + `AgentPlatformProviders`（配置同步 + 主动触达派发） | `domain` 零 Android/SDK；`provider` 零业务状态机与直接写盘；品牌词与中文唤醒词严格收敛在宿主层 |
| **`:app`（多轮工具时间线 UI）** | `domain/ai/agent/AgentToolPresentation`（`WorkflowSummary` 保留完整有序 `steps` 列表）<br>`ui/ai/common/AiToolStepCardView`（默认折叠总览 + 原地点击展开完整多轮步骤列表/序号/状态/耗时/本地化摘要/失败原因/缩略图）<br>`ui/ai/common/AiImagePreviewDialog`（新增一键保存至相册按钮）<br>`res/values/strings_ai_call.xml`（本地化多轮工具文案） | 零原始 JSON 暴露；文本对话与实时通话字幕共享同一卡片与投影器；展开态跨流式刷新保持稳定 |

---

## 六、分阶段实施路线图（全量并行推进）

| 阶段 | 切片范围 | 核心交付物 | 可判定验收指标 |
|---|---|---|---|
| **Phase 1** | **工具契约与提示词基线** | ① `:biz_ggec_record` 将 `pendant_take_photo` 重构为 `get_camera_image`（新鲜帧复用 + 按需采集）；<br>② `:app` 新增本机 `save_image_to_album` 工具；<br>③ `:biz_agent` + `:app` 落地全英文 GGEC Bot 提示词体系与语言边界规则 | 工具英文 Schema 100% 校验通过；新鲜流帧 0ms 复用与空闲按需取帧单测全绿；`get_camera_image` 零相册写入 |
| **Phase 2** | **持续视觉理解与主动陪伴引擎** | ① 落地 `VisualUnderstandingStrategy` SPI、`RollingSceneBuffer`、`MultimodalProactivityArbiter`；<br>② 落地 4 档灵敏度 + 免打扰 + 4 大场景开关 + 4 大渠道开关配置模型与持久化；<br>③ 打通 `RollingSceneBuffer → SleepTimeConsolidator` 英文记忆三层沉淀 | 4 档灵敏度参数联动单测全绿；静音/隐私画面拦截单测全绿；4 种触达渠道按配置路由 |
| **Phase 3** | **多轮工具完善展示与主动触达 UI** | ① 升级 `TurnTimeline` 领域模型支持单回合内「思考 → Tool 1..N → 回复」完整顺序串联；<br>② 升级 `AiToolStepCardView` 支持默认折叠总览 + 原地点击展开每一步详情/耗时/图文/错误 + 设置默认展开开关；<br>③ 对话时间线主动提醒卡片、大图保存、悬浮球微气泡与后台通知接入 | 文本与语音多轮工具调用完整顺序渲染、零原始 JSON 泄漏、展开/折叠与大图保存单测 + 真机验收通过 |
