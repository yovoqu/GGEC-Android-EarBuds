# 主流多模态实时 AI 模型协议深度调研与统一架构适配规范（05）

> **状态**：权威规范（与 `:lib_ai` L0 协议层、`:biz_agent` L2 实时内核及自动化测试门禁强制对齐）  
> **覆盖已落地协议族（6 大实时/Live 方言）**：OpenAI Realtime GA (`gpt-realtime` / `gpt-realtime-mini`) · OpenAI Realtime Beta (`gpt-4o-realtime-preview`) · OpenAI Live Sessions (`gpt-live-*`) · 阿里云百炼 Qwen Omni-Realtime (`qwen3.8/3.5/3-omni-*`) · Google Gemini Multimodal Live (`BidiGenerateContent`) · xAI Grok Voice Agent (`wss://api.x.ai/v1/realtime`)  
> **覆盖扩展蓝图（4 大国内/企业生态）**：Azure OpenAI Realtime (GA & Preview) · 智谱 GLM-Realtime · 阶跃星辰 StepFun Realtime (`step-1o-audio` / `step-audio-2`) · 火山引擎豆包实时对话 (`openspeech.bytedance.com/api/v3/realtime/dialogue`)  
> **关联规范**：[04-agent-bottom-up-decoupling-spec.md](./04-agent-bottom-up-decoupling-spec.md) · [02-camera-tool-abstraction-and-multi-turn-ux.md](./02-camera-tool-abstraction-and-multi-turn-ux.md)

---

## 1. 架构设计原则与分层映射

### 1.1 为什么散落的 `if (dialect == ...)` 与布尔补丁必然崩塌

多厂商实时语音/多模态 WebSocket 协议与 HTTP 推理协议在表层高度相似（例如都使用 `session.update`、`turn_detection`、`function_call_output` 或 `/v1/realtime`），但底层**控制语义契约在正交维度上存在根本分叉**。过去在网关或业务内核中以散落分支打补丁（如 `dialect == YoRealtimeDialect.QWEN` 或堆砌 `boolean requiresAudioPrimerBeforeImage` / `boolean supportsInlineToolImageDelivery` / `boolean serverVadAlwaysAutoCreatesResponse`）会引发四类系统性故障：

1. **正交语义耦合**：服务端 VAD 自动出回复策略（能否 `create_response=false`）与图像线绑定机制（是否能绑定到在途 `function_call_output`）、上下文注入方式（单轮覆写 vs 追加入列 vs Live Append）彼此完全独立。例如：
   - **Gemini Live** 的 VAD 为 `ALWAYS_AUTO`，但图像可经 `realtimeInput.video` 走 `REALTIME_MEDIA_STREAM` 实时直传；
   - **xAI Grok Voice Agent** 的 VAD 同样为 `ALWAYS_AUTO`，但 WebSocket 为纯音频（`ImageWireBinding.NONE`），必须走 `GROUNDED_TEXT_FALLBACK`；
   - **Qwen Omni-Realtime** 的 VAD 为 `ALWAYS_AUTO`，虽有 `input_image_buffer.append`，却仅绑定到**下一次音频提交**（`NEXT_AUDIO_COMMIT_BUFFER`），同样必须走 `GROUNDED_TEXT_FALLBACK`。
   如果业务层用 `if (dialect == QWEN)` 写死，接入 Grok、GLM-Realtime、StepFun 或豆包时每一处内核分支都得重复翻修，且极易漏掉某个状态机角落。
2. **跨模块边界污染**：`:biz_agent` 的 `api / spi / model / agents / internal/port / internal/kernel` 受 `checkBizAgentCorePureJava` 强制约束为纯 Java 21，**严禁直接 import `com.yovo.lib_ai.*`**。若协议能力没有抽象为纯 Java 声明式枚举画像，网关层就只能不断向 `ModelGatewayPort.RealtimeChannel` 堆叠零散布尔方法，形成难以演进的补丁瀑布。
3. **构造期校验缺失**：例如 `YoRealtimeTurnDetection` 在 OpenAI（`threshold ∈ [0, 1]`，有 `create_response` / `interrupt_response` / `eagerness`）与 Qwen（`threshold ∈ [-1.0, 1.0]`，有 `idle_timeout_ms`，无 `create_response`）上是两套完全不兼容的 Schema。如果不用密封类型（`sealed interface YoRealtimeTurnDetection`）在 L0 做构造期校验，错误只会拖延到真机运行期触发 `400 BAD_REQUEST`。
4. **双平面协议混杂**：System 1 实时对话走全双工/半双工 WebSocket（强调毫秒级首字、VAD 仲裁、打断排空与长连接保活）；System 2 深度推理、VLM 视觉接地（`ToolImageVisualGrounder`）、持续场景观察（`ContinuousVisualObserver`）与普通文本对话走 HTTP SSE/JSON 协议。两者必须共享统一的模型池与观测体系，但在协议契约与状态机上彻底正交隔离。

### 1.2 声明式协议分层映射（L0 → Gateway → L2 → Kernel）

本架构以 **L0 权威能力真源 → Gateway 唯一无损投影 → L2 纯 Java 声明式画像 → Kernel 纯枚举状态机** 为唯一主线，确保**新增任意厂商实时协议对 `:biz_agent` 内核零代码改动**：

```mermaid
flowchart TB
    subgraph L0["L0 :lib_ai 协议真源层 (纯 AI SDK, 零 Agent/设备概念)"]
        DIALECT["YoRealtimeDialect\nOPENAI_GA | OPENAI_BETA | OPENAI_LIVE\nQWEN | GEMINI_LIVE | XAI_GROK"]
        CAPS["YoRealtimeCapabilities\nServerVadAutoResponse\nImageWireBinding\nContextDeliveryMode\nmaxImagePayloadBytes / sessionKind"]
        WIRE["sealed interface RealtimeWireProtocol\nOpenAiRealtimeGaProtocol | OpenAiRealtimeBetaProtocol\nOpenAiLiveProtocol | QwenRealtimeProtocol\nGeminiLiveProtocol | XaiGrokRealtimeProtocol"]
        LINK["RealtimeWebSocketLink\n纯传输帧队列 / 音频闸门 / 单活 response 缓冲"]
        HTTP["YoProtocol (HTTP 平面)\nCHAT_COMPLETIONS | RESPONSES\nMESSAGES | GEMINI_GENERATE_CONTENT"]
        DIALECT --> CAPS
        DIALECT --> WIRE
        WIRE --> LINK
    end

    subgraph GW["Gateway 唯一投影边界 (:biz_agent/internal/android/model)"]
        MAPPER["LibAiModelGateway.toProtocolProfile(YoRealtimeCapabilities)\n纯映射函数 (零业务分支, 零状态机)"]
        RT_CHAN["ModelGatewayPort.RealtimeChannel\nprotocolProfile() + 统一帧原语"]
        CHAT_BRIDGE["streamChat / embed / countTokens / rerank\nSystem 2 与 VLM 接地 HTTP 桥接"]
        CAPS --> MAPPER
        LINK --> RT_CHAN
        MAPPER --> RT_CHAN
        HTTP --> CHAT_BRIDGE
    end

    subgraph L2M["L2 :biz_agent 纯 Java 协议画像 (checkBizAgentCorePureJava)"]
        PROFILE["RealtimeProtocolProfile (immutable record)\nVadAutoResponsePolicy: SUPPRESSIBLE | ALWAYS_AUTO | NATIVE_FULL_DUPLEX\nToolImageDeliveryPolicy: INLINE_ATTACH | GROUNDED_TEXT_FALLBACK | BACKEND_DELEGATION\nContextInjectionPolicy: PER_TURN_OVERRIDE | SYSTEM_ITEM_THEN_CREATE | LIVE_APPEND\n+ supportsDynamicSessionUpdate / supportsManualTurnControl / requiresAudioPrimerBeforeImage"]
        RT_CHAN --> PROFILE
    end

    subgraph KERNEL["L2 :biz_agent/internal/kernel/realtime 实时内核 (零厂商硬编码)"]
        RUNNER["RealtimeRunner\nALWAYS_AUTO 双路径单回复升格\n环境帧隔离 / GoAway 换轨调度"]
        ROUTER["RealtimeInboundRouter\nActiveResponseLedger 在途工具响应围栏\n播报排空重复响应取消"]
        TOOL["RealtimeToolExecutionHandler\n按 ToolImageDeliveryPolicy 分发\nINLINE_ATTACH vs ToolImageVisualGrounder"]
        GROUNDER["ToolImageVisualGrounder\n经 ModelGatewayPort.streamChat 走快 VLM 槽位"]
        PROFILE --> RUNNER
        PROFILE --> ROUTER
        PROFILE --> TOOL
        TOOL --> GROUNDER
        GROUNDER --> CHAT_BRIDGE
    end
```

### 1.3 六大正交协议维度与投影规则

