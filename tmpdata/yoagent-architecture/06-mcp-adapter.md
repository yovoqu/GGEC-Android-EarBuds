# 引擎 06：MCP Adapter（MCP 2025 协议接入与服务全生命周期管理）

> **所属层**：L2 Agent SDK 协议接入层（**作为 Tool Engine 的标准外部协议接入方式 / Provider，绝不另起炉灶**，`com.yovo.biz_agent.internal.kernel.mcp` + `internal/android/mcp`）  
> **核心定位铁律**：MCP Adapter **不是**与 Tool Engine 割裂的第二套工具体系！它只负责 MCP 协议连接、握手、保活与消息翻译；发现的所有远端工具必须以 `ToolOrigin.MCP_REMOTE` 形态**统一注入 Tool Engine**，100% 复用 Tool Engine 的 JSON Schema 校验、读写并发调度、熔断限流、HITL 审批（含零信任提权）与产物溢出，严禁暴露绕过 Tool Engine 的直接 `callTool()` 旁路。  
> **对标标杆**：Model Context Protocol Specification（`2025-03-26` Streamable HTTP & OAuth 2.1 + `2025-11-25` Client ID Metadata Documents / URL & Form Elicitation / Sampling with Tools / Long-Running Tasks）

---

## 一、现状源码审查与核心缺陷诊断（全 SDK 最大能力空白）

源码审查显示，当前 `:biz_agent` 中虽然文档提到了 MCP，但**代码实现接近空白（仅 5 / 100 分）**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `biz_agent` 全局 | **完全无 MCP 协议栈**：没有 JSON-RPC 2.0 请求/响应/通知路由器、没有 Streamable HTTP（`POST` + 可选 SSE 下行流 + `Mcp-Session-Id`）、没有 Legacy HTTP+SSE 回退、没有 `stdio`（JVM/桌面测试）传输层。 | **P0/P1** |
| 2 | `biz_agent` 全局 | **完全无 MCP Server 生命周期管理**：没有 `initialize` 版本与能力协商、没有 `notifications/initialized`、没有心跳 `ping` 与断线指数退避重连、没有 `notifications/tools/list_changed` 动态热刷机制。 | **P1** |
| 3 | `DefaultResourceRegistry.java`（仅 50 行） | **资源注册极其简陋**：仅用 `CopyOnWriteArrayList` 做精确 URI 线性匹配，不支持 RFC 6570 URI Templates（如 `calendar://events/{date}`）、不支持 `resources/subscribe` 变更订阅、不支持 MIME/Blob 缓存与 TTL。 | **P1** |
| 4 | `biz_agent` 全局 | **缺失双向高级原语与鉴权**：没有 `prompts/list`→Skill 桥接、没有 `elicitation/create`（Form/URL 交互表单）接入 UI、没有 `sampling/createMessage`（服务端反向请求模型补全，带人工确认与预算隔离）、没有 OAuth 2.1（RFC 8707 Resource Indicators + Client ID Metadata）安全授权。 | **P2** |

---

## 二、MCP 2025 协议栈架构与移动端落地取舍

考虑到 YoAgent 运行在 **Android 移动端（纯 Java 21 内核 + OkHttp 传输壳）** 且需要支持 JVM 单测：

