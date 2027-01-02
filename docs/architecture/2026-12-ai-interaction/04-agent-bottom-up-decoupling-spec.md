# Agent 自底向上解耦架构规范（04）：媒体流、工具消息、主动感知与 YoBot / GGEC Bot 职责边界

> **状态**：权威规范（与代码和 Gradle 架构门禁强制对齐）  
> **适用范围**：`:lib_device_skill` · `:biz_ggec_record` · `:lib_ai` · `:biz_agent` · `:app`（`domain` / `data` / `platform` / `provider` / `ui` / `wiring`）

---

## 1. 总体分层与依赖方向（严格自底向上，严禁反向渗透）

```mermaid
flowchart TB
    subgraph L0["L0 基础设施与协议内核 (零业务/零品牌)"]
        LIB_AI[":lib_ai<br/>LLM/Realtime 协议适配"]
        LIB_DS[":lib_device_skill<br/>设备技能/媒体附件契约"]
        LIB_BT[":lib_bluetooth / :lib_ggec_audio<br/>传输与音频编解码"]
    end

    subgraph L1["L1 硬件设备域 (Device Domain, 零 Agent/零模型)"]
        REC[":biz_ggec_record<br/>AI 吊坠 AV 媒体流 / 硬件 FPS / 瞬时按需拍照"]
        HS[":biz_ggec_hs / :biz_ggec_wy<br/>耳机与外设域"]
    end

    subgraph L2["L2 通用智能体内核 (Agent Platform, 零设备/零宿主品牌/零 UI)"]
        KERNEL[":biz_agent internal/kernel<br/>Talker-Reasoner / 感知中枢 / 记忆 / 工具引擎 / 主动性门控"]
        SPI[":biz_agent api / spi / model<br/>AgentCapabilities / AgentMessage.MessageOrigin / SessionSignal"]
        YOBOT[":biz_agent agents/yobot<br/>YoBot 通用个人智能体插件 (纯策略壳, 零宿主工具名)"]
    end

    subgraph L3["L3 宿主产品装配与桥接 (GGEC Bot Host Binding)"]
        DOMAIN[":app/domain<br/>纯 Java 领域契约与 AiMessageOrigin"]
        PROVIDER[":app/provider<br/>GgecBotPersonaPolicy / AgentRuntimeAssembler<br/>EndpointVisualStreamFanout / DeviceNodeBridge / LocalAlbumTool"]
    end

    subgraph L4["L4 宿主表现层 (三域独立 UI)"]
        UI_DEV["设备配置页<br/>硬件采集帧率 (5s/1s)"]
        UI_BOT["GGEC Bot 配置页<br/>灵敏度 / 免打扰 / 领域 / 触达渠道"]
        UI_MODEL["AI 模型配置页<br/>平台 / Key / 模型路由"]
        UI_CHAT["通话 / 字幕 / 对话 / 悬浮球<br/>按 AiMessageOrigin 分通道渲染"]
    end

    L1 --> L0
    L2 --> LIB_AI
    YOBOT --> SPI
    KERNEL --> SPI
    PROVIDER --> L1
    PROVIDER --> L2
    PROVIDER --> DOMAIN
    L4 --> DOMAIN
```

**三域正交铁律（永久强制）**：
1. **Device（设备域）** 仅负责物理采集、蓝牙链路、硬件帧率（如 5s/1s）与瞬时取帧，**不知道** Agent、大模型或手机相册工具的存在。
2. **Agent Platform（`:biz_agent` / `YoBot`）** 仅提供通用个人智能体运行内核、抽象插件契约与多模态状态机，**不知道** `GGEC Bot` 品牌、吊坠/耳机硬件、手机相册工具名或悬浮球 UI 概念。
3. **Host Product（`:app` / `GGEC Bot`）** 在唯一装配根注册通用插件并注入 `GGEC Bot` 品牌人格、宿主工具编排提示词、设备端点桥接、相册存储能力与独立 UI 展示。

---

## 2. 四条正交数据轨道（严格解耦，严禁混流）

### 轨道 A：工具调用图片消息（Tool-Invoked Image Artifacts）