`LibAiModelGateway.toProtocolProfile(YoRealtimeCapabilities)` 是全仓唯一把 L0 协议能力翻译为 L2 内核行为策略的映射点，严格遵循下表：

| 正交维度 | L0 真源字段 (`YoRealtimeCapabilities`) | L2 内核策略 (`RealtimeProtocolProfile`) | 驱动的内核状态机组件 |
| --- | --- | --- | --- |
| **1. 会话模式与双工控制** | `YoRealtimeSessionKind` (`TURN_BASED_REALTIME` / `FULL_DUPLEX_LIVE`)、`manualTurnControl`、`dynamicSessionUpdate` | `nativeFullDuplex`、`supportsManualTurnControl`、`supportsDynamicSessionUpdate` | `RealtimeRunner`（是否走 `session.update` 热更新或带历史无损重连）、`RealtimeInboundRouter`（音频能量静默检测与有界打断窗） |
| **2. 服务端 VAD 自动响应策略** | `ServerVadAutoResponse` (`SUPPRESSIBLE` / `ALWAYS_AUTO` / `NATIVE_FULL_DUPLEX`) | `VadAutoResponsePolicy` (`SUPPRESSIBLE` / `ALWAYS_AUTO` / `NATIVE_FULL_DUPLEX`) | `RealtimeRunner.handleSilentAmbientTranscript` + `AmbientObservationController`（单回复升格不变式） |
| **3. 线协议图像绑定机制** | `ImageWireBinding` (`CONVERSATION_ITEM` / `REALTIME_MEDIA_STREAM` / `NEXT_AUDIO_COMMIT_BUFFER` / `NONE`) | `ToolImageDeliveryPolicy`：`CONVERSATION_ITEM` / `REALTIME_MEDIA_STREAM` → `INLINE_ATTACH`；`NEXT_AUDIO_COMMIT_BUFFER` / `NONE`（非 Live）→ `GROUNDED_TEXT_FALLBACK`；`OPENAI_LIVE` → `BACKEND_DELEGATION` | `RealtimeToolExecutionHandler`（是否先走 `ToolImageVisualGrounder`）与 `RealtimeRunner.onPerceivedMediaFrame`（禁止向非内联通道灌入环境帧） |
| **4. 单轮上下文与指令注入** | `ContextDeliveryMode` (`PER_TURN_INSTRUCTIONS` / `SYSTEM_MESSAGE_THEN_CREATE` / `LIVE_CONTEXT_APPEND`) | `ContextInjectionPolicy` (`PER_TURN_OVERRIDE` / `SYSTEM_ITEM_THEN_CREATE` / `LIVE_APPEND`) | `RealtimeRunner.sendCreateResponseWithCapabilityNegotiation` / `deliverProactiveCompanion` / `deliverSystem2Insight` |
| **5. 图像载荷预算与前置引子帧** | `maxImagePayloadBytes`（4MB / 2MB / 180KB / 0）与 `NEXT_AUDIO_COMMIT_BUFFER` 帧序约束 | `maxImagePayloadBytes`、`requiresAudioPrimerBeforeImage` | `LibAiModelGateway.prepareRealtimeImageSync`（同步迭代 JPEG 压缩）与 `RealtimeWebSocketLink`（100ms 静音引子帧守卫） |
| **6. 工具执行与客户端委派** | `toolCalling`、`delegationSupported` | `supportsTools`、`supportsClientDelegation` | `RealtimeToolExecutionHandler`（Function Calling + 续播围栏）vs `RealtimeDelegationHandler`（`delegation.created` → 宿主 Harness 推理 → `commentary/thinking.append`） |

### 1.4 双平面协议划分：System 1 实时 WebSocket vs System 2 / VLM 接地 / 文本对话 HTTP

在 GGEC Bot 端到端交互体系中，实时语音与后台认知严格分属两个协议平面，通过 `ModelCapabilitySlot` 路由解耦：

| 平面 | 承担角色 | 使用协议 | `:lib_ai` 入口与核心线协议差异 | `:biz_agent` 消费方 |
| --- | --- | --- | --- | --- |
| **System 1（实时快脑平面）** | 低延迟全双工/半双工语音对话、交互式工具触发、主动耳语语音播报 | WebSocket 持久长连接（6 大 `YoRealtimeDialect`） | `YoRealtime.open(YoRealtimeConfig, YoRealtimeListener)` → `RealtimeWebSocketLink` → `RealtimeWireProtocol` | `RealtimeRunner`、`RealtimeInboundRouter`、`RealtimeToolExecutionHandler`、`RealtimeDelegationHandler` |
| **System 2 / VLM 接地 / 文本对话（HTTP 推理平面）** | ① 文本多轮对话与多轮自主工具循环；<br>② `ToolImageVisualGrounder` 工具图单源客观接地与 OCR；<br>③ `ContinuousVisualObserver`（`AsyncVlmVisualStrategy`）环境帧场景理解；<br>④ `AmbientCoreArbiter` 静默语义仲裁；<br>⑤ `ProactiveInterventionComposer` 与 `SleepTimeConsolidator` 记忆巩固；<br>⑥ 检索辅助（`embed` / `countTokens` / `rerank`） | HTTP/HTTPS SSE 流式 + JSON（`YoProtocol` 四大一等协议） | 1. **`YoProtocol.CHAT_COMPLETIONS`** (`chat_completions`)：OpenAI 兼容 `/v1/chat/completions`；支持 `DeepSeekPlatform` 降级 `json_object` + `reasoning_content` 回放、`QwenPlatform` 显式 `enable_thinking=false`（保证快 VLM 接地与观察低延迟）；<br>2. **`YoProtocol.RESPONSES`** (`responses`)：OpenAI `/v1/responses`；原生 `instructions`、`input` 多态项、`reasoning.summary="auto"`、`prompt_cache_key`、`response.refusal.delta`；<br>3. **`YoProtocol.MESSAGES`** (`messages`，对应 Anthropic Messages API)：`/v1/messages`；`PromptBlock` 三区缓存映射 `cache_control: {"type":"ephemeral"}`（严格受限 ≤ 4 断点）、`thinking` / `redacted_thinking` 签名持久化与无损回放、`tool_result` 内嵌多模态图块、`adaptive`（Claude 4.6+）vs `budget_tokens`；<br>4. **`YoProtocol.GEMINI_GENERATE_CONTENT`** (`gemini_generate_content`)：`/v1beta/models/{model}:generateContent`；`cachedContent` 互斥守卫、`thoughtSignature` 跨轮透传、`thinkingLevel`（Gemini 3+）vs `thinkingBudget`（Gemini 2.5）严格互斥、`YoSchemaDialect.GEMINI_SCHEMA` 编译 | `ReasoningLoop`、`ToolImageVisualGrounder`（`DEFAULT_FAST_UTILITY` + `ReasoningConfig.DISABLED`）、`AsyncVlmVisualStrategy`、`AmbientCoreArbiter`、`ProactiveInterventionComposer`、`SleepTimeConsolidator`、`DualBrainCoordinator` |

> **关键协同约束**：在 `Qwen Omni-Realtime` 或 `xAI Grok Voice Agent` 通话期间，当用户询问摄像头画面细节并触发 `get_camera_image` 工具时，**System 1 WebSocket 保持挂起工具围栏，System 2 HTTP 平面（`ToolImageVisualGrounder` 经 `CHAT_COMPLETIONS`/`RESPONSES`/`MESSAGES`/`GEMINI_GENERATE_CONTENT` 调用快 VLM 槽位，强制 `ReasoningConfig.DISABLED` 且 `QwenPlatform` 下发 `enable_thinking=false`）在 1 秒内完成客观像素接地，再将结构化 `visual_grounding` 回写至 System 1 的 `function_call_output`**。两个平面各司其职，既保证实时口语低延迟，又保证工具图像 100% 单源零幻觉。

---

## 2. 六大已落地实时/Live 协议官方参数与深度差异矩阵

### 2.1 六大协议全景 wire-level 对比矩阵

