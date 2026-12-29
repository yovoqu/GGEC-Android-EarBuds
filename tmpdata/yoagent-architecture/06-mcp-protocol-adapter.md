# 06 MCP 协议适配器（MCP Protocol Adapter）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.mcp` + `internal.android.mcp`）  
> **协议规范**：MCP `2025-11-25` / `2025-03-26` Streamable HTTP & OAuth 2.1（兼容 Legacy HTTP+SSE 与 In-Process）

---

## 一、模块定位与职责边界

MCP 协议适配器是平台连接外部标准工具、资源与提示词生态的**协议翻译与会话管理层**。它严格遵循以下边界：

- **统一注入中枢**：所有发现的远端工具以 `ToolOrigin.EXTERNAL_MCP` 形态注入 **05 工具治理与 Sentinel 引擎（`ToolPort`）**，100% 复用 Schema 校验、读写屏障、熔断限流、零信任风险提权与 HITL 审批；远端 Prompts 作为 `MCP_PROMPT_BRIDGE`（rank 30）注入 **04 技能引擎（`SkillEngineImpl`）**。
- **独立长连接池**：GET SSE 长连接运行在专属 **`McpSsePool`** 中，与通用 HTTP / 模型流 / Tool 执行池物理隔离，杜绝资源饥饿。
- **五大原语完整闭环**：`Tools`、`Resources (RFC 6570 Level 1–4)`、`Prompts`、`Elicitation (Form / URL)` 与 `Sampling (+ Tools)` 全部配备安全门禁与对外注入契约。

---

## 二、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_API["对外控制面与安全 SPI"]
        McpApi["McpApi\naddServer / removeServer / connect / disconnect\nlistServerSnapshots / refreshCapabilities\nsetElicitationHandler / setSamplingGate"]
        AuthSpi["McpAuthProvider SPI\nBearer / API Key / OAuth 2.1 (PKCE + RFC 8707 + RFC 9728 Metadata)"]
    end

    subgraph L3_BRIDGES["五大原语安全桥接层"]
        B_Tool["McpToolBridge -> ToolPort\nmcp__<serverId>__<name> + 零信任风险下限"]
        B_Res["McpResourceBridge -> ResourceRegistry\n精确 URI + RFC 6570 Level 1-4 模板发现 + LRU 缓存 + unsubscribe"]
        B_Prompt["McpPromptBridge -> SkillEngineImpl\n动态 SkillSource (MCP_PROMPT_BRIDGE)"]
        B_Elicit["McpElicitationBridge -> GovernanceApi\nForm Schema / HTTPS URL 交互弹窗"]
        B_Sample["McpSamplingBridge -> BudgetGovernor + HITL\n受控反向补全 (限额 + 人工确认)"]
    end

    subgraph L2_KERNEL["协议内核 (Pure Java 21)"]
        Mgr["McpClientManager (多 Server 池 + 代际隔离原子替换)"]
        Fsm["McpServerSessionFsm (Generation-Fenced 生命周期 + 软重连)"]
        Rpc["JsonRpc20Dispatcher (单条与批量 JSON-RPC 2.0 / $/cancelRequest)"]
        Codec["McpProtocolCodec (2025-11-25 / 2025-03-26 协商)"]
        Tmpl["Rfc6570UriTemplateMatcher (Level 1-4 + * 展开符)"]
    end

    subgraph L1_PORT["传输层抽象端口 (McpTransportPort)"]
        TPort["McpTransportPort.Factory (严格按 McpTransportType 分发)"]
    end

    subgraph L0_IMPL["传输实现层"]
        T_Http["StreamableHttpMcpTransport\n(OkHttp + 独立 McpSsePool + Mcp-Session-Id + Last-Event-ID + retry)"]
        T_Sse["LegacyHttpSseMcpTransport (2024-11-05)"]
        T_InProc["InProcessMcpTransport (同进程 / 单测)"]
    end

    McpApi --> Mgr
    AuthSpi --> T_Http
    Mgr --> Fsm --> Rpc --> Codec
    Fsm --> B_Tool & B_Res & B_Prompt
    B_Res --> Tmpl
    Rpc --> B_Elicit & B_Sample
    Rpc --> TPort
    TPort -.实现.-> T_Http & T_Sse & T_InProc
