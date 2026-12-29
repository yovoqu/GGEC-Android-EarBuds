# 09 模型提供方与协议网关（Model Provider & `:lib_ai`）

> **所属层**：L0 AI Protocol SDK（`:lib_ai`）+ L1 纯 Java 路由端口（`ModelRoutingPort`）+ L1-B 协议防腐桥接（`:biz_agent/internal/android/model`）  
> **设计原则**：100% 纯 AI 协议零业务词 · `LIVE` 与 `REALTIME` 严格类别隔离 · 5 类标准模型角色槽 · 五大旗舰生态跨厂商一致性 · 429 冷却与全通道首字前 Failover

---

## 一、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_PORTS["L1 纯 Java 21 抽象端口 (:biz_agent/internal/port + api)"]
        MR["ModelRoutingPort / ModelRoutingApi\n(5 角色槽选型 / 兼容模型探测 / 429 冷却与成功失败健康反馈)"]
        MG["ModelGatewayPort (streamChat / openRealtime)"]
        AUX["EmbeddingPort (isConfigured / dimensions / embedBatch)\nTokenCounterPort (countTokens with tools & system)"]
    end

    subgraph L3_BRIDGE["L1-B 防腐桥接层 (:biz_agent/internal/android/model)"]
        Gw["LibAiModelGateway\n完整协议映射 / Thinking & Signature 持久化保真\n并行工具与图片顺序规范化 / Prompt Cache 断点预算 / 异步图片压缩 / usage 全字段回传"]
        EmbAd["ModelPoolEmbeddingAdapter (懒维度探测 + 429 冷却反馈)"]
        TokAd["GatewayTokenCounterAdapter"]
        Pool["LibAiClientPool (运行于 NetIoPool · 连接复用)"]
        Err["LibAiErrorMapper (精准区分 CONTEXT_LENGTH / 429 Retry-After / 401 / 400 / 5xx / Network)"]
    end

    subgraph L2_LIBAI["L0 :lib_ai 统一门面 (全部公开包受 checkLibAiPublicBoundary 门禁保护)"]
        Catalog["YoPlatformCatalog & YoModelCategory\n(REALTIME vs LIVE 严格非互替分类 + streamingVoice)"]
        Res["YoResponses | YoAnthropicMessages | YoChatCompletions\nYoGeminiContent | YoRealtime (TURN_BASED_REALTIME / FULL_DUPLEX_LIVE)"]
        Ret["YoEmbeddings | YoTokenCounter | YoRerank | YoSpeech | YoMedia"]
        Ledger["YoUsageLedger (input / output / reasoning / cacheRead / cacheWrite)"]
    end

    subgraph L1_CODECS["厂商编解码与实时协议实例 (每会话独立实例化, 零共享可变单例)"]
        C_OAI["OpenAI Responses & Chat Codec\nOpenAI Realtime GA/Beta (/v1/realtime) + OpenAiLiveProtocol (/v1/live/sessions)"]
        C_ANT["Anthropic Messages Codec (多块 System / cache_control / Thinking Signature / 并行 tool_result 归并 / is_error)"]
        C_GEM["Gemini Content Codec (thoughtSignature / 互斥校验) + GeminiLiveProtocol (会话级实例)"]
        C_CN["DeepSeek / Qwen Codec (thinking 参数 + reasoning_content 回传) + QwenRealtimeProtocol"]
    end

    subgraph L0_NET["网络传输层"]
        Net["AiNetworkPort (HTTP / SSE / WebSocket / CancelToken / 密钥脱敏)"]
    end

    MR --> MG
    MG -.实现.-> Gw
    AUX -.实现.-> EmbAd & TokAd
    EmbAd & TokAd --> Gw
    Gw --> Pool --> Res & Ret
    Gw --> Err
    Res --> Catalog & Ledger & C_OAI & C_ANT & C_GEM & C_CN
    C_OAI & C_ANT & C_GEM & C_CN --> Net