| 协议维度 | 1. OpenAI Realtime GA<br/>(`OPENAI_GA`) | 2. OpenAI Realtime Beta<br/>(`OPENAI_BETA`) | 3. OpenAI Live Sessions<br/>(`OPENAI_LIVE`) | 4. 阿里云百炼 Qwen Omni-Realtime<br/>(`QWEN`) | 5. Google Gemini Multimodal Live<br/>(`GEMINI_LIVE`) | 6. xAI Grok Voice Agent<br/>(`XAI_GROK`) |
| --- | --- | --- | --- | --- | --- | --- |
| **典型模型 ID** | `gpt-realtime`<br/>`gpt-realtime-mini` | `gpt-4o-realtime-preview` | `gpt-live-1` / `1.1` / `1.2` | `qwen3.8-omni-flash-realtime`<br/>`qwen3.5-omni-*`<br/>`qwen3-omni-flash-realtime` | `gemini-2.5-flash-native-audio-*`<br/>`gemini-2.0-flash-live-*` | `grok-voice-*` / `grok-2-voice`（`api.x.ai`） |
| **实现类 (`:lib_ai`)** | `OpenAiRealtimeGaProtocol` | `OpenAiRealtimeBetaProtocol` | `OpenAiLiveProtocol` | `QwenRealtimeProtocol` | `GeminiLiveProtocol` | `XaiGrokRealtimeProtocol` |
| **WebSocket 端点** | `wss://{host}/v1/realtime?model={model}` | `wss://{host}/v1/realtime?model={model}` | `wss://{host}/v1/live/sessions`（无 `?model=`） | `wss://{host}/api-ws/v1/realtime?model={model}` | `wss://{host}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...` | `wss://api.x.ai/v1/realtime`（无 `?model=` / 或可选 query） |
| **握手认证头** | `Authorization: Bearer <key>`（**无** Beta 头） | `Authorization: Bearer <key>`<br/>+ **`OpenAI-Beta: realtime=v1`** | `Authorization: Bearer <key>` | `Authorization: Bearer <key>` | `x-goog-api-key: <key>` + `?key=` | `Authorization: Bearer <key>`（**严禁** `OpenAI-Beta` 头） |
| **建连握手状态机** | 服务端 `session.created` → 客户端 `session.update` → 等 `session.updated` 放行音频 | 服务端 `session.created` → 客户端 `session.update`（立即放行音频） | 客户端 `onOpen` 首发 `session.start` → 等 `session.started` 放行音频 | 服务端 `session.created` → 客户端 `session.update` → 等 `session.updated`（附 1500ms 兼容超时兜底） | 客户端 `onOpen` 首发 `setup` → 等 `setupComplete` 放行音频 | 服务端 `session.created` → 客户端 `session.update` → 等 `session.updated` 放行音频 |
| **Session Schema 形态** | `session.type="realtime"` + 嵌套 `audio.input` / `audio.output` | 顶层扁平：`input_audio_format`、`output_audio_format`、`turn_detection` | `session.start`：`model`、`instructions`、`audio.format`、`audio.output.voice`、`speech_eagerness`、`delegation` | 顶层 `modalities` / `voice` / `turn_detection` / `input_audio_transcription` + 嵌套 `audio.input/output.format` (`sample_rate`) | `setup`：`model` (`models/...`)、`generationConfig`、`systemInstruction`、`tools`、`realtimeInputConfig`、`contextWindowCompression`、`sessionResumption` | 顶层 `voice` / `instructions` / `turn_detection` + 嵌套 `audio.input/output.format` + `audio.input.transcription` |
| **默认上/下行采样率与音色** | 24kHz / 24kHz PCM16<br/>默认音色 `marin` | 24kHz / 24kHz PCM16<br/>默认音色 `marin` | 24kHz / 24kHz PCM16<br/>默认音色 `marin` | **16kHz** / 24kHz PCM16<br/>默认音色 `Tina` | **16kHz** / 24kHz PCM16<br/>默认音色 `Puck` | 24kHz / 24kHz PCM16<br/>默认音色 `Ara` / `Rex` / `Sal` / `Eve` / `Leo` |
| **输入语音转写配置** | `audio.input.transcription`<br/>(`gpt-4o-mini-transcribe`) | `input_audio_transcription`<br/>(`whisper-1`) | 原生流下发 `session.input_transcript.delta/done` | 顶层 `input_audio_transcription`<br/>(`qwen3-asr-flash-realtime`) | `setup.inputAudioTranscription: {}`（缓冲拼接，于 `finished` 或 `modelTurn`/`toolCall` 处 flush） | `audio.input.transcription: {"model":"grok-transcribe"}` + 累积型 `.updated` 差分还原 |
| **工具声明 Schema** | 扁平 `{type:"function", name, description, parameters}` | 扁平 `{type:"function", name, description, parameters}` | 不下发函数表；走 `delegation: {"type":"client"}` | **嵌套** `{type:"function", function:{name, description, parameters}}` | `tools: [{functionDeclarations: [...]}]`（`YoSchemaDialect.GEMINI_SCHEMA`） | 扁平 `{type:"function", name, description, parameters}` |
| **VAD 参数与范围** | `server_vad` (`threshold [0,1]`) / `semantic_vad` (`eagerness: low/auto/high`)；支持 `create_response` & `interrupt_response` | `server_vad` / `semantic_vad`；支持 `create_response` & `interrupt_response` | 服务端原生全双工托管；`speech_eagerness` (`low/medium/high`) | `server_vad` / `semantic_vad` / `semantic_vad_ec`；**`threshold [-1.0, 1.0]`**、`silence_duration_ms [200,6000]`、`idle_timeout_ms [5000,30000]`；**无 `create_response`** | `realtimeInputConfig.automaticActivityDetection`（含 `disabled: true` + `activityStart`/`activityEnd` 手动模式、`activityHandling`、`turnCoverage`） | 仅 **`server_vad`**（`threshold`、`prefix_padding_ms`、`silence_duration_ms`）；**无 `create_response` / 无 `semantic_vad`** |
| **`ServerVadAutoResponse`** | **`SUPPRESSIBLE`** | **`SUPPRESSIBLE`** | **`NATIVE_FULL_DUPLEX`** | **`ALWAYS_AUTO`** | **`ALWAYS_AUTO`** | **`ALWAYS_AUTO`** |
| **`ImageWireBinding`** | **`CONVERSATION_ITEM`**<br/>`conversation.item.create` (`input_image`, 4MB) | **`CONVERSATION_ITEM`**<br/>`conversation.item.create` (`input_image`, 4MB) | **`NONE`**（无实时视觉，经委派交后端多模态） | **`NEXT_AUDIO_COMMIT_BUFFER`**<br/>`input_image_buffer.append`（WS 262KB → 原始 JPEG ≤ 180KB，需 100ms 音频引子帧） | **`REALTIME_MEDIA_STREAM`**<br/>`realtimeInput.video` (`inlineData`, 2MB) | **`NONE`**（音频专属 WebSocket，不支持实时图像帧） |
| **`ToolImageDeliveryPolicy`** | **`INLINE_ATTACH`** | **`INLINE_ATTACH`** | **`BACKEND_DELEGATION`** | **`GROUNDED_TEXT_FALLBACK`** | **`INLINE_ATTACH`** | **`GROUNDED_TEXT_FALLBACK`** |
| **`ContextDeliveryMode`** | **`PER_TURN_INSTRUCTIONS`**<br/>(`response.create.response.instructions`) | **`PER_TURN_INSTRUCTIONS`**<br/>(`response.create.response.instructions`) | **`LIVE_CONTEXT_APPEND`**<br/>(`session.instructions/commentary/thinking.append`，≤ 480 tokens) | **`SYSTEM_MESSAGE_THEN_CREATE`**<br/>(`response.create` 必填 `response.modalities`) | **`SYSTEM_MESSAGE_THEN_CREATE`**<br/>(`clientContent.turns` + `turnComplete: true`) | **`PER_TURN_INSTRUCTIONS`**<br/>(`response.create.response.instructions`) |
| **长会话上下文压缩与续传** | `truncation: {"type":"retention_ratio","retention_ratio":0.8}` + 临时密钥 `/v1/realtime/client_secrets` | 自动默认截断 | 服务端流托管；重连历史走 `session.thinking.append` 静默回注 | 服务端维护 + 断线无损文本历史回注；`turn_detection` 动态变更在音频未提交时延迟冲刷 | `contextWindowCompression: {"slidingWindow":{}}` + `sessionResumptionUpdate` + `goAway` 排空换轨 | `conversation_id` / 文本历史回注 + 累积转写差分 |
| **运行期 `session.update`** | 支持（嵌套 `audio` 补丁） | 支持（扁平补丁） | 不支持（改走 `session.instructions.append`） | 支持（但音频上行后变更 `turn_detection` 需干净重连） | 不支持（需带 `resumptionHandle` 无损重连） | 支持（顶层字段补丁） |

---

### 2.2 六大协议逐项 Wire-Level 深度规格

#### 1. OpenAI Realtime GA（`OPENAI_GA`：`gpt-realtime` / `gpt-realtime-mini`）
- **端点与认证**：`wss://{host}/v1/realtime?model={model}`，仅携带 `Authorization: Bearer <key>`，**绝不携带 `OpenAI-Beta` 头**；同时支持 `POST /v1/realtime/client_secrets` 签发短期临时凭证（与 `OpenAiRealtimeGaProtocol.encodeSessionObject` 共享同一 `session` Schema）。
- **Session 初始化关键结构**：
  - 必含 `session.type = "realtime"`、`session.model`、`session.output_modalities`（默认 `["audio"]`）；
  - 音频与断句全部收敛至嵌套对象：`audio.input.format`（`{type:"audio/pcm", rate:24000}`）、`audio.input.turn_detection`、`audio.input.transcription`（默认 `gpt-4o-mini-transcribe`）、`audio.input.noise_reduction`（默认 `near_field`）、`audio.output.format` 与 `audio.output.voice`（默认 `marin`）；
  - **长会话截断与 Prompt Cache 保护**：握手下发 `truncation: {"type":"retention_ratio","retention_ratio":0.8}`。与逐条滑窗删除不同，按比例批量截断（保留最近 80% 上下文）可在长时间主动陪伴会话中避免上下文溢出，同时维持稳定前缀，避免每轮击穿服务端 Prompt Cache。