| 层次 | 唯一职责 | 严禁行为 |
| --- | --- | --- |
| `:lib_device_skill` | `DeviceSkillMediaAttachment` 以结构化字段 `mediaRefId` 承载图片引用 ID、`mimeType`、`bytes`、`capturedAtMs` | 禁止通过 JSON 字符串拼接逼迫上层反解析 `image_ref_id` |
| `:biz_ggec_record` | `CameraImageCoordinator` 仅提供只读瞬时取帧（命中实时流缓存或短时拉流），取帧回调独立于持续流丢帧队列；瞬时取帧期间**不得污染**对外 `isContinuousAvStreamActive()` 状态 | 禁止在 `RecordDeviceSkill` 出现手机相册工具名（如 `save_image_to_album`）；禁止在共享丢帧队列里与连续流竞争丢帧 |
| `:app/provider` | `DeviceNodeBridgeAdapter` 读取结构化 `mediaRefId` 并校验 `mimeType.startsWith("image/")`，按会话注册至 `SessionImageRefRegistry`（会话关闭/删除时必须 `clearSession`）；`LocalAlbumToolRegistrar` 异步执行相册写入 | 禁止跨会话共享 `"__default__"` 桶；禁止阻塞工具派发线程做磁盘 IO |
| `:biz_agent` | `RealtimeToolExecutionHandler` 保证 **UI 工具卡缩略图 ≡ 相册保存原图 ≡ 模型视觉输入**；对不支持回合内直传像素的协议（`supportsInlineToolImageDelivery() == false`），由 `ToolImageVisualGrounder` 对同一帧字节做客观视觉接地写入 `ToolOutput` | 禁止向不支持内联传图的协议发送悬空 `input_image_buffer`；禁止误导模型称图片「已保存到本地」 |
| `:app/domain` & `:app/ui` | 工具消息以 `AiMessageOrigin.TOOL` + `AgentToolPresentation` 独立渲染在工具步骤卡中，展开状态归属视图实例 | 禁止使用进程级 `static` 展开缓存；禁止与助手正文气泡混用图片槽位 |

### 轨道 B：设备持续摄像头与音频流感知（Continuous Ambient Media Perception）

| 子通道 | 数据流向（单一数据源） | 严禁行为 |
| --- | --- | --- |
| **持续图像感知流** | `YoRecordClientImpl` -> 宿主**单次订阅**（`AgentPlatformProviders` 单一视觉扇出）-> 独立工作线程压缩/计算 dHash（复用 `MediaFrame.META_VISUAL_*`）-> `MediaPerceptionHub` -> `ContinuousVisualObserver`（`FrameChangeGate` -> `AsyncVlmVisualStrategy` -> `RollingSceneBuffer`）-> `MultimodalProactivityArbiter` | 禁止同一设备端点开两条并发 `subscribeImageStream` 重复解码压缩；禁止 `AMBIENT_COMPANION` 或非内联图协议把后台环境帧灌入实时 WebSocket（包括 `onPerceivedMediaFrame` 与 `attachLatestVisualFrameIfFresh`）；禁止在 `FrameChangeGate` 持锁回调内阻塞 8s 做文案编排；禁止实时会话关闭时 `detachAll()` 清空独立环境感知缓存 |
| **持续音频感知流** | `AudioInputStream` -> `AudioUplinkPipeline`（全状态字段线程安全同步）-> 实时通道上行 -> `AmbientCoreArbiter`（静默监听语义仲裁，仅升格直接呼唤/显式指令/紧急安全） | 禁止未同步跨线程重置 `resampler`/`speechGate`；禁止把未升格的环境路人对话写入长期对话上下文 |

### 轨道 C：会话消息、主动陪伴提醒与 System 2 洞见（Typed Message Provenance）

彻底废除用 `modelLabel = "proactive:..."` 和 `DeliverSystem2Insight` 魔法前缀 `"proactive_companion:"` 混装不同来源消息的做法：

1. **显式消息溯源枚举 `AgentMessage.MessageOrigin`（`:biz_agent`）与 `AiMessageOrigin`（`:app/domain`）**：
   - `CONVERSATION`：正常用户提问与助手回复（支持重新生成）。
   - `TOOL_EXECUTION`：工具调用与工具输出轨迹消息（仅以工具步骤卡渲染）。
   - `PROACTIVE_COMPANION`：由连续多模态感知触发的主动陪伴提醒（单源携带触发图附件 `ContentPart.Image`，UI 显示「主动提醒」标签，**禁止重新生成**）。
   - `SYSTEM2_INSIGHT`：后台慢脑深度思考或异步后台任务交付结论（UI 显示「深度思考」标签，**禁止重新生成**）。
