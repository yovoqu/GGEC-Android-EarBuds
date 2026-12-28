# 引擎 08：Model Provider（`:lib_ai` 多厂商协议栈与 `ModelGatewayPort` 统一适配）

> **所属层**：L1-A AI SDK（`:lib_ai` 共 277 个文件）+ L1-B 平台桥接层（`:biz_agent/internal/android/model`）  
> **对标标杆**：OpenAI（`Responses API` + `Chat Completions` + `Realtime GA / Live`）、Anthropic（`Messages API` + Extended Thinking + `cache_control` Prompt Caching + `count_tokens`）、Google Gemini（`streamGenerateContent` + `thinkingConfig`/`thinkingLevel` + `cachedContents` + `BidiGenerateContent` Gemini Live `sessionResumptionUpdate`/`goAway`）

---

## 一、现状源码审查与核心缺陷诊断

对 `:lib_ai`（277 个文件）和 `:biz_agent/internal/android/model/`（4 个桥接类）进行全量交叉审计后发现一个极其突出的现象：**`:lib_ai` 底层本身做得相当厚实，但既缺失 Google Gemini 全家桶，又在 `LibAiModelGateway` 桥接层严重“漏水”，把 `:lib_ai` 已经写好的大量高级能力全部丢弃了！**

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `lib_ai/.../YoPlatformCatalog.java`, `YoProtocol.java`, `YoRealtimeDialect.java` | **完全缺失 Google Gemini 厂商适配**：`YoProtocol` 只有 `CHAT_COMPLETIONS` / `RESPONSES` / `MESSAGES`；`YoRealtimeDialect` 只有 `OPENAI_BETA` / `OPENAI_GA` / `OPENAI_LIVE` / `QWEN`；**没有任何 Gemini `streamGenerateContent`、Gemini Context Caching、Gemini Embeddings 或 Gemini Live `BidiGenerateContent` WebSocket 实现**。 | **P0** |
| 2 | `lib_ai/.../realtime/YoRealtimeOutput.java` & `LibAiModelGateway.java` | **缺少实时续传与无感换轨线协议事件**：`:biz_agent` 侧 3 层状态机已经预留了 `resumptionHandle` 与 `GoAway` 优雅换轨设计，但 `:lib_ai` 的 `YoRealtimeOutput` **完全没有 `ResumptionHandleUpdated` 和 `GoAway` 事件**，且 `LibAiModelGateway.openRealtime()` **直接忽略了 `request.resumptionHandle()`**！ | **P0** |
| 3 | `LibAiModelGateway.java` & `TurnExecutionLoop.java` | **Reasoning / Extended Thinking 链路全断**：`TurnExecutionLoop` 把 `enableReasoning` 硬写为 `false`；即便开启，`LibAiModelGateway.streamViaAnthropicMessages()` 也**从未传递 `:lib_ai` 已有的 `YoThinkingConfig`**，`streamViaChatCompletions()` 也**从未映射 `reasoning_effort`**。 | **P0** |
| 4 | `LibAiModelGateway.java` | **Prompt Cache 与 OpenAI Responses 严重漏水**：<br>① `:lib_ai` 的 `YoMessageRequest` **明明已有 `cacheControl()` 字段**，但 `LibAiModelGateway` 从未挂载，导致 Anthropic 缓存命中率为 0%；<br>② 当端点使用 `YoProtocol.RESPONSES` 时，`LibAiModelGateway` 竟然降级调用 `streamViaUnifiedCompletions()`，**直接丢弃了全部 `tools` 与多模态图片**！ | **P0** |
| 5 | `LibAiModelGateway.java` & `ModelGatewayPort.java` | **Embeddings / TokenCounter / Structured Output 全部断路**：`:lib_ai` **已经完整实现了 `OpenAiEmbeddingsResource`、`QwenEmbeddingsResource`、`AnthropicTokenCounterResource`、`OpenAiTokenCounterResource`、`YoChatResponseFormat`、`YoResponseTextFormat`**，但 `LibAiModelGateway` 未覆写 `embed()`、未暴露 `countTokens()`、`ChatRequest` 未支持 `ResponseSchema` 结构化输出！ | **P0** |
| 6 | `EndpointCircuitBreaker.java` & `LibAiErrorMapper.java` | **缺少 `429 Retry-After` 限流感知**：HTTP `429`（速率受限，带 `Retry-After` 头）与 HTTP `5xx`（服务端故障）混在一起处理，未解析 `Retry-After` 做精准冷却退避，也未输出标准化缓存 Token 统计（`cacheCreationTokens` / `cacheReadTokens`）。 | **P1** |