- **VAD 与打断契约**：
  - `turn_detection` 支持 `server_vad`（`threshold ∈ [0, 1]`、`prefix_padding_ms`、`silence_duration_ms`）与 `semantic_vad`（`eagerness: "low" | "auto" | "high"`）；
  - 完整支持 `create_response: false` 与 `interrupt_response: boolean` → 映射为 **`ServerVadAutoResponse.SUPPRESSIBLE`**。在 `AMBIENT_SILENT_OBSERVE` 模式下直接下发 `semantic_vad(eagerness="low", create_response=false, interrupt_response=false)`，从协议根源抑制服务端抢答。
- **视觉与上下文契约**：
  - 图像通过 `conversation.item.create`（`role:"user"`, `content:[{type:"input_image", image_url:"data:image/jpeg;base64,..."}]`）直接写入当前会话历史，单帧上限 `OPENAI_MAX_IMAGE_BYTES = 4MB` → **`ImageWireBinding.CONVERSATION_ITEM`** → **`ToolImageDeliveryPolicy.INLINE_ATTACH`**；
  - 助手历史文本回注内容类型为 `output_text`（区别于 Beta/Qwen 的 `text`）；
  - 单轮指令覆写通过 `response.create` 的 `response.instructions` 下发 → **`ContextDeliveryMode.PER_TURN_INSTRUCTIONS`**（映射 L2 `ContextInjectionPolicy.PER_TURN_OVERRIDE`）。

#### 2. OpenAI Realtime Beta（`OPENAI_BETA`：`gpt-4o-realtime-preview`）
- **端点与认证**：`wss://{host}/v1/realtime?model={model}`，必须附带握手头 **`OpenAI-Beta: realtime=v1`**。
- **Schema 差异**：
  - 顶层扁平结构：`input_audio_format: "pcm16"`（协议不携带采样率字段，字节流硬性要求 24kHz PCM16）、`output_audio_format`、`turn_detection`、`voice`、`instructions`、`input_audio_transcription`（默认 `whisper-1`）、`input_audio_noise_reduction`、`modalities`；
  - `holdsAudioUntilConfigured() == false`：收到 `session.created` 下发 `session.update` 后即可立即放行缓存音频，不必阻塞等待 `session.updated`；
  - 助手历史文本回注内容类型为 `text`。
- **能力映射**：与 GA 共享 **`SUPPRESSIBLE`** + **`CONVERSATION_ITEM`**（4MB、`INLINE_ATTACH`）+ **`PER_TURN_INSTRUCTIONS`**；但在 `encodeTurn(..., gaDefaults=false)` 中仅显式写入非空 `create_response` / `interrupt_response`，不覆盖服务端默认值。

#### 3. OpenAI Live Sessions（`OPENAI_LIVE`：`gpt-live-1` / `gpt-live-1.1` / `gpt-live-1.2`）
- **架构隔离**：与 `/v1/realtime` 完全隔离，属于 `YoRealtimeSessionKind.FULL_DUPLEX_LIVE`，由 `OpenAiLiveProtocol` 独立实现。
- **端点与握手**：
  - URL 为 `wss://{host}/v1/live/sessions`（不含 `?model=`）；
  - 建连 `onOpen` 后由**客户端主动首发 `session.start`**（携带 `model`、`instructions`、`audio.format`、`audio.output.voice`、`speech_eagerness: "low" | "medium" | "high"` 与 `delegation: {"type":"client"}`），等待服务端返回 **`session.started`** 后才放行缓存音频；
  - 优雅关闭发送 `session.close`，接收 `session.closed` / `session.ended`。
- **全双工控制与委派原语**：
  - 上行音频事件为 `session.input_audio.append`，支持硬件级静音控制 `session.input_audio.mute` / `session.input_audio.unmute`；
  - 无 `turn_detection`、无 `response.create` / `response.cancel` / `input_audio_buffer.commit` → **`ServerVadAutoResponse.NATIVE_FULL_DUPLEX`**；
  - 不下发函数工具表，而是通过 `delegation: {"type":"client"}` 接收服务端 **`session.delegation.created`**（保留完整外层信封含 `offset_ms`/`event_id`/`delegation`）与 **`session.delegation.completed`**，交由 `RealtimeDelegationHandler` 调度宿主 Agent Harness 工具链、最新视觉帧采集与 System 2 推理 → **`ImageWireBinding.NONE`** + **`ToolImageDeliveryPolicy.BACKEND_DELEGATION`**。
- **增量上下文注入与 480-Token 预算护栏**：
  - 通过 `session.instructions.append`（系统约束/模式切换）、`session.commentary.append`（需口语转述的委派结论/主动提醒）、`session.thinking.append`（静默背景上下文/断线历史摘要回注，绝不触发复述朗读）向全双工流注入信息 → **`ContextDeliveryMode.LIVE_CONTEXT_APPEND`**（映射 L2 `ContextInjectionPolicy.LIVE_APPEND`）；
  - 官方对单次 append 硬限 500 tokens，且要求必传 `delegation_id`（会话级全局注入显式传 `JSONObject.NULL`）。`OpenAiLiveProtocol` 在编码层内置 `MAX_LIVE_APPEND_TOKENS = 480`（按 CJK 1.0 token / ASCII 0.35 token 保守上界估算并截断），彻底杜绝超长文本触发 `BAD_REQUEST`。
- **静默帧过滤与有界静默窗**：由于连续全双工通道持续下发数字静音/底噪帧且无 `response.done`，`RealtimeInboundRouter` 通过 `hasAudiblePcm16Energy`（`peak >= 280 && rms >= 85.0`）过滤静音帧，并以 `LIVE_INTERRUPT_SUPPRESS_WINDOW_MS (1800ms)` / `LIVE_AMBIENT_SUPPRESS_WINDOW_MS (2000ms)` 有界静默窗防止状态机永久锁死。

#### 4. 阿里云百炼 Qwen Omni-Realtime（`QWEN`：`qwen3.8/3.5/3-omni-*`）
- **端点与握手**：`wss://{host}/api-ws/v1/realtime?model={model}`（自动剥离用户误配的 `/compatible-mode/v1` 等后缀）；等待 `session.updated` 放行音频/图片，并在 `RealtimeWebSocketLink` 内置 `QWEN_HANDSHAKE_FALLBACK_MILLIS = 1500ms` 兼容超时兜底。
- **Session 与工具 Schema 差异**：
  - 上行默认 **16kHz PCM16**（`qwenEncodingName`: `pcm` / `pcmu` / `pcma`），下行 24kHz PCM16，默认音色 `Tina`，默认转写 `qwen3-asr-flash-realtime`；
  - `modalities`（默认 `["text","audio"]`）、`voice`、`turn_detection`、`input_audio_transcription` 均位于 **`session` 顶层**，同时附带 `audio.input/output.format`（字段名为 `sample_rate` 而非 OpenAI 的 `rate`）及可选 `translation.target_language`；
  - **工具声明采用嵌套 Schema**：`{"type":"function", "function":{"name":..., "description":..., "parameters":...}}`（与 OpenAI/Grok 扁平结构完全不同）；
  - **同响应双文本通道去重**：因 `modalities` 同时包含 `text` 与 `audio`，网关可能同时下发 `response.audio_transcript.delta` 与 `response.text.delta`，`RealtimeWebSocketLink` 以 `activeTextResponseId` + `TextChannel` 锁死先到通道，杜绝双倍叠字。
- **VAD 语义与 `ALWAYS_AUTO` 约束**：
  - `YoRealtimeTurnDetection.Qwen` 支持 `server_vad` / `semantic_vad` / `semantic_vad_ec`（`qwen3.8-omni-*` 在允许打断且非低激进时优先 `semantic_vad_ec`，`qwen3.5-omni-*` 用 `semantic_vad`，早期 `qwen3-omni-*` 回退 `server_vad`）；
  - `threshold` 合法区间为 **`[-1.0, 1.0]`**（负值更灵敏），`silence_duration_ms ∈ [200, 6000]`，`idle_timeout_ms ∈ [5000, 30000]`；
  - **官方协议不存在 `create_response: false` 与 `interrupt_response`**：只要开启 VAD，服务端断句提交音频即必定自动排队生成回复 → **`ServerVadAutoResponse.ALWAYS_AUTO`**；
  - VAD 模式下服务端忽略 `input_audio_buffer.clear`，且有未提交音频时不允许原地切换 `turn_detection`（`RealtimeWebSocketLink` 自动跳过 VAD 下冗余 clear，并在 `supportsLiveUpdate` 返回 `false` 时触发带历史无损重连，或延迟冲刷 `pendingTurnDetectionUpdate`）。
