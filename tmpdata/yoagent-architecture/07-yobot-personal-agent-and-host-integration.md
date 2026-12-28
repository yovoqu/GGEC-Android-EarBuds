# 模块 07：`YoBot` Personal Agent 插件设计与宿主/设备边界收敛规范

> **包路径**：`com.yovo.biz_agent.agents.yobot`（`:biz_agent` 插件之一）、`com.ggec.iot.provider.biz_agent`（宿主薄网关）、`com.ggec.iot.domain.device.port` & `com.ggec.iot.provider.device`（设备能力收敛层）

---

## 一、严格区分「Agent 基座」与「YoBot Personal Agent」

> **核心架构纪律**：`YoBot` 是运行在 `YoAgent` 基座之上的 **一个独立 Agent 插件**，与 `GeneralChatPlugin`、`MemoryCuratorPlugin` 处于完全平等的插件层，三者互不依赖，基座对它们完全无感知！

```mermaid
flowchart TB
    subgraph Plugins["平等、物理隔离的 Agent 插件层 (:biz_agent/agents/*)"]
        direction LR
        YoBot["agents/yobot/YoBotAgentPlugin<br/>(agent.yobot — Personal Agent)<br/>• 统一语音+陪伴+单轮+大小脑深思<br/>• 私有工具: stay_silent / escalate_to_reasoner"]
        Chat["agents/chat/GeneralChatPlugin<br/>(agent.chat.general)<br/>• 轻量通用多轮文本对话"]
        Curator["agents/memory_curator/MemoryCuratorPlugin<br/>(agent.memory.curator)<br/>• Sleep-Time 记忆巩固 Workflow"]
    end

    subgraph SPI["基座开放 SPI 契约 (:biz_agent/spi + api + model)"]
        S1["AgentPlugin / AgentSpec"]
        S2["RealtimeBehaviorHook"]
        S3["InstructionProvider"]
        S4["ToolExecutor / ResourceProvider / WorkflowGraph"]
    end

    subgraph Base["YoAgent 通用基座内核 (:biz_agent/internal/*)<br/>零 YoBot / 零设备 / 零视觉硬编码"]
        Core["Runtime + MediaPerceptionHub + 3-FSM + 4D Tools + DualBrain + Compactor + Memory OS"]
    end

    YoBot --> SPI
    Chat --> SPI
    Curator --> SPI
    SPI --> Base
```

---

## 二、`YoBotAgentPlugin` 详细设计（`com.yovo.biz_agent.agents.yobot`）

严格遵守 `checkBizAgentEncapsulation`：**整个 `agents/yobot/` 包仅 1 个 `public final class YoBotAgentPlugin`**，其余 4 个协作者全为包私有：

| 类名 | 可见性 | 职责 |
|---|---|---|
| `YoBotAgentPlugin` | `public final` | 唯一公开插件入口：`AGENT_ID = "agent.yobot"`、`SDK_BRAND_NAME = "YoBot"`；声明 `PRIMARY`（Realtime Omni）、`REASONER`（Chat/Reasoning）、`UTILITY`（Fast）三角色模型需求与 `ToolPolicy.PERSONAL_AGENT_FULL` |
| `YoBotPromptPolicy` | package-private | Personal Agent 灵魂提示词策略：严格设备无关、按当前模型能力自适应拼接多模态与工具调用指引、包含大小脑协作与克制型陪伴行为规范 |
| `YoBotRealtimeBehaviorHook` | package-private | 实时策略钩子：`AMBIENT_COMPANION` / `INTERACTIVE_CALL` / `SINGLE_TURN_QA` × `FULL_DUPLEX` / `HALF_DUPLEX` 正交调度（零 UI 状态枚举依赖）；控制 `stay_silent` 仅在 `AMBIENT_COMPANION` 暴露 |
| `YoBotStaySilentTool` | package-private | 私有反射工具（`ToolCategory.AGENT_ORCHESTRATION`, `ToolExecutionClass.REFLEX_INLINE`, `ToolOrigin.AGENT_PRIVATE`），环境声无需打扰时显式静默 |
| `YoBotEscalateReasonerTool` | package-private | 私有大小脑委派工具（`ToolCategory.AGENT_ORCHESTRATION`, `ToolExecutionClass.ASYNC_BACKGROUND`, `ToolOrigin.AGENT_PRIVATE`），将复杂多步规划/总结委派给基座 `DualBrainCoordinator` 异步执行 |

---

## 三、设备能力与宿主网关边界收敛规范（`:biz_ggec_*` → `:app/provider` → `:biz_agent`）

### 3.1 严格分层归属