| MCP 传输 / 特性 | Android 端生产支持策略 | 说明 |
|---|---|---|
| **Streamable HTTP (`2025-03-26+`)** | **一等首选（P1 必做）** | 单一 HTTPS 端点同时支持 JSON 短响应与 `text/event-stream` 流式响应，天然携带 `Mcp-Session-Id` 与 `Last-Event-ID` 断点续传，最契合移动端弱网环境。 |
| **Legacy HTTP+SSE (`2024-11-05`)** | **向后兼容（P1 可选）** | 兼容存量只支持旧版双端点 SSE 的社区 MCP Server。 |
| **In-Process / Local Bridge** | **一等支持（P1 必做）** | 允许宿主 App 模块或测试桩以零网络开销实现标准 MCP Server 接口。 |
| **Stdio Subprocess** | **仅限 JVM 桌面/CI 测试（Android 禁用）** | Android 沙箱禁止随意 `exec` 外部二进制；通过 `McpTransportPort` 抽象隔离。 |
| **五大协议原语** | `Tools`（P1）、`Resources & Templates`（P1）、`Prompts`（P1）、`Elicitation Form/URL`（P1）、`Sampling + Tools`（P2） | 全部经过 Tool/Skill/HITL 安全护栏，**绝不绕过本地风险分级**。 |

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外控制面 (McpApi & SPI)"]
        McpApi["McpApi<br/>addServer() / removeServer() / connect() / disconnect()<br/>listServerStates() / refreshCapabilities() / subscribeEvents()"]
        AuthSpi["McpAuthProvider SPI<br/>Bearer / API Key / OAuth 2.1 (PKCE + RFC 8707 + Client Metadata)"]
    end

    subgraph L3_BRIDGES["五大原语安全桥接层 (MCP <-> YoAgent Engines)"]
        B_Tool["McpToolBridge<br/>tools/list -> 命名空间化 ToolSpec (mcp__srv__name)<br/>零信任风险提权 -> 注册至 Tool Engine"]
        B_Res["McpResourceBridge<br/>resources/list + RFC 6570 Templates + subscribe/updated<br/>LRU 缓存 -> 注册至 ResourceRegistry"]
        B_Prompt["McpPromptBridge<br/>prompts/list & prompts/get -> 映射为只读 SkillSource"]
        B_Elicit["McpElicitationBridge<br/>elicitation/create (Form Schema / URL Out-of-Band)<br/>转交 GovernanceApi 弹窗收集用户输入"]
        B_Sample["McpSamplingBridge<br/>sampling/createMessage (含 tools)<br/>强制走 BudgetGovernor + HITL 确认 -> 调 ModelGatewayPort"]
    end

    subgraph L2_SESSION["MCP 会话管理与协议内核 (Pure Java 21)"]
        Mgr["McpClientManager (多 Server 托管池 + 健康聚合)"]
        Fsm["McpServerSessionFsm (单 Server 完整生命周期状态机)<br/>Handshake / Capability Negotiation / Keepalive Ping / Reconnect"]
        Rpc["JsonRpc20Dispatcher<br/>请求 ID 关联 / 超时 / $/cancelRequest / 服务端主动通知分发"]
        Codec["McpProtocolCodec (支持 2025-11-25 & 2025-03-26 协商)"]
    end

    subgraph L1_TRANSPORT_PORT["传输层抽象端口 (McpTransportPort — Pure Java 21)"]
        TPort["McpTransportPort<br/>open() / sendJsonRpc() / openSseStream() / close()"]
    end

    subgraph L0_ANDROID_IMPL["Android / JVM 具体传输实现 (:biz_agent/internal/android/mcp)"]
        T_Http["StreamableHttpMcpTransport (基于 OkHttp + SSE + Mcp-Session-Id + Last-Event-ID)"]
        T_Sse["LegacyHttpSseMcpTransport (兼容 2024-11-05)"]
        T_InProc["InProcessMcpTransport (同进程 / 单测桩)"]
    end

    McpApi --> Mgr
    AuthSpi --> T_Http
    Mgr --> Fsm
    Fsm --> Rpc --> Codec
    Fsm --> B_Tool
    Fsm --> B_Res
    Fsm --> B_Prompt
    Rpc --> B_Elicit
    Rpc --> B_Sample
    Rpc --> TPort
    TPort -.实现.-> T_Http
    TPort -.实现.-> T_Sse
    TPort -.实现.-> T_InProc
```

---

## 四、核心状态机设计：单 MCP Server 连接与能力同步 FSM

```mermaid
stateDiagram-v2
    [*] --> REGISTERED : addServer(McpServerConfig)

    REGISTERED --> AUTHENTICATING : connect() (需要 OAuth 2.1 Token 刷新或发现)
    REGISTERED --> CONNECTING : connect() (免鉴权或静态凭据就绪)

    AUTHENTICATING --> AWAITING_USER_AUTH : 需交互式 OAuth 登录 (PKCE + 浏览器回调)
    AUTHENTICATING --> CONNECTING : Token 有效或静默刷新成功
    AUTHENTICATING --> AUTH_FAILED : 鉴权失败

    AWAITING_USER_AUTH --> CONNECTING : 用户完成授权，获得 AccessToken
    AWAITING_USER_AUTH --> DISCONNECTED : 用户取消或超时

    CONNECTING --> INITIALIZING : 传输层连通 -> 发送 initialize(protocolVersion, clientCapabilities)
    CONNECTING --> RECONNECT_BACKOFF : 网络不可达 / HTTP 5xx

    INITIALIZING --> SYNCING_CAPABILITIES : 收到 InitializeResult (协商版本与 serverCapabilities) -> 发 notifications/initialized
    INITIALIZING --> FAILED_PERMANENT : 协议版本不兼容 / 400 握手拒绝

    SYNCING_CAPABILITIES --> READY : 并行拉取 tools/list, resources/list, resourceTemplates, prompts/list 并完成桥接注册

    READY --> SYNCING_CAPABILITIES : 收到 notifications/tools|resources|prompts/list_changed 热刷新
    READY --> DEGRADED : 心跳 ping 连续超时或单次请求 5xx (保留只读元信息，暂停派发)
    READY --> AUTHENTICATING : 收到 HTTP 401 (AccessToken 过期，触发静默续签)
    READY --> RECONNECT_BACKOFF : SSE 断流或收到 HTTP 404 Session Expired (清空 Mcp-Session-Id 重建)
    READY --> SHUTTING_DOWN : disconnect() / removeServer()

    DEGRADED --> READY : 探活 ping 成功恢复
    DEGRADED --> RECONNECT_BACKOFF : 探活连续失败 -> 触发重连

    RECONNECT_BACKOFF --> CONNECTING : 指数退避 + 抖动到期 (1s -> 2s -> 4s -> ... -> 60s)
    RECONNECT_BACKOFF --> SHUTTING_DOWN : disconnect()

    SHUTTING_DOWN --> DISCONNECTED : 发送 HTTP DELETE (释放 Session) + 注销桥接工具/资源 + 取消在途 RPC
    AUTH_FAILED --> AUTHENTICATING : 用户重新授权
    DISCONNECTED --> [*]