- **图像通道硬限制与单源接地**：
  - 图像帧协议为 `{"type":"input_image_buffer.append","image":"<base64>"}`；
  - **帧大小硬红线**：DashScope WebSocket 单帧硬上限 262,144 字节（256KB），计入 Base64 4/3 膨胀与 JSON 信封后，原始 JPEG 严格封顶 **`QWEN_MAX_IMAGE_BYTES = 180KB`**（否则触发 WebSocket `1009` 超限断连）；
  - **前置音频引子帧约束**：每次 `commit` / `clear` 后，调用 `input_image_buffer.append` 前必须已存在至少一帧音频（`RealtimeWebSocketLink` 兜底补发 100ms 静音 PCM16）；
  - **根本语义限制**：`input_image_buffer.append` **仅绑定到下一次音频提交（`input_audio_buffer.commit` 或下一次 VAD 断句），永远无法绑定到当前在途的 `function_call_output`** → **`ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER`** → **`ToolImageDeliveryPolicy.GROUNDED_TEXT_FALLBACK`**。因此 Qwen 工具回传图像必须先经 `ToolImageVisualGrounder` 接地，**绝不发送悬空 `input_image_buffer`**。
- **回复触发格式**：`response.create` 必须显式携带 `response.modalities`（默认 `["text","audio"]`），系统指令注入走 `conversation.item.create` + `response.create` → **`ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE`**（映射 L2 `ContextInjectionPolicy.SYSTEM_ITEM_THEN_CREATE`）。

#### 5. Google Gemini Multimodal Live（`GEMINI_LIVE`：`BidiGenerateContent`）
- **端点与握手**：
  - `wss://{host}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key={apiKey}`，同时携带 `x-goog-api-key` 握手头；
  - 支持 Text 帧与 UTF-8 Binary 帧双解码（`onBinaryFrame` 委托 `onTextFrame`）；
  - `onOpen` 首发 `setup`（模型名自动补齐 `models/` 前缀，`generationConfig.responseModalities` 大写 `["AUDIO"]`、`speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName`、`systemInstruction`、`tools[].functionDeclarations[]`、`inputAudioTranscription: {}`、`outputAudioTranscription: {}`），等待 **`setupComplete`** 放行音频。
- **VAD、活动处理与手动模式**：
  - 默认开启 `realtimeInputConfig.automaticActivityDetection`（支持进一步配置 `activityHandling` 如 `START_OF_ACTIVITY_INTERRUPTS` / `NO_INTERRUPTION` 与 `turnCoverage`），断句即自动回复 → **`ServerVadAutoResponse.ALWAYS_AUTO`**；
  - 当 `turnDetection` 为 `YoRealtimeTurnDetection.Disabled` 时，`setup` 下发 `realtimeInputConfig.automaticActivityDetection.disabled = true`，上行首帧音频前自动前置 `realtimeInput.activityStart`，提交时发送 `realtimeInput.activityEnd`。
- **长会话稳定性与换轨续传**：
  - `setup` 默认启用 **`contextWindowCompression: {"slidingWindow": {}}`**，消除纯音频 15 分钟 / 音视频 2 分钟硬时限导致的非预期断连；
  - 完整解析服务端 `sessionResumptionUpdate`（`newHandle` / `resumable` → 持久化至 `LogicalSessionController.resumptionHandle`）与 `goAway`（`timeLeft` → `RealtimeRunner` 触发回合排空后无感换轨重连并带入 `setup.sessionResumption.handle`）；
  - 预留 `setup.proactivity: {"proactiveAudio": true}` 扩展钩子，未来可与 `AmbientCoreArbiter` 联动实现模型侧主动静默过滤。
- **多模态与工具契约**：
  - 上行音频 `realtimeInput.audio`（16kHz `audio/pcm;rate=16000`），视频/图像帧 `realtimeInput.video`（`inlineData`, `GEMINI_MAX_IMAGE_BYTES = 2MB`）→ **`ImageWireBinding.REALTIME_MEDIA_STREAM`** → **`ToolImageDeliveryPolicy.INLINE_ATTACH`**；
  - 工具回写走 `toolResponse.functionResponses[]`（自动回填 `toolCallNames` 映射的 `name` 并支持 `toolCallCancellation` 清理）；由于 Gemini 收到 `toolResponse` 会自动续播回复，`RealtimeWebSocketLink` 自动跳过紧随其后的冗余空 `CreateResponse`；
  - 文本与单轮指令注入走 `clientContent.turns` + `turnComplete: true` → **`ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE`**；
  - 下行单帧 `serverContent` 可能同时携带 `inputTranscription`、`modelTurn.parts`（过滤 `thought: true` 思考段）、`outputTranscription`、`interrupted`、`turnComplete`，统一经 `InboundAction.EmitAll` 保持严格因果序。

#### 6. xAI Grok Voice Agent（`XAI_GROK`：`wss://api.x.ai/v1/realtime`）
- **端点与认证**：`wss://api.x.ai/v1/realtime`，仅携带 `Authorization: Bearer <key>`，**严禁附带 `OpenAI-Beta` 握手头**（携带会触发协议校验拒绝或路由偏差）。
- **混合型 Session Schema（顶层 + 嵌套并存）**：
  - 顶层字段：`voice`（如 `Ara` / `Rex` / `Sal` / `Eve` / `Leo`）、`instructions`、`turn_detection`、扁平 `tools`（`{type:"function", name, description, parameters}`）；
  - 嵌套音频结构：`audio.input.format`（`{type:"audio/pcm", rate:24000}`）、`audio.output.format`、以及 **`audio.input.transcription: {"model":"grok-transcribe"}`**；
  - 收到 `session.created` 后下发 `session.update`，等待 `session.updated` 放行音频。
- **VAD 与工具能力**：
  - `turn_detection` 仅支持 **`server_vad`**（不支持 GA `semantic_vad` 与 `create_response: false`），服务端断句即自动触发回复 → **`ServerVadAutoResponse.ALWAYS_AUTO`**；
  - 支持标准 Realtime Function Calling 与 `response.create.response.instructions` 单轮指令覆写 → **`ContextDeliveryMode.PER_TURN_INSTRUCTIONS`**。
- **累积型输入转写差分编码（`.updated` Diff Decoding）**：
  - 与 OpenAI 发送增量 `conversation.item.input_audio_transcription.delta` 不同，Grok Voice Agent 会发送累积快照事件 **`conversation.item.input_audio_transcription.updated`**（每次携带当前 `item_id` 的完整累积文本）。
  - 协议层按 `item_id` 缓存上一次累积前缀并计算增量差分：若新快照以前缀开头则仅发射新增后缀作为 `UserTranscriptDelta`；若 ASR 回溯改写前缀则安全发射完整修订或等待 `.completed` 定稿，彻底杜绝字幕重复叠加。
- **纯音频视觉降级（零内核改动获益）**：
  - Grok Voice Agent WebSocket 为原生 Speech-to-Speech 纯音频通道，不支持实时图像帧 → **`ImageWireBinding.NONE`**（`maxImagePayloadBytes = 0`）→ **`ToolImageDeliveryPolicy.GROUNDED_TEXT_FALLBACK`**；
  - 当用户通过 Grok 语音调用 `get_camera_image` 时，内核无需任何特殊判断，自动经 `ToolImageVisualGrounder` 用快 VLM 槽位提取视觉描述与原样 OCR 并回填 `function_call_output`，使纯语音模型同样具备高精度“看图说话”能力。

---

## 3. 国内与企业生态扩展蓝图（零内核改动接入新厂商）

得益于 `RealtimeWireProtocol`（L0 编解码隔离）与 `RealtimeProtocolProfile`（L2 声明式画像隔离），接入任何新的国内或企业实时多模态模型只需在 **`:lib_ai` 新增 1 个 `YoRealtimeDialect` 枚举值 + 1 个 `RealtimeWireProtocol` 实现类 + 在 `YoRealtimeCapabilities.forDialectAndModel` 注册三元组**，**`:biz_agent` 内核代码改动量为 0**。

### 3.1 四大扩展生态三元组映射总览