---

## 二、三大旗舰生态能力对齐矩阵（GPT / Claude / Gemini / 国产模型）

| 能力维度 | OpenAI GPT (`Responses` / `Chat` / `Realtime`) | Anthropic Claude (`Messages`) | Google Gemini (`GenerateContent` / `Live`) | Qwen / DeepSeek / Compatible |
|---|---|---|---|---|
| **文本流式协议** | `POST /v1/responses`（首选，支持 Typed Items + 工具 + 图片 + 推理）& `/v1/chat/completions` | `POST /v1/messages`（原生多模态 + 工具 + 块级流） | `POST /v1beta/models/{m}:streamGenerateContent?alt=sse`（新增 `YoProtocol.GEMINI_GENERATE_CONTENT`） | OpenAI Chat / Responses 兼容 |
| **深度思考 / 推理** | `reasoning.effort`（`low/medium/high`）+ reasoning summary | `YoThinkingConfig`（`adaptive` + `effort` 或 `budget_tokens`，**保留历史 `thinking` 签名块防缓存失效**） | `generationConfig.thinkingConfig.thinkingLevel`（`MINIMAL/LOW/MEDIUM/HIGH`） | DeepSeek `reasoning_content` / Qwen `enable_thinking` |
| **Prompt Caching** | 自动前缀缓存 + `prompt_cache_key`（解析 `cached_tokens`） | 显式 `cache_control: {"type":"ephemeral"}` 挂在 Zone A 末尾 + Zone B 检查点 + 末尾 Tool（解析 `cache_read_input_tokens` / `cache_creation_input_tokens`） | 隐式前缀缓存 + 显式 `cachedContents/{id}` 资源引用 | 自动前缀缓存 |
| **结构化输出** | `text.format` / `response_format` (`json_schema`, `strict: true`) | `output_config.format` (`json_schema`) | `generationConfig.responseMimeType="application/json"` + `responseSchema` | `response_format` (`json_schema` / `json_object`) |
| **实时音视频流** | `OPENAI_GA`（24kHz PCM16）/ `OPENAI_LIVE`（原生全双工） | N/A（走文本/工具慢脑角色） | **`GEMINI_LIVE`（新增）**：`BidiGenerateContent` WS（上行 16kHz PCM16 + 1fps JPEG，下行 24kHz PCM16 + **`sessionResumptionUpdate` + `goAway`**） | `QWEN` Omni-Realtime（16kHz→24kHz + 视觉帧） |
| **Embedding & Token 计数** | `/v1/embeddings` + 本地/远端计数 | `/v1/messages/count_tokens`（已有） | `:embedContent` / `:batchEmbedContents` + `:countTokens` | DashScope Embedding / Rerank（已有） |

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_AGENT_PORTS["Agent SDK 抽象端口 (:biz_agent/internal/port — 纯 Java 21, 零 lib_ai 依赖)"]
        MGPort["ModelGatewayPort<br/>streamChat(ChatRequest) / openRealtime(RealtimeOpenRequest)<br/>含 PromptBlocks / ReasoningConfig / ResponseSchema / ResumptionHandle"]
        AuxPorts["EmbeddingPort | TokenCounterPort | RerankPort"]
    end

    subgraph L3_BRIDGE["防腐桥接层 (:biz_agent/internal/android/model)"]
        Gw["LibAiModelGateway (修复 5 处漏水断点)<br/>1. 完整路由 Responses/Messages/Chat/Gemini (零丢工具/图片)<br/>2. PromptBlock.cacheBreakpoint -> 厂商缓存指令映射<br/>3. ReasoningConfig -> effort / thinkingConfig 映射<br/>4. 打通 embed() / countTokens() / resumptionHandle / GoAway"]
        Pool["LibAiClientPool (多端点 Client 池 + 连接复用)"]
        ErrMap["LibAiErrorMapper (区分 429 Retry-After / 401 / 400 / 5xx / Network)"]
    end

    subgraph L2_LIBAI_API["AI SDK 统一协议门面 (:lib_ai/api & catalog & models)"]
        Catalog["YoPlatformCatalog & YoCapabilityRouter<br/>新增 GeminiPlatform + 能力槽推断 + 429 冷却感知"]
        Protocols["五大一等协议资源<br/>YoResponses | YoAnthropicMessages | YoChatCompletions<br/>YoGeminiContent (新增) | YoRealtime (新增 GEMINI_LIVE)"]
        Retrieval["YoEmbeddings (OpenAI/Qwen/Gemini) | YoTokenCounter | YoRerank | YoSpeech"]
        Usage["YoUsageLedger (统一统计 input / output / reasoning / cacheRead / cacheWrite)"]
    end

    subgraph L1_LIBAI_INTERNAL["厂商编解码器与流聚合器 (:lib_ai/internal/*)"]
        C_OAI["OpenAI Responses & Chat Codec + Realtime GA/Live Protocol"]
        C_ANT["Anthropic Messages Codec (多 Block System + cache_control + Thinking Signature)"]
        C_GEM["Gemini Content Codec + GeminiLiveProtocol (BidiGenerateContent WS + GoAway/Resumption)"]
        C_OTH["Qwen / DeepSeek / SenseNova Dialects"]
    end

    subgraph L0_NET["统一传输端口 (:lib_ai/provider/lib_common/network -> :lib_common)"]
        Net["AiNetworkPort (HTTP / SSE / WebSocket / CancelToken / YoRedactor 密钥脱敏)"]
    end

    MGPort -.实现.-> Gw
    AuxPorts -.实现.-> Gw
    Gw --> Pool --> Protocols
    Gw --> Retrieval
    Gw --> ErrMap
    Protocols --> Catalog
    Protocols --> Usage
    Protocols --> C_OAI
    Protocols --> C_ANT
    Protocols --> C_GEM
    Protocols --> C_OTH
    C_OAI --> Net
    C_ANT --> Net
    C_GEM --> Net
    C_OTH --> Net