```

---

## 二、5 类标准模型角色槽、`ModelRoutingPort` 与类别隔离

### 2.1 5 类标准模型角色槽与优雅降级矩阵

| 角色槽 (`ModelCapabilitySlot`) | 典型能力要求 | 消费引擎 | 未单独配置时的自动降级链 |
|---|---|---|---|
| **`DEFAULT_REALTIME`** | `AUDIO_BIDI` (+ 可选 `VISION_IMAGE`/`TOOL_CALLING`/`SEMANTIC_VAD`) | 08 实时语音与陪伴通道 | 不可降级（无实时/Live 模型时仅开放文本通道并提示） |
| **`DEFAULT_CHAT`** | `TEXT_STREAM` + `TOOL_CALLING` | 01 主对话与工具推理 | 降级提示用户配置对话模型 |
| **`DEFAULT_REASONER`** | `TEXT_STREAM` + `REASONING` + `TOOL_CALLING` | 01 System 2 深思脑 / 复杂规划 | 优雅降级至 `DEFAULT_CHAT` |
| **`DEFAULT_FAST_UTILITY`** | `TEXT_STREAM` + `JSON_SCHEMA` + `FAST` | 02 增量压缩 / 03 Sleep-Time 抽取 / 08 Stage B 语义仲裁 | 优雅降级至 `DEFAULT_CHAT`；离线则回退启发式/规则抽取 |
| **`DEFAULT_EMBEDDING`** | `EMBEDDING` | 03 `AsyncEmbeddingWorker` / 混合向量检索 | 优雅降级为 `BM25 + Graph RRF`（不阻塞记忆读写） |

### 2.2 纯 Java 21 `ModelRoutingPort` 路由端口
- 所有 L1 核心引擎（`ReasoningLoop`、`SubAgentRunner`、`DualBrainCoordinator`、`ContextEngine`、`RealtimeRunner`）仅依赖 `internal/port/ModelRoutingPort`（公开侧经 `api/ModelRoutingApi` 暴露兼容模型查询与单 Agent 模型偏好绑定），不直接耦合具体路由器实现。
- 提供 `resolve / resolveForRole / resolveCandidates / compatibleModelsFor` 及健康闭环 `recordSuccess / recordFailure / recordRateLimit(ref, retryAfterMs)`，确保文本、实时、嵌入与后台任务共享同一端点熔断与 429 冷却视图。

### 2.3 L0 `:lib_ai` 严格 `YoModelCategory.LIVE` vs `REALTIME` 分类隔离

在 `:lib_ai` 中，`YoModelCategory` 将双向流式语音模型严格划分为两个**互不替代**的独立类别（`canServe()` 仅允许自身匹配，同时通过 `streamingVoice()` 统一识别双向流式语音能力）：

| 维度 | `YoModelCategory.REALTIME` (`id = "realtime"`) | `YoModelCategory.LIVE` (`id = "live"`) |
|---|---|---|
| **代表模型** | `gpt-realtime`、`gpt-4o-realtime-preview`、`qwen-omni-realtime`、`gemini-*-live` | `gpt-live-1`、`gpt-live-1.1`、`gpt-live-1.2` |
| **底层架构 (`YoRealtimeSessionKind`)** | `TURN_BASED_REALTIME`（显式轮次/VAD/手动提交/会话内 Function Calling 与视觉帧） | `FULL_DUPLEX_LIVE`（连续全双工实时语音流 + 解耦后端委派架构） |
| **WebSocket 端点与握手** | `/v1/realtime?model=...` / `/api-ws/v1/realtime` / `BidiGenerateContent` | 官方 `/v1/live/sessions`（URL 不带 `?model=`），`onOpen` 首发 `session.start`，等待 `session.started` 后放行音频 |
| **官方协议控制原语 (`OpenAiLiveProtocol`)** | `session.update`、`input_audio_buffer.append/commit`、`conversation.item.create`、`response.create/cancel` | `YoLiveSessionOptions`：`speech_eagerness`（`low/medium/high`）、`delegation`（`NONE` / `CLIENT` / `RESPONSES`）、`session.instructions.append`、`session.commentary.append`、`session.thinking.append`、`session.input_audio.mute/unmute`、`session.delegation.created/completed`、`session.close` |

---

## 三、五大旗舰生态跨厂商协议一致性规范（Cross-Provider Parity）

| 协议家族 | 关键协议保真与跨厂商一致性约束 |
|---|---|
| **OpenAI Responses** | 顶层字符串 **`prompt_cache_key`**（+ 可选 `prompt_cache_retention`）；完整解析 **`output_tokens_details.reasoning_tokens`** 与 **`response.refusal.delta`**；原生传输 `tools` 与多模态图片；`countTokens` 完整编码 `system` 与 `tools` |
| **OpenAI Chat Completions** | 单条 `AgentMessage` 含多个 `ContentPart.ToolOutput` 时**全部展开为多条 `role="tool"` 消息**（零丢失）；多模态图片与文本/工具结果顺序规范化；`countTokens` 完整编码 `system` 与 `tools` |
| **OpenAI Live Sessions (`/v1/live/sessions`)** | 严格独立于 `/v1/realtime`：`session.start` 编码 `model`/`instructions`/`audio.format`/`audio.output.voice`/`speech_eagerness`/`delegation`；严格按 `session.started` 放行上行音频；完整处理 `commentary/instructions/thinking.append` 与 `delegation.created/completed` |
| **Anthropic Messages** | ① 多块 `YoSystemBlock` + Tool 末尾 `cache_control: ephemeral`，**全局严格计数 ≤ 4 个断点**；<br>② 完整捕获、持久化并在多轮工具调用回传 **`thinking`（含加密 `signature`）** 与 **`redacted_thinking`** 块；<br>③ 强制合并相邻同角色 turn（并行多个 `ROLE.TOOL` 合并为单条 `role="user"` 消息内的多个 `tool_result` 块，并保持并行工具结果与多模态图片块严格排序）；<br>④ 完整透传 **`tool_result.is_error`** |
| **Google Gemini GenerateContent** | ① 完整捕获、持久化并在多轮 `functionCall` 回传 **`thoughtSignature`**；<br>② **`thinkingLevel` 与 `thinkingBudget` 严格互斥**（二选一）；<br>③ 规范化多模态图片与并行 `functionResponse` 顺序；带 `cachedContent` 时自动省略请求体中重复的 `systemInstruction` 与 `tools` |
| **Google Gemini Live (WebSocket)** | **每条连接独立创建 `GeminiLiveProtocol` 实例（零静态可变状态）**；完整处理 `toolCallCancellation` 清理 `toolCallNames`；首发 **`ResponseCreated`**；手动 VAD 首帧音频前先发 **`realtimeInput.activityStart`**；`inputTranscription` 按显式结束标记或回合边界区分增量分片与定稿；完整发射 **`ResumptionHandleUpdated`** 与 **`GoAway(timeLeftMs)`** |
| **DeepSeek / Qwen** | 启用推理时映射为厂商专有 **`thinking: {"type":"enabled"}`** 参数（而非会被剥离的 `reasoning_effort`）；多轮工具调用完整编码并回传 **`reasoning_content`**；与 OpenAI/Anthropic/Gemini 统一产出标准 `AgentError.Kind`（含精准 `CONTEXT_LENGTH` / `RATE_LIMITED` 分类） |

### 异步图片预算压缩规范
- Realtime `sendImage()` 涉及解码与多轮 JPEG 缩放压缩，必须在独立后台工作线程异步执行（绝不阻塞 `ActorLane` 或采集线程），且最后一次兜底压缩后必须再次校验 `bytes.length <= maxFrameBytes`（超限则继续等比降分辨率或安全丢帧，绝不发送超限帧）。

---

## 四、核心状态机设计

### 4.1 统一推理请求与首字前 Failover FSM（`ModelInvocationFsm`）

```mermaid
stateDiagram-v2
    [*] --> RESOLVING_CANDIDATES : streamChat(role, requirement)

    RESOLVING_CANDIDATES --> SELECTING_ENDPOINT : 返回有序候选列表 (健康优先; 若全部冷却则挑选剩余冷却最短端点兜底!)
    RESOLVING_CANDIDATES --> NO_MODEL_ERROR : 模型池完全无兼容配置

    SELECTING_ENDPOINT --> STREAMING : 按协议分发 (完整装配 Cache + Reasoning + Tools + Schema)
    STREAMING --> STREAMING : 输出 ThinkingDelta / TextDelta / ToolCallDelta / RefusalDelta
    STREAMING --> COMPLETED : 结算完整 Usage (input/output/reasoning/cacheRead/cacheWrite)
    STREAMING --> CANCELLED : CancelToken 触发 -> 立即中断 HTTP/SSE 底层连接

    STREAMING --> CLASSIFYING_ERROR : 收到错误且尚未向用户输出可见首字
    STREAMING --> FAILED_MID_STREAM : 已输出可见首字后断流 (不无感切换模型, 返回可恢复错误)

    CLASSIFYING_ERROR --> COOLDOWN_429 : HTTP 429 -> 解析 Retry-After 记录端点冷却窗口 (全通道统一调用 recordRateLimit!)
    CLASSIFYING_ERROR --> CIRCUIT_FAIL : HTTP 5xx / 网络超时 -> 累加 5xx 熔断计数
    CLASSIFYING_ERROR --> FAILED_TERMINAL : HTTP 400/401/403 (参数/鉴权/超长) -> 立即上报

    COOLDOWN_429 --> SELECTING_ENDPOINT : 存在下一个候选端点 -> 自动无感 Failover
    COOLDOWN_429 --> FAILED_TERMINAL : 无剩余候选端点
    CIRCUIT_FAIL --> SELECTING_ENDPOINT : 存在下一个候选端点 -> 自动无感 Failover
    CIRCUIT_FAIL --> FAILED_TERMINAL : 无剩余候选端点

    NO_MODEL_ERROR --> [*]
    COMPLETED --> [*]
    CANCELLED --> [*]
    FAILED_MID_STREAM --> [*]
    FAILED_TERMINAL --> [*]