| 目标生态 | WebSocket 端点与鉴权 | 核心线协议特征 | `ServerVadAutoResponse` | `ImageWireBinding` | `ContextDeliveryMode` | 推导出 L2 `ToolImageDeliveryPolicy` | `:biz_agent` 改动 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **Azure OpenAI Realtime (GA & Preview)** | `wss://{resource}.openai.azure.com/openai/v1/realtime?model={deployment}`（GA）或 `/openai/realtime?api-version=...&deployment={deployment}`（Preview）<br/>鉴权：`api-key: <key>`（或 Entra ID `Authorization: Bearer`） | GA 与 `OpenAiRealtimeGaProtocol` 线格式一致；Preview 与 `OpenAiRealtimeBetaProtocol` 线格式一致；差异仅在 URL 拼接、`api-key` 握手头与部署名 query 参数 | **`SUPPRESSIBLE`** | **`CONVERSATION_ITEM`** (4MB) | **`PER_TURN_INSTRUCTIONS`** | **`INLINE_ATTACH`** | **0 行** |
| **智谱 GLM-Realtime** | `wss://open.bigmodel.cn/api/paas/v4/realtime`<br/>鉴权：`Authorization: Bearer <jwt_or_key>` | OpenAI-like JSON WS；`session.update` 扩展 `beta_fields.chat_mode: "audio" \| "video"`、`tts_source`、`auto_search`；视频帧事件为 `input_audio_buffer.append_video_frame`（JPEG Base64）；服务端 VAD 断句即自动回复，无 `create_response=false` | **`ALWAYS_AUTO`** | **`REALTIME_MEDIA_STREAM`**（`video` 模式下连续帧流，或非 `video` 模式降级 `NONE`） | **`SYSTEM_MESSAGE_THEN_CREATE`** | `video` 模式 **`INLINE_ATTACH`** / `audio` 模式 **`GROUNDED_TEXT_FALLBACK`** | **0 行** |
| **阶跃星辰 StepFun Realtime (`step-1o-audio` / `step-audio-2`)** | `wss://api.stepfun.com/v1/realtime?model=step-1o-audio`（或 `step-audio-2`）<br/>鉴权：`Authorization: Bearer <key>` | 高度兼容 OpenAI Realtime JSON 事件族（`session.created/update/updated`、`input_audio_buffer.*`、`response.*`）；原生语音通道不承载实时图像帧，部分版本 VAD 强制自动回复 | **`ALWAYS_AUTO`**（若新版本验证支持 `create_response=false` 可无缝切至 `SUPPRESSIBLE`） | **`NONE`** (0 bytes) | **`PER_TURN_INSTRUCTIONS`** | **`GROUNDED_TEXT_FALLBACK`** | **0 行** |
| **火山引擎豆包实时对话 (`ByteDance Doubao Realtime`)** | `wss://openspeech.bytedance.com/api/v3/realtime/dialogue`<br/>鉴权：`X-Api-App-ID`、`X-Api-Access-Key`、`X-Api-Resource-Id`、`X-Api-App-Key`、`X-Api-Connect-Id` | **非 JSON 文本帧，采用自定义二进制协议**：4 字节固定 Header（协议版本、Header 大小、消息类型、序列化方式 JSON/Raw、压缩方式 Gzip/None）+ Event ID + Session ID + Payload 长度 + Gzip/JSON 或原始 PCM 载荷；`RealtimeWireProtocol` 已有 `onBinaryFrame(byte[], YoRealtimeConfig)` 与多帧编解码扩展点，可独立实现 `DoubaoBinaryRealtimeProtocol` 而不改动上层任何契约 | **`ALWAYS_AUTO`** | **`NONE`**（纯语音对话端点；若后续开放多模态视觉帧端点可切换为 `REALTIME_MEDIA_STREAM`） | **`SYSTEM_MESSAGE_THEN_CREATE`**（映射至 `ChatTextQuery` / `SayHello` 二进制事件） | **`GROUNDED_TEXT_FALLBACK`** | **0 行** |

### 3.2 二进制帧协议接入说明（以火山引擎豆包为例）

`RealtimeWireProtocol` 在设计之初即预留了与 JSON 文本协议解耦的二进制通道扩展能力：
1. **下行二进制解码**：`RealtimeWebSocketLink.socketListener.onBinaryMessage` 直接路由至 `RealtimeWireProtocol.onBinaryFrame(byte[] payload, YoRealtimeConfig config)`。`DoubaoBinaryRealtimeProtocol` 在此处完成 4 字节 Header 解包 → Gzip 解压 → 按 Event ID 分发（如 `StartSession` 回执映射为 `InboundAction.Handshake`，TTS PCM 音频帧直接零拷贝包装为 `YoRealtimeOutput.AssistantAudio`，ASR/TTS 文本映射为 `UserTranscriptDelta` / `AssistantText`，`ChatEnded` 映射为 `ResponseDone`）。
2. **上行二进制编码**：只需在 `RealtimeWireProtocol` 增补可选 `encodeBinaryFrame` / `encodeBinaryInput` 默认方法并在 `RealtimeWebSocketLink` 调用 `AiWebSocket.sendBinary(byte[])`，即可把 `YoRealtimeInput.Audio`、`Cancel`、`TextMessage` 编码为豆包二进制帧；而向上的 `YoRealtimeOutput`、`YoRealtimeCapabilities`、`RealtimeProtocolProfile` 与全部 `:biz_agent` 状态机**完全不变**。

---

## 4. 核心状态机不变式与时序图（彻底根治竞态与幻觉）

所有实时协议共享以下两条核心并发不变式，由 `RealtimeRunner`、`RealtimeInboundRouter`、`RealtimeToolExecutionHandler`、`AmbientObservationController` 与 `ActiveResponseLedger` 协同强制执行。

### 4.1 不变式一：`ALWAYS_AUTO` 双路径单回复升格状态机（零重复 `response.create`）

在 `AMBIENT_COMPANION` 静默陪伴模式下，当底层协议的 `vadAutoResponsePolicy == ALWAYS_AUTO`（Qwen Omni-Realtime / Gemini Live / xAI Grok / GLM-Realtime / 豆包）时，服务端 VAD 断句后**必然自动排队且发射 1 条回复**。此时客户端同时在进行 `AmbientCoreArbiter` 核心语义仲裁，存在两条完全不同的竞争时序：

- **快速路径（Stage-A Adopt，仲裁先于服务端自动回复到达）**：
  1. `onInputCommitted(itemId)` 记录 `ambientController.trackCommittedAmbientItem(itemId)`（复位 `autoResponseCancelledForLastCommit = false`）；
  2. `onUserTranscriptDone(transcript, itemId)` 触发 `AmbientCoreArbiter`；
  3. 仲裁快速判定 `Promote`（如显式直接呼唤/指令），此时 `ambientController.hasPendingServerAutoResponseFor(itemId) == true`；
  4. `RealtimeRunner` 执行 `ambientController.markPromoted(true)` 并进入 `THINKING_FAST`，**直接接管服务端在途自动回复，绝不发送第二条 `response.create`**。
- **慢速路径（Stage-B Post-Cancel Re-issue，服务端自动回复先于仲裁结果到达）**：
  1. 服务端自动回复 `onResponseCreated("resp_auto")` 到达时，会话仍处于 `isSilentAmbientObservation() == true`；
  2. `RealtimeInboundRouter` 立刻执行 `ambientController.markAutoResponseCancelled()`（置 `autoResponseCancelledForLastCommit = true`）、标记 `ActiveResponseLedger` 为 `SUPPRESSED_AMBIENT`，并发送 `response.cancel` 静默取消；
  3. 随后慢路径仲裁返回 `Promote`，此时 `hasPendingServerAutoResponseFor(itemId) == false`；
  4. `RealtimeRunner` 发送**唯一一次** `response.create`（附带 `promote.responseDirective()` 能力协商），绝不丢失回复也绝不双发。
- **丢弃路径（Drop）**：若仲裁判定环境路人声无关，直接 `deleteConversationItem(itemId)` 清理远端污染条目（不支持手动删除的协议写入有界 256-entry LRU 本地抑制集 `suppressedItemIds`）。

```mermaid
sequenceDiagram
    autonumber
    participant Server as "Realtime Server (ALWAYS_AUTO)"
    participant Router as "RealtimeInboundRouter"
    participant AmbCtrl as "AmbientObservationController"
    participant Runner as "RealtimeRunner"
    participant Arbiter as "AmbientCoreArbiter"

    Server->>Router: input_audio_buffer.committed(item_u1)
    Router->>AmbCtrl: trackCommittedAmbientItem("item_u1") [cancelled=false]
    Server->>Router: user_transcript.done(text, "item_u1")
    Router->>Runner: onSilentAmbientTranscriptCompleted(text, "item_u1")
    Runner->>Arbiter: evaluate(text)

    alt "Stage-A Fast Path: 仲裁先于 resp_auto 放行 (Adopt)"
        Arbiter-->>Runner: Decision.Promote(urgency, reason)
        Runner->>AmbCtrl: hasPendingServerAutoResponseFor("item_u1") == true
        Runner->>AmbCtrl: markPromoted(true)
        Note over Runner: 直接接管服务端在途自动回复, 严禁发送重复 response.create
        Server->>Router: response.created("resp_auto")
        Note over Router: isSilentAmbientObservation() == false -> 正常放行
        Router->>Server: (无重复 createResponse, 单一回复正常播报)
    else "Stage-B Slow Path: resp_auto 先于仲裁到达 (Cancel then Re-issue)"
        Server->>Router: response.created("resp_auto")
        Note over Router: 仍处于 isSilentAmbientObservation() == true
        Router->>AmbCtrl: markAutoResponseCancelled() [cancelled=true]
        Router->>Server: response.cancel
        Server->>Router: response.done(status="cancelled")
        Arbiter-->>Runner: Decision.Promote(urgency, reason)
        Runner->>AmbCtrl: hasPendingServerAutoResponseFor("item_u1") == false
        Runner->>AmbCtrl: markPromoted(true)
        Runner->>Server: response.create (唯一一次合法补发)
        Server->>Router: response.created("resp_promoted")
    else "Drop Path: 环境路人对话静默丢弃"
        Arbiter-->>Runner: Decision.Drop(reason)
        Runner->>Server: conversation.item.delete("item_u1")
    end
```