```

---

## 四、核心状态机设计

### 4.1 统一推理请求路由与故障转移 FSM（`ModelInvocationFsm`）

```mermaid
stateDiagram-v2
    [*] --> RESOLVING_CANDIDATES : 收到 ChatRequest (ModelRole, Capabilities)

    RESOLVING_CANDIDATES --> NO_AVAILABLE_MODEL : 无满足能力约束或全部端点熔断/冷却中
    RESOLVING_CANDIDATES --> SELECTING_PROTOCOL : 选定最佳健康端点 (过滤 OPEN 熔断与 429 冷却期)

    SELECTING_PROTOCOL --> STREAMING : 按 YoProtocol 分发 (RESPONSES / MESSAGES / GEMINI / CHAT)<br/>装配 PromptBlock Cache + Reasoning + Tools + ResponseSchema

    STREAMING --> STREAMING : 发射有序流事件 (ThinkingDelta / TextDelta / ToolCallDelta)
    STREAMING --> COMPLETED : 收到正常 Finish + 结算标准化 Usage (含 cacheRead/cacheWrite/reasoningTokens)
    STREAMING --> CANCELLED : CancelToken 触发 (立即关闭 HTTP/SSE 底层连接)

    STREAMING --> CLASSIFYING_ERROR : 收到 HTTP 错误或传输中断 (且尚未向用户吐出可见首字)
    STREAMING --> FAILED_MID_STREAM : 已吐出可见内容后断流 (不可无感切换模型，直接上报可恢复提示)

    CLASSIFYING_ERROR --> RATE_LIMIT_COOLDOWN : HTTP 429 -> 解析 Retry-After 记录端点冷却截止时间 -> 尝试 Failover 备选端点
    CLASSIFYING_ERROR --> CIRCUIT_RECORD_FAIL : HTTP 5xx / 网络超时 -> 累加熔断计数 -> 尝试 Failover 备选端点
    CLASSIFYING_ERROR --> FAILED_TERMINAL : HTTP 400/401/403 (参数/密钥/上下文超长) -> 不重试，立即上报

    RATE_LIMIT_COOLDOWN --> SELECTING_PROTOCOL : 存在健康备选端点 (Failover)
    RATE_LIMIT_COOLDOWN --> FAILED_TERMINAL : 无可用备选端点

    CIRCUIT_RECORD_FAIL --> SELECTING_PROTOCOL : 存在健康备选端点 (Failover)
    CIRCUIT_RECORD_FAIL --> FAILED_TERMINAL : 无可用备选端点

    NO_AVAILABLE_MODEL --> [*]
    COMPLETED --> [*]
    CANCELLED --> [*]
    FAILED_MID_STREAM --> [*]
    FAILED_TERMINAL --> [*]