```

### 4.2 实时多厂商 WebSocket 协议状态机

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> HANDSHAKING : open(dialect, config, optional resumptionHandle)
    HANDSHAKING --> CONFIGURING : onOpen -> 发送初始化配置帧 (setup / session.update)
    HANDSHAKING --> FAILED : 握手失败 (429 透传 Retry-After)
    CONFIGURING --> ACTIVE : 收到就绪帧 (setupComplete / session.updated)
    CONFIGURING --> FAILED : 配置被拒或超时

    ACTIVE --> ACTIVE : 双向流媒 + activityStart/End + ToolCall/Cancel + ResumptionHandleUpdated
    ACTIVE --> DRAINING_GO_AWAY : 收到 GoAway(timeLeftMs) -> 交由上层在回合边界优雅换轨
    DRAINING_GO_AWAY --> CLOSED : 上层切新链后关闭旧链
    ACTIVE --> CLOSED : 主动关闭
    ACTIVE --> FAILED : 异常断链
    FAILED --> [*]
    CLOSED --> [*]
```

---

## 五、`:lib_ai` 门禁覆盖规范

- `checkLibAiPublicBoundary` 扫描全部公开包根（包含 `api/`、`error/`、`chat/`、`responses/`、`messages/`、`gemini/`、`platform/`、`catalog/`、`models/`、`completion/`、`probe/`、`params/`、`usage/`、`realtime/`、`speech/`、**`retrieval/`、`media/`**），确保零 `internal.*`、`okhttp3.*`、`okio.*` 泄漏。
- `checkLibAiNoBusinessTerms` 强制零 Agent / PA / Memory / Skill / Workflow / 设备词汇。
- 全部 Gradle 校验任务统一使用 1-based 行号精准报告违规位置。