### 4.2 不变式二：在途工具响应围栏与单源视觉接地时序（根治 Qwen 天花板空调双 `"登机口是B12"` 竞态）

**历史根因复盘**：在早期未建立声明式协议画像前，Qwen Omni-Realtime 在真实设备上出现过典型的复合竞态故障——用户看着天花板空调问“帮我看看前面这张登机牌是哪个登机口”：
1. 静默升格与 Qwen `ALWAYS_AUTO` 叠加发出了双份响应：Response #1 触发了 `get_camera_image`，而服务端队列里紧接着排出的 Response #2 在工具尚在执行时抢先开始胡编 `"登机口是B12"`；
2. 同时 `input_image_buffer.append` 仅绑定下一次音频提交而非当前 `function_call_output`，导致工具拍回的天花板空调图根本未被当前回复看见，模型二次编造 `"登机口是B12"`。

**当前架构级三层根治链路（构造即免疫）**：
1. **第一道围栏（升格单回复）**：`ALWAYS_AUTO` 快速升格采用 Stage-A Adopt，不产生多余的 `response.create`；
2. **第二道围栏（在途工具响应围栏）**：即使服务端或网络抖动在 `toolBridge.hasInFlightTools() || hasActiveDelegations()` 期间推来任何未授权 `response.created`（如 `resp_unsolicited`），`RealtimeInboundRouter` 立即将其置为 `SUPPRESSED_AMBIENT` 并发送 `response.cancel`，同时拦截所有关联的 `onAudioDelta` / `onAssistantTranscriptDelta` / `onAssistantTranscriptDone`（严禁落盘）；当该被取消响应的 `response.done` 返回时，仅执行 `responseLedger.clearAfterResponseDone()`，**绝不破坏正在等待工具续播的正常围栏**；
3. **第三道围栏（工具图像单一真源）**：当 `toolImageDeliveryPolicy == GROUNDED_TEXT_FALLBACK` 时，`RealtimeToolExecutionHandler` 在工具保持 in-flight 状态期间把**工具返回的同一份原始字节**交给 `ToolImageVisualGrounder`（经快 VLM 槽位 `ReasoningConfig.DISABLED` 提取 `scene` + 原样 `visible_text` + `key_details`），附加严格不符诚实性规则（`"If visual_grounding does NOT show what the user asked about... NEVER invent or guess"`）写入 `function_call_output`，**绝不发送悬空 `input_image_buffer`**，最终再触发唯一一次工具续播 `response.create`。

```mermaid
sequenceDiagram
    autonumber
    participant User as "User + Camera Tool"
    participant Server as "Qwen / Grok Server (ALWAYS_AUTO + GROUNDED_TEXT_FALLBACK)"
    participant Router as "RealtimeInboundRouter + ActiveResponseLedger"
    participant ToolH as "RealtimeToolExecutionHandler"
    participant VLM as "ToolImageVisualGrounder (HTTP Fast VLM)"

    User->>Server: 语音: "帮我看看前面这张登机牌是哪个登机口"
    Server->>Router: committed("item_u1") + transcript + Stage-A Adopt (0 extra createResponse)
    Server->>Router: response.created("resp_1")
    Server->>Router: function_call("call_1", "get_camera_image", "{}")
    Router->>ToolH: handleToolCall("call_1")
    ToolH->>ToolH: toolBridge.onToolStarted("call_1") + 挂起看门狗
    Server->>Router: response.done("resp_1")
    Router->>Router: responseLedger.markToolBatchResponseDone() (保持 THINKING)

    rect rgb(255, 240, 240)
        Note over Server,Router: 异常竞态注入: 工具在途期间服务端抢先下发未授权响应
        Server->>Router: response.created("resp_unsolicited")
        Router->>Router: hasInFlightTools() == true -> markDisposed(SUPPRESSED_AMBIENT)
        Router->>Server: response.cancel
        Server->>Router: assistant_transcript_done("登机牌上的登机口是B12。")
        Note over Router: 拦截并丢弃, 严禁写入会话历史与音频播放
        Server->>Router: response.done("resp_unsolicited", status="cancelled")
        Router->>Router: clearAfterResponseDone() (不破坏正常工具续播态)
    end

    User-->>ToolH: ToolOutcome.Respond(images=[CEILING_AC_JPEG])
    Note over ToolH: ToolImageDeliveryPolicy == GROUNDED_TEXT_FALLBACK
    ToolH->>VLM: groundAsync(CEILING_AC_JPEG, userHint)
    Note over ToolH: 工具继续保持 in-flight, UI 缩略图立刻展示 CEILING_AC_JPEG
    VLM-->>ToolH: GroundingResult(scene="ceiling AC unit", visible_text=[], key_details="no boarding pass")
    ToolH->>ToolH: annotateGroundedVisualResult(visual_grounding + grounding_rule)
    ToolH->>Server: function_call_output("call_1", groundedJson) [零 input_image_buffer]
    ToolH->>Server: response.create (唯一一次工具续播)

    Server->>Router: response.created("resp_2")
    Server->>Router: assistant_transcript_done("画面里只有天花板空调，没有看到登机牌。")
    Server->>Router: response.done("resp_2")
    Note over Router: 会话历史仅落盘 1 条诚实回复, 与工具卡缩略图 100% 单源一致
```

### 4.3 播报排空期重复响应围栏与长会话环境帧隔离

除上述两条主不变式外，内核还强制保障以下两条稳定不变式：
1. **播报排空期去重围栏**：当合法回复（含 `DeliverProactiveCompanion` 主动耳语）的 `response.done` 已到达但 `AudioOutputSink.isPlaying()` 仍在排空播报（`DRAINING_PLAYBACK`）时，若服务端排队推来重复 `response.created`，`RealtimeInboundRouter` 立即取消该重复响应并阻止其 `response.done` 提前结束正在进行的音频排空。
2. **环境帧通道隔离不变式**：在 `AMBIENT_COMPANION` 模式或任何 `toolImageDeliveryPolicy != INLINE_ATTACH` 的通道上，`RealtimeRunner.onPerceivedMediaFrame` 严禁将连续环境帧灌入实时 WebSocket；所有持续环境画面统一由 `MediaPerceptionHub.observerHook` → `ContinuousVisualObserver` → `RollingSceneBuffer` 承载，从根源消除陈旧环境帧污染实时上下文与图文错位。

---

## 5. 验收门禁与验证矩阵

所有协议适配与内核状态机不变式必须同时通过 **JVM 确定性单测**、**Gradle 编译期架构门禁** 与 **真机端到端回归** 三重验证，任一红灯即阻断合入。

### 5.1 自动化单元测试矩阵（`:lib_ai` + `:biz_agent`）