| 能力 | 归属层 | 具体载体 | 严禁越界点 |
|---|---|---|---|
| **AI 吊坠 BLE AV 音视频流、热复用最新 JPEG 拍照、IDLE 瞬态取帧、物理长按事件** | **L1 设备业务层 (`:biz_ggec_record`)** | `YoRecordClientImpl`、`PendantMediaRecorder` | 严禁直接依赖 `:biz_agent` 或 `:lib_ai` |
| **AI 耳机（HS / WY）BLE 语音链路与按键触发** | **L1 设备业务层 (`:biz_ggec_hs` / `:biz_ggec_wy`)** | `HsDeviceDriver`、`WyDeviceDriver` | 严禁直接感知 Agent 状态机 |
| **端点能力声明与默认会话模式策略** | **L3 宿主端点适配 (`:app/provider/device`)** | `RecordAgentEndpoint`（`DispatchProfile.AMBIENT_WEARABLE` + 声明 `take_photo` 为 `MEDIA_PERCEPTION` 工具）<br>`HsAiClipEndpoint` / `WyAiClipEndpoint`（`DispatchProfile.DIRECT_CALL`） | 仅做硬件事件与端口契约翻译 |
| **硬件流 → 通用 `MediaInputSource` & 外设工具 → 4D `ToolSpec`** | **L3 宿主 Agent 网关 (`:app/provider/biz_agent`)** | `AgentMediaBridge`（封装图像/视频流为 `MediaInputSource`）<br>`DeviceToolRegistrar`（按 `endpointId` 映射四维 `ToolSpec` 并热同步）<br>`RealtimeSessionBridge`（只做策略路由，零业务状态机） | 严禁 import `com.yovo.lib_ai.*` 或 `com.yovo.biz_agent.internal.*` |

### 3.2 `RecordAgentEndpoint` 拍照工具在四维工具体系中的精确落位

```java
new AiToolSpec(
    "take_photo",
    "Capture a fresh real-time photo from the connected wearable camera to inspect what the user is looking at.",
    AiToolSpec.EMPTY_OBJECT_SCHEMA,
    AiToolSpec.Category.MEDIA_PERCEPTION,
    AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
    AiToolSpec.RiskTier.READ_ONLY,
    true,   // idempotent
    10_000L,
    true    // requiresVision -> 映射为 requiredModelCapabilities={TOOL_CALLING, VISION_IMAGE}
)
```

> **架构清晰度验证**：AI 吊坠的「实时 AV 画面流」走 **媒体感知管线（`MediaInputSource(IMAGE)` → `MediaPerceptionHub`）**；AI 吊坠的「主动按需拍照」走 **四维工具子系统（`MEDIA_PERCEPTION` + `HOST_ENDPOINT`）**；两者全部在 `:app/provider` 完成向纯抽象契约的翻译，`:biz_agent` 基座与 `YoBot` 插件**一行代码不认识 AI 吊坠**！

---

## 四、零兼容包袱 — 旧代码彻底清理清单

按“不保留旧架构兼容，彻底清理干净”原则，本次重构将**直接删除**以下全部历史遗留代码与过渡构造器：

| 待清理目标 | 清理方式 | 替代新设计 |
|---|---|---|
| `biz_agent/.../agents/lingmou/*`（全部 4 个文件） | **彻底删除** | `biz_agent/.../agents/yobot/*`（`YoBotAgentPlugin` 等 5 个类） |
| `biz_agent/.../api/VisualInputStream.java` | **彻底删除** | `biz_agent/.../api/MediaInputSource.java` |
| `biz_agent/.../internal/kernel/pipeline/AdaptiveImageSampler.java` | **彻底删除** | `biz_agent/.../internal/kernel/perception/MediaPerceptionHub.java` + `ImageFrameProcessor.java` |
| `SessionSignal.AttachVisualStream` / `DetachVisualStream` | **彻底删除** | `SessionSignal.AttachMediaSource` / `DetachMediaSource` |
| `RealtimeSessionRequest` 历史旧重载构造器与 `VisualInputStream` 字段 | **彻底清理** | 唯一精简主构造器（携带 `List<MediaInputSource> mediaSources`） |
| `AgentSessionSnapshot` 历史旧重载构造器与裸 `boolean visualStreamActive` | **彻底清理** | 携带 `MediaPerceptionSnapshot mediaPerception`（提供 `hasActiveModality(MediaModality)`） |
| `EndpointCapabilities.visionCapture` & `EndpointTrigger.AmbientStreamState.visualActive` | **彻底替换为泛化集合** | `Set<MediaModality> supportedModalities` / `Set<MediaModality> activeModalities` |
| `ToolPolicy.ALLOW_ALL_STANDARD` 中的 `"vision"` 字符串标签与旧 `ToolSpec` 构造器 | **彻底清理** | 四维 `ToolCategory` + `ToolExecutionClass` + `ToolAnnotations` + `ToolOrigin` |
| `YoAgentPlatform.java` 中的 `"灵眸"` 硬编码默认名 | **彻底清理** | 中性基座默认名 `"Personal Assistant"` |
| `app` 与 `biz_agent` 测试中全部 `Lingmou` / `VisualInputStream` 引用 | **全量更新为新契约** | `YoBotAgentPlugin` + `MediaInputSource` + 4D `ToolSpec` |