```

---

## 三、核心状态机设计

### 3.1 代际安全单 Server 生命周期 FSM（`McpServerSessionFsm`）

每次 `connect()` 或重连递增单调 **`generation`**。所有失败/超时/断线回调必须在**持有 `stateLock` 且验证 `isCurrentGeneration(generation)` 之后**才允许执行状态迁移与 `clearBridgedCapabilities()`，确保旧回调永不破坏新连接能力。

```mermaid
stateDiagram-v2
    [*] --> REGISTERED : addServer(config)

    REGISTERED --> AUTHENTICATING : connect() (需要令牌获取或刷新)
    REGISTERED --> CONNECTING : connect() (免鉴权或静态凭据就绪)

    AUTHENTICATING --> AWAITING_USER_AUTH : 需交互式 OAuth 2.1 PKCE 登录 (含 RFC 9728 发现)
    AUTHENTICATING --> CONNECTING : AccessToken 就绪
    AUTHENTICATING --> AUTH_FAILED : 鉴权失败

    AWAITING_USER_AUTH --> CONNECTING : 用户完成授权
    AWAITING_USER_AUTH --> DISCONNECTED : 取消或超时

    CONNECTING --> INITIALIZING : 传输就绪 -> 发 initialize(protocolVersion, capabilities)
    CONNECTING --> RECONNECT_BACKOFF : 网络不可达 / HTTP 5xx

    INITIALIZING --> SYNCING_CAPABILITIES : 收到 InitializeResult -> 发 notifications/initialized
    INITIALIZING --> FAILED_PERMANENT : 协议版本不兼容 / 400 拒绝

    SYNCING_CAPABILITIES --> READY : 拉取 tools/resources/resourceTemplates/prompts 并原子注册桥接

    READY --> SYNCING_CAPABILITIES : 收到 list_changed 通知热刷新
    READY --> SSE_SOFT_RECONNECTING : 服务端正常关闭空闲 GET SSE (EOF) — 保留会话与工具!
    READY --> DEGRADED : 心跳 ping 超时 (统一读写策略: 暂停工具/资源/提示词远端派发)
    READY --> AUTHENTICATING : HTTP 401 (携带 WWW-Authenticate 给 McpAuthProvider)
    READY --> RECONNECT_BACKOFF : HTTP 404 Session Expired 或严重断链 (清空 Mcp-Session-Id)
    READY --> SHUTTING_DOWN : disconnect() / removeServer()

    SSE_SOFT_RECONNECTING --> READY : 携带 Last-Event-ID 与 retry 退避重连 GET SSE 成功
    SSE_SOFT_RECONNECTING --> RECONNECT_BACKOFF : 软重连连续失败 -> 升级为全量会话重连

    DEGRADED --> READY : ping 恢复成功
    DEGRADED --> RECONNECT_BACKOFF : 探活连续失败

    RECONNECT_BACKOFF --> CONNECTING : 指数退避 + 抖动 (1s -> 60s)
    RECONNECT_BACKOFF --> SHUTTING_DOWN : disconnect()

    SHUTTING_DOWN --> DISCONNECTED : 发送 unsubscribe + HTTP DELETE + 在锁内注销当前代际桥接 + 取消在途 RPC
    AUTH_FAILED --> AUTHENTICATING : 用户重试授权
    DISCONNECTED --> [*]
```

---

## 四、关键不变量与协议细节

1. **代际隔离原子替换**：`McpClientManager.addServer()` 覆盖同 `serverId` 时，先分配唯一 `instanceId`；旧实例退出回调仅允许清理自身 `instanceId` 注册的桥接项，绝不误删新实例工具。
2. **SSE 软重连与标准解析**：
   - `StreamableHttpMcpTransport` 正确解析 `retry:` 退避提示与空 `id:` 字段重置 `lastEventId`；
   - 服务端正常发送 EOF 关闭空闲 GET SSE 时仅进入 `SSE_SOFT_RECONNECTING`，使用 `Last-Event-ID` 续连，不拆除整个 MCP 会话与已注册工具。
3. **JSON-RPC 2.0 完备性**：`JsonRpc20Dispatcher` 支持单对象与批量数组 `[...]` 响应分发、请求超时与 `notifications/cancelled`。
4. **模板资源准确发现与错误透传**：`ResourceRegistry.listAll()` 同时返回精确 URI 资源与 RFC 6570 模板描述符；匹配模板但远端返回权限/网络错误时**原样透传真实错误**，不掩盖为 `not found`；下线时主动调用 `unsubscribeResource`。
5. **双向高级原语安全边界**：
   - `McpElicitationBridge` 通过 `GovernanceApi` 投递表单/URL 确认（URL 严格限制 `https://` 白名单）；
   - `McpSamplingBridge` 默认关闭，开启后必经 `BudgetGovernor` 限额与 HITL 人工确认；
   - `McpAuthProvider` 完整接收 `WWW-Authenticate` 挑战头以执行 RFC 9728 Protected Resource Metadata 自动发现。

---

## 五、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.mcp;

public enum McpServerState {
    REGISTERED, AUTHENTICATING, AWAITING_USER_AUTH, CONNECTING,
    INITIALIZING, SYNCING_CAPABILITIES, READY, SSE_SOFT_RECONNECTING,
    DEGRADED, RECONNECT_BACKOFF, SHUTTING_DOWN, DISCONNECTED,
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
    ToolRiskTier defaultRiskFloor,      // 默认 TIER_1_STATE_MUTATING
    boolean allowSampling,              // 默认 false
    boolean allowElicitation,           // 默认 true
    long requestTimeoutMs               // 默认 30_000L
) {}
```

```java
package com.yovo.biz_agent.spi;

public interface McpAuthProvider {
    CompletableFuture<AuthHeader> resolveAuth(
        String serverId,
        String endpointUrl,
        @Nullable McpOAuthConfig oauthConfig,
        @Nullable String wwwAuthenticateChallenge
    );
    record AuthHeader(String name, String value, long expiresAtMs) {}
}
```