| 模块 | 测试类 | 核心覆盖点与断言不变式 |
| --- | --- | --- |
| **`:lib_ai`** | `RealtimeVendorProtocolMatrixTest` | ① 覆盖全部 6 大方言（`OPENAI_GA` / `OPENAI_BETA` / `OPENAI_LIVE` / `QWEN` / `GEMINI_LIVE` / `XAI_GROK`）的 `YoRealtimeDialect.infer` 与 `YoRealtimeCapabilities.resolve`；<br>② 验证 OpenAI GA `truncation.retention_ratio=0.8`、nested `audio.input/output`、`create_response=false`；<br>③ 验证 OpenAI Beta `OpenAI-Beta: realtime=v1` 与扁平 Schema；<br>④ 验证 OpenAI Live `/v1/live/sessions`、`session.start`、`delegation.client` 与 `480` token append 裁剪；<br>⑤ 验证 Qwen `/api-ws/v1/realtime`、nested `tools[].function`、`threshold [-1,1]`、`input_image_buffer.append` 180KB 预算与 100ms 静音引子帧、`response.create.response.modalities`；<br>⑥ 验证 Gemini Live `setup`、`contextWindowCompression.slidingWindow`、`realtimeInput.video`、`toolResponse.functionResponses`、`sessionResumptionUpdate` + `goAway`；<br>⑦ 验证 xAI Grok 无 `OpenAI-Beta` 头、`grok-transcribe`、`server_vad` 与 `.updated` 累积转写差分还原 |
| **`:lib_ai`** | `OpenAiLiveAndRealtimeIsolationTest`、`GeminiLiveProtocolTest`、`QwenRealtimeEndpointTest`、`TurnDetectionDialectTest`、`ProtocolParityAndErrorHardeningTest`、`RealtimeWebSocketLinkTest` | 回归验证协议隔离、密封 `YoRealtimeTurnDetection` 构造期校验、同响应双文本通道去重、单活 `response.create` 缓冲与错误码映射 |
| **`:biz_agent`** | `RealtimeToolGroundingAndSingleSourceTest` | ① `nonInlineImageChannelGroundsExactToolImageBytesIntoFunctionCallOutput`：验证非内联图协议自动走 `ToolImageVisualGrounder` 对精确工具字节接地，零 `sendToolOutputWithImages` / 零悬空 `sendImage`，且 UI 缩略图 ≡ 接地字节；<br>② `proactiveWhisperBindsExactTriggerImageAndCancelsDuplicateResponseDuringPlaybackDrain`：验证主动耳语单源绑定触发图、使用 `MessageOrigin.PROACTIVE_COMPANION` 且排空期取消重复响应；<br>③ `qwenAutoVadPromotionSkipsDuplicateCreateResponseAndBlocksUnsolicitedResponseWhileToolInFlight`：完整复现并证明 `ALWAYS_AUTO` Stage-A Adopt 零重复 `response.create` + 工具在途取消 `"登机口是B12"` 抢答 + 仅落盘 1 条诚实天花板空调回复 |
| **`:biz_agent`** | `LibAiModelGatewayBridgeTest`、`RealtimeOrthogonalStateMachineTest`、`RealtimeDualLoopAndProactivityTest`、`ToolArchitectureAndSingleTurnTest`、`RealtimeWave2ArchitectureTest` | 验证 `LibAiModelGateway.toProtocolProfile` 全量投影、四大 HTTP 协议桥接（`CHAT_COMPLETIONS` / `RESPONSES` / `MESSAGES` / `GEMINI_GENERATE_CONTENT`）、双脑协同、GoAway 排空换轨与正交状态机 |

### 5.2 Gradle 编译期架构门禁（`preBuild` + `check` 强制拦截）

| 模块 | 门禁任务 | 保护的架构边界 |
| --- | --- | --- |
| **`:lib_ai`** | `checkLibAiPublicBoundary`、`checkLibAiNoOkHttp`、`checkLibAiProviderBoundary`、`checkLibAiLogSeam`、`checkNoStrayLogging`、`checkLibAiNoBusinessTerms` | 确保 `:lib_ai` 保持纯粹 AI 协议 SDK，零 `biz_agent` / `YoBot` / 设备词泄漏，对外不暴露 OkHttp/internal |
| **`:biz_agent`** | `checkBizAgentCorePureJava`、`checkBizAgentPublicBoundary`、`checkBizAgentEncapsulation`、`checkBizAgentFeatureIsolation`、`checkBizAgentNoDeviceTerms`、`checkBizAgentNoPluginLeaksInKernel`、`checkBizAgentPerceptionDecoupling`、`checkBizAgentEngineIsolation`、`checkBizAgentLogSeam`、`checkBizAgentExplicitImports` | 确保 `RealtimeProtocolProfile` 与 `internal/kernel/realtime/**` 100% 纯 Java 21、零 `lib_ai` / Android / 设备 / 品牌 / 宿主工具名泄漏 |
| **`:app`** | `checkAppYoBotIsolation` 及全量域边界门禁 | 确保宿主适配层仅在装配根桥接，UI 与 Domain 零协议底层耦合 |

### 5.3 真机端到端验收矩阵（Moto 手机 + AI 吊坠 COM37）

| 场景编号 | 验证目标与协议组合 | 真机操作步骤 | 强判定通过标准（Logcat + UI + 听感） |
| --- | --- | --- | --- |
| **E2E-01** | **Qwen `ALWAYS_AUTO` + `GROUNDED_TEXT_FALLBACK` 单源看图（反幻觉回归）** | 连接 Moto + COM37 吊坠开启持续图像流（5s/帧），摄像头对准天花板空调，进入 `AMBIENT_COMPANION` 模式，口语提问：“帮我看看前面这张登机牌是哪个登机口” | ① Logcat 命中 `adopting in-flight server auto-VAD response`，仅出现 1 次工具续播 `response.create`；<br>② 若期间出现抢答，命中 `Cancelled unsolicited response arriving while tools/delegations in flight`；<br>③ `ToolImageVisualGrounder` 耗时 < 2s 且零 `input_image_buffer.append` 发送；<br>④ 播报与字幕仅 1 条且如实说明看到天花板空调、未见登机牌，绝无编造登机口；<br>⑤ 工具卡缩略图与所描述画面 100% 一致 |
| **E2E-02** | **Qwen `GROUNDED_TEXT_FALLBACK` 高精度 OCR 与显式存图解耦** | 吊坠摄像头正对含清晰数字/登机口/价格标签的实物，口语提问读取具体数字，随后再单独口语指令“把刚才这张拍下来存到相册” | ① 首次提问触发 `get_camera_image`，精确念出 OCR 数字，手机相册**零新增文件**；<br>② 二次明确存图指令触发 `save_image_to_album`（引用同会话 `image_ref_id`），`Pictures/GGEC` 落盘与工具卡缩略图完全同一帧 |
| **E2E-03** | **OpenAI Realtime GA (`SUPPRESSIBLE` + `INLINE_ATTACH` + `retention_ratio=0.8`)** | 切换至 `gpt-realtime` / `gpt-realtime-mini`，在 `AMBIENT_COMPANION` 旁白路人闲聊 3 句后再直接指令看图提问，并持续运行 > 10 分钟 | ① `session.update` 含 `type="realtime"`、`create_response=false`、`truncation.retention_ratio=0.8`；<br>② 旁白闲聊零语音误触发且远端条目被 `conversation.item.delete` 清理；<br>③ 工具看图直接走 `function_call_output` + `conversation.item.create(input_image)` 内联交付，无冗余 VLM 接地调用；<br>④ 长会话无上下文爆窗断连 |
| **E2E-04** | **Gemini Live (`REALTIME_MEDIA_STREAM` + `slidingWindow` + `GoAway` 换轨)** | 切换至 `GEMINI_LIVE` 模型，连续语音交互并触发工具看图与长时间会话保活 | ① `setup` 含 `contextWindowCompression.slidingWindow` 与 `sessionResumption`；<br>② 工具回传走 `toolResponse.functionResponses` + `realtimeInput.video`，无多余空 `clientContent.turnComplete`；<br>③ 收到 `sessionResumptionUpdate` 后句柄持久化，模拟/触发 `goAway` 时等待当前回合播报排空后无感换轨续传 |
| **E2E-05** | **OpenAI Live Sessions (`NATIVE_FULL_DUPLEX` + `BACKEND_DELEGATION`)** | 切换至 `gpt-live-*`，连续打断插话并触发需要看图/查工具的复杂指令 | ① 握手走 `/v1/live/sessions` + `session.start` → `session.started`；<br>② 静音底噪帧不误触发 `SPEAKING` 状态；<br>③ 服务端 `session.delegation.created` 经宿主 Harness 执行完后通过 `session.commentary.append`（≤ 480 tokens）自然播报，重连历史走 `session.thinking.append` 静默回注不复述 |
| **E2E-06** | **xAI Grok Voice Agent (`ALWAYS_AUTO` + `ImageWireBinding.NONE` + `.updated` Diff)** | 切换至 `api.x.ai` Grok Voice 模型，进行语音对话与摄像头工具看图 | ① 握手无 `OpenAI-Beta` 头，配置 `audio.input.transcription.model="grok-transcribe"`；<br>② 实时字幕平滑递增无重复叠字；<br>③ 调用 `get_camera_image` 自动触发 `GROUNDED_TEXT_FALLBACK` 经快 VLM 接地，纯音频模型精准描述实时画面 |
| **E2E-07** | **主动陪伴耳语 + 排空期防重 + 断网/静音恢复** | 在 `AMBIENT_COMPANION` 灵敏度 `BALANCED` 下，吊坠前展示明确安全/场景变化触发主动提醒，并在播报中验证重复帧屏蔽与手势/语音打断 | ① 主动提醒在实时字幕以「主动提醒」标识（`PROACTIVE_COMPANION`）单源呈现并绑定触发原图，文本会话不重复落盘；<br>② 播报排空期到达的重复响应被立即取消且不中断当前音频；<br>③ 语音打断立即清空播放缓冲并干净恢复下一轮对话 |