```

### 4.2 实时多厂商 WebSocket 协议栈状态机（含 Gemini Live `GoAway` / `Resumption`）

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> HANDSHAKING : open(dialect, config, optional resumptionHandle)
    HANDSHAKING --> CONFIGURING : WebSocket onOpen -> 首发配置帧<br/>(OpenAI: session.update | Live: session.start | Gemini: BidiGenerateContent.setup + resumptionHandle)
    HANDSHAKING --> FAILED : 握手/TLS/鉴权失败

    CONFIGURING --> ACTIVE : 收到服务端就绪帧 (session.updated / session.started / setupComplete) -> 放行缓存音频
    CONFIGURING --> FAILED : 配置被服务端拒绝或超时

    ACTIVE --> ACTIVE : 双向流媒体 + ToolCall/ToolResult<br/>收到 sessionResumptionUpdate -> 发射 YoRealtimeOutput.ResumptionHandleUpdated(newHandle)
    ACTIVE --> DRAINING_GO_AWAY : 收到服务端 GoAway(timeLeftMs) -> 发射 YoRealtimeOutput.GoAway(timeLeftMs)<br/>通知上层 TransportChannelFsm 准备零感知换轨
    DRAINING_GO_AWAY --> CLOSED : 完成当前句播报或达到迁移窗口 -> 上层持最新 handle 开新链并关闭旧链

    ACTIVE --> CLOSED : 本地主动 close() 或对端正常关闭
    ACTIVE --> FAILED : 异常断链
    FAILED --> [*]
    CLOSED --> [*]
```

---

## 五、严格包封装与接口契约（Java 21）

### 5.1 `:lib_ai` 新增与补齐契约
1. **`YoProtocol` 新增**：`GEMINI_GENERATE_CONTENT("gemini_generate_content")`；`YoPlatformCatalog` 新增 `GEMINI` 模板（`https://generativelanguage.googleapis.com`，认证头 `x-goog-api-key`）。
2. **`YoRealtimeDialect` 新增**：`GEMINI_LIVE`（上行默认 16kHz PCM16 + JPEG 视频帧，下行 24kHz PCM16，支持工具/视觉/文本注入/`sessionResumptionUpdate`/`goAway`）。
3. **`YoRealtimeOutput` 新增两个强类型事件**：
   ```java
   record ResumptionHandleUpdated(@NonNull String handle, boolean resumable) implements YoRealtimeOutput {}
   record GoAway(long timeLeftMs, @Nullable String reason) implements YoRealtimeOutput {}
   ```