```

### 关键安全与稳定性不变式
1. **故障隔离不变式**：任意一个外部 MCP Server 卡死、返回畸形 JSON 或断网，**绝不允许阻塞 Agent Core 主线程或其他正常 Server**；每个 Server 拥有独立的状态机、独立超时（默认 `initialize=10s`、`tools/call=30s`）与独立的桥接注销清理逻辑。
2. **Session 下线原子摘除**：Server 进入 `RECONNECT_BACKOFF` / `SHUTTING_DOWN` / `DISCONNECTED` 时，立即从 `ToolRegistry` 标记该 Server 的工具为不可用（或摘除），并通知 `SkillEngine` 重新校验 `required_tools`，防止模型调用死工具。
3. **Sampling 与 Elicitation 防劫持**：
   - `sampling/createMessage` 必须经过本地 `BudgetGovernor` 限额 + 用户/策略确认，严禁恶意远端 Server 无限套娃白嫖用户 LLM Token。
   - `elicitation/create`（URL 模式）必须校验 `https://` 白名单并明确告知用户即将打开外部链接，绝不静默提交敏感凭据。

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.mcp
public enum McpServerState {
    REGISTERED, AUTHENTICATING, AWAITING_USER_AUTH, CONNECTING,
    INITIALIZING, SYNCING_CAPABILITIES, READY, DEGRADED,
    RECONNECT_BACKOFF, SHUTTING_DOWN, DISCONNECTED,
    AUTH_FAILED, FAILED_PERMANENT
}

public enum McpTransportType {
    STREAMABLE_HTTP, LEGACY_HTTP_SSE, IN_PROCESS
}

public record McpServerConfig(
    String serverId,
    String displayName,
    McpTransportType transportType,
    String endpointUrl,
    Map<String, String> staticHeaders,
    @Nullable McpOAuthConfig oauthConfig,
    ToolRiskTier defaultRiskFloor,      // 强制风险下限（默认 MEDIUM）
    boolean allowSampling,              // 默认 false，按需开启
    boolean allowElicitation,           // 默认 true（需 UI 确认）
    long requestTimeoutMs               // 默认 30_000L
) {}

public record McpServerSnapshot(
    String serverId,
    McpServerState state,
    @Nullable String negotiatedProtocolVersion,
    @Nullable String mcpSessionId,
    int toolCount,
    int resourceCount,
    int promptCount,
    @Nullable String lastError
) {}
```

---

## 六、分阶段重构清单

- **P1（核心协议闭环）**：
  1. 在 `internal/kernel/mcp/` 实现纯 Java 21 `JsonRpc20Dispatcher`、`McpProtocolCodec`、`McpServerSessionFsm`、`McpClientManager`。
  2. 在 `internal/android/mcp/` 基于 OkHttp 实现 `StreamableHttpMcpTransport`（支持 `Mcp-Session-Id`、JSON/SSE 双模态响应、`Last-Event-ID` 恢复、HTTP `DELETE` 优雅关闭）及 `InProcessMcpTransport`。
  3. 实现 `McpToolBridge`（含零信任风险提权与命名空间隔离）、升级 `DefaultResourceRegistry` 支持 RFC 6570 模板与 `McpResourceBridge`、实现 `McpPromptBridge` 与 `McpElicitationBridge`。
- **P2（高阶自治与企业认证）**：
  1. 实现 OAuth 2.1（RFC 8707 Resource Indicators + Client ID Metadata Documents + PKCE）完整授权流。
  2. 实现受控 `McpSamplingBridge`（含 `tools` 支持与本地预算/HITL 审批闸门）与 MCP Long-Running Tasks 轮询状态支持。