2. **显式信号分离（`SessionSignal`）**：
   - `SessionSignal.DeliverProactiveCompanion`：专用于主动陪伴语音耳语 + 触发帧单源落盘（绝不混入 `DeliverSystem2Insight`）。
   - `SessionSignal.DeliverSystem2Insight`：专用于后台慢脑/异步任务交付（不携带触发图字段）。
3. **单一落盘归属**：当活跃实时会话接管 `DeliverProactiveCompanion` 时，由实时时间线单源记录并绑定触发帧，文本会话 `RuntimeConversationService.recordProactiveCard` 不重复落盘；当无活跃实时会话时，才回落写入文本会话卡片。
4. **并发保护**：`RuntimeConversationService.appendExternalTurns` 在 `textTurnActive == true` 时不得覆盖正在流式生成的文本快照。

### 轨道 D：YoBot（`:biz_agent`）vs GGEC Bot（`:app`）严格职责划分

| 维度 | `YoBot`（`:biz_agent/agents/yobot`） | `GGEC Bot`（`:app/provider/biz_agent/runtime/GgecBotPersonaPolicy` & `:app/ui/ai/agent`） |
| --- | --- | --- |
| **定位** | YoAgent SDK 内置的通用个人智能体参考插件 | 本 App 面向终端用户的旗舰 AI 伴侣产品品牌与宿主装配 |
| **提示词职责** | 仅定义通用个人智能体原则：诚实性、语言对齐、基于实际帧回答、自主多轮工具链、双脑协同（**零设备词、零宿主工具名、零错误码**） | 定义 `GGEC Bot` 品牌名、中文/英文唤醒词（`ggec` / `小G`）、穿戴设备视觉与相册工具协作规则（如 `get_camera_image` 与 `save_image_to_album` 的职责区分与故障提示） |
| **能力发现** | 通过 `AgentCapabilities` 常量声明能力，并由 `AgentCatalogApi` 提供 `findAgentIdByCapability(...)` / `resolveDefaultAgentId()` | 仅唯一装配根 `AgentRuntimeAssembler` 注册 `YoBotAgentPlugin` 并解析 `primaryAgentId()`；`TextChatAdapter` / `RealtimeChannelAdapter` / `AgentControlAdapter` **严禁** import `YoBotAgentPlugin` |
| **通知与触达通道** | 使用语义中性的 `ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE` 与 `hostPersona.displayName()`；零悬浮球 UI 术语 | 将 `AMBIENT_MICRO_BUBBLE` 映射为 `GGEC Bot` 悬浮球微气泡（`ORB_MICRO_BUBBLE`），由 `:app/ui/ai/orb` 独立呈现 |
| **配置页面** | 提供纯数据模型 `CompanionPreferences` | 独立「GGEC Bot 配置」页（`AiAgentSettingsActivity`），与「AI 模型配置」页和设备「图像与音频参数」页彻底解耦 |

---

## 3. Gradle 编译期架构门禁（强制执行）

- **`:biz_agent/build.gradle`**：
  - `checkBizAgentNoDeviceTerms`：同时扫描 `src/main/java` 与 `src/test/java`，禁止设备词、`GGEC` 品牌词、宿主工具名（`get_camera_image`、`save_image_to_album`、`CAMERA_COVERED`）及宿主 UI 术语（`ORB_MICRO_BUBBLE`、`Orb Bubble`）。
  - `checkBizAgentNoPluginLeaksInKernel`：禁止 `internal/kernel/**` 出现 `YoBot`、`agent.yobot`、`"escalate_to_reasoner"`、`"tool_stay_silent"`、`"proactive_companion:"` 等插件硬编码与魔法前缀。
- **`:app/build.gradle`**：
  - 修复全部失效的 `com.ggec.earbuds` 命名空间为 `com.ggec.iot`，修复 `checkNoBaselineCopies` 的 `rootProject.file` 路径。
  - 新增 `checkAppYoBotIsolation`：禁止 `com.yovo.biz_agent.agents.*` 在 `AgentRuntimeAssembler.java` 之外被任何 `:app` 文件 import；禁止 `domain/`、`data/`、`platform/`、`ui/` 出现 `YoBot` 或 `agent.yobot`。
  - 全部门禁同时挂载到 Gradle `check` 与 `preBuild`。