4. **`YoMessageRequest` 升级多块 System Prompt 支持**：支持 `List<YoSystemBlock>(text, cacheControl)`（保留旧 `system(String)` 兼容重载），使 Anthropic 可以精准在 **Zone A 末尾** 和 **Zone B 检查点末尾** 分别挂载独立 `cache_control` 断点，不再把动态 Zone C 也错误打包进同一个缓存块！

### 5.2 `:biz_agent` `ModelGatewayPort` 升级契约
```java
// com.yovo.biz_agent.internal.port.ModelGatewayPort
public record ReasoningConfig(
    boolean enabled,
    ReasoningEffort effort,      // MINIMAL, LOW, MEDIUM, HIGH
    @Nullable Integer budgetTokens
) {}

public record StructuredOutputSchema(
    String name,
    String jsonSchema,
    boolean strict
) {}

public record ChatRequest(
    ResolvedModelEndpoint endpoint,
    List<PromptBlock> systemBlocks,          // 带 Zone 与 cacheBreakpoint
    List<AgentMessage> messages,
    List<ToolSpec> tools,
    ReasoningConfig reasoning,
    @Nullable StructuredOutputSchema responseSchema,
    @Nullable Double temperature,
    @Nullable Integer maxOutputTokens,
    @Nullable String promptCacheKey          // 供 OpenAI/Gemini 复用前缀缓存
) {}
```

---

## 六、分阶段重构清单

- **P0（立即堵住桥接漏水 + 补齐 Gemini 主协议）**：
  1. **修复 `LibAiModelGateway` 五大断点**：
     - `YoProtocol.RESPONSES` 改走原生 `YoResponses` 资源（完整保留 Tools、多模态图片、推理与结构化输出，不再误走 `streamViaUnifiedCompletions`）。
     - 完整透传 `ReasoningConfig`（Anthropic `YoThinkingConfig` + OpenAI `reasoning_effort` + Gemini `thinkingLevel`）。
     - 完整透传 `PromptBlock.cacheBreakpoint`（Anthropic 多段 `YoSystemBlock` + Tool 末尾 `cache_control`）并上报 `cacheReadTokens`/`cacheCreationTokens` 到 `AgentUsage`。
     - 实现 `embed()`（对接 `OpenAiEmbeddingsResource` / `QwenEmbeddingsResource` / 新增 `GeminiEmbeddingsResource`）与 `countTokens()`。
     - 透传 `StructuredOutputSchema`。
  2. **在 `:lib_ai` 新增 Google Gemini 完整支持**：
     - `GeminiPlatform` + `YoProtocol.GEMINI_GENERATE_CONTENT`（SSE 流式文本、多模态、Tools、`thinkingConfig`、`responseSchema`、`embedContent`、`countTokens`）。
     - `YoRealtimeDialect.GEMINI_LIVE` + `GeminiLiveProtocol`（`BidiGenerateContent` WebSocket + `ResumptionHandleUpdated` + `GoAway`）并在 `LibAiModelGateway.openRealtime()` 透传 `resumptionHandle`。
- **P1（弹性路由与缓存增强）**：
  1. 在 `LibAiErrorMapper` 与 `EndpointCircuitBreaker` 中解析 HTTP `429 Retry-After` 冷却期，支持首字前自动 Failover 备选健康端点。
  2. 支持 Gemini 显式 `cachedContents` 资源管理（适用于超长音视频/代码库多轮问答）。
- **P2（可观测与成本账本）**：
  1. 将 `:lib_ai` `YoUsageLedger` 与 `:biz_agent` `BudgetGovernor` 打通，支持按 `AgentId` / `ModelRole` / `Provider` 实时统计真实费用、缓存节省率与 TTFT/TPS 延迟分布。
