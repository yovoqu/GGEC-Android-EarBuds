# 09 模型提供方与协议网关（Model Provider & `:lib_ai`）

> **所属层**：L0 AI Protocol SDK（`:lib_ai`）+ L1-B 协议防腐桥接（`:biz_agent/internal/android/model`）  
> **设计原则**：100% 纯 AI 协议零业务词 · 5 类标准模型角色槽 · 四大旗舰生态全保真 · 429 冷却与全通道首字前 Failover

---

## 一、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_PORTS["L1 抽象端口 (:biz_agent/internal/port — 纯 Java 21)"]
        MG["ModelGatewayPort (streamChat / openRealtime)"]
        AUX["EmbeddingPort (isConfigured / dimensions / embedBatch)\nTokenCounterPort (countTokens with tools & system)"]
    end

    subgraph L3_BRIDGE["L1-B 防腐桥接层 (:biz_agent/internal/android/model)"]
        Gw["LibAiModelGateway\n完整协议映射 / Thinking & Signature 保真\nPrompt Cache 断点预算 / 异步图片预算压缩 / usage 全字段回传"]
        EmbAd["ModelPoolEmbeddingAdapter (懒维度探测 + 429 冷却反馈)"]
        TokAd["GatewayTokenCounterAdapter"]
        Pool["LibAiClientPool (运行于 NetIoPool · 连接复用)"]
        Err["LibAiErrorMapper (区分 429 Retry-After / 401 / 400 / 5xx / Network)"]
    end

    subgraph L2_LIBAI["L0 :lib_ai 统一门面 (全部公开包受 checkLibAiPublicBoundary 门禁保护)"]
        Catalog["YoPlatformCatalog & YoCapabilityRouter"]
        Res["YoResponses | YoAnthropicMessages | YoChatCompletions\nYoGeminiContent | YoRealtime"]
        Ret["YoEmbeddings | YoTokenCounter | YoRerank | YoSpeech | YoMedia"]
        Ledger["YoUsageLedger (input / output / reasoning / cacheRead / cacheWrite)"]
    end

    subgraph L1_CODECS["厂商编解码与实时协议实例 (每会话独立实例化, 零共享可变单例)"]
        C_OAI["OpenAI Responses & Chat Codec + Realtime GA/Live Protocol"]
        C_ANT["Anthropic Messages Codec (多块 System / cache_control / Thinking Signature / is_error)"]
        C_GEM["Gemini Content Codec (thoughtSignature / 互斥校验) + GeminiLiveProtocol (会话级实例)"]
        C_CN["DeepSeek / Qwen Codec (thinking 参数 + reasoning_content 回传)"]
    end

    subgraph L0_NET["网络传输层"]
        Net["AiNetworkPort (HTTP / SSE / WebSocket / CancelToken / 密钥脱敏)"]
    end

    MG -.实现.-> Gw
    AUX -.实现.-> EmbAd & TokAd
    EmbAd & TokAd --> Gw
    Gw --> Pool --> Res & Ret
    Gw --> Err
    Res --> Catalog & Ledger & C_OAI & C_ANT & C_GEM & C_CN
    C_OAI & C_ANT & C_GEM & C_CN --> Net
```

---

## 二、5 类标准模型角色槽位与优雅降级矩阵

| 角色槽 (`ModelCapabilitySlot`) | 典型能力要求 | 消费引擎 | 未单独配置时的自动降级链 |
|---|---|---|---|
| **`DEFAULT_REALTIME`** | `AUDIO_BIDI` (+ 可选 `VISION_IMAGE`/`TOOL_CALLING`/`SEMANTIC_VAD`) | 08 实时语音与陪伴通道 | 不可降级（无实时模型时仅开放文本通道并提示） |
| **`DEFAULT_CHAT`** | `TEXT_STREAM` + `TOOL_CALLING` | 01 主对话与工具推理 | 降级提示用户配置对话模型 |
| **`DEFAULT_REASONER`** | `TEXT_STREAM` + `REASONING` + `TOOL_CALLING` | 01 System 2 深思脑 / 复杂规划 | 优雅降级至 `DEFAULT_CHAT` |
| **`DEFAULT_FAST_UTILITY`** | `TEXT_STREAM` + `JSON_SCHEMA` + `FAST` | 02 增量压缩 / 03 Sleep-Time 抽取 / 08 Stage B 语义仲裁 | 优雅降级至 `DEFAULT_CHAT`；离线则回退启发式/规则抽取 |
| **`DEFAULT_EMBEDDING`** | `EMBEDDING` | 03 `AsyncEmbeddingWorker` / 混合向量检索 | 优雅降级为 `BM25 + Graph RRF`（不阻塞记忆读写） |

---

## 三、四大旗舰协议全保真映射规范

| 协议家族 | 关键协议保真约束 |
|---|---|
| **OpenAI Responses** | 顶层字符串 **`prompt_cache_key`**（+ 可选 `prompt_cache_retention`）；完整解析 **`output_tokens_details.reasoning_tokens`** 与 **`response.refusal.delta`**；原生传输 `tools` 与多模态图片；`countTokens` 完整编码 `system` 与 `tools` |
| **OpenAI Chat Completions** | 单条 `AgentMessage` 含多个 `ContentPart.ToolOutput` 时**全部展开为多条 `role="tool"` 消息**（零丢失）；`countTokens` 完整编码 `system` 与 `tools` |
| **Anthropic Messages** | ① 多块 `YoSystemBlock` + Tool 末尾 `cache_control: ephemeral`，**全局严格计数 ≤ 4 个断点**；<br>② 完整捕获并在多轮回传 **`thinking`（含加密 `signature`）** 与 **`redacted_thinking`** 块；<br>③ 强制合并相邻同角色 turn（并行多个 `ROLE.TOOL` 合并为单条 `role="user"` 消息内的多个 `tool_result` 块）；<br>④ 完整透传 **`tool_result.is_error`** |
| **Google Gemini GenerateContent** | ① 完整捕获并在多轮 `functionCall` 回传 **`thoughtSignature`**；<br>② **`thinkingLevel` 与 `thinkingBudget` 严格互斥**（二选一）；<br>③ 带 `cachedContent` 时自动省略请求体中重复的 `systemInstruction` 与 `tools` |
| **Google Gemini Live (WebSocket)** | **每条连接独立创建 `GeminiLiveProtocol` 实例（零静态可变状态）**；完整处理 `toolCallCancellation` 清理 `toolCallNames`；首发 **`ResponseCreated`**；手动 VAD 首帧音频前先发 **`realtimeInput.activityStart`**；`inputTranscription` 按显式结束标记或回合边界区分增量分片与定稿；完整发射 **`ResumptionHandleUpdated`** 与 **`GoAway(timeLeftMs)`** |
| **DeepSeek / Qwen** | 启用推理时映射为厂商专有 **`thinking: {"type":"enabled"}`** 参数（而非会被剥离的 `reasoning_effort`）；多轮工具调用完整编码并回传 **`reasoning_content`** |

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
