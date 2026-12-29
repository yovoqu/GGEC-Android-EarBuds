package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpElicitationRequest;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpSamplingResponse;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * MCP 2025 外部服务接入与生命周期控制面 API。
 * <p>架构约束：MCP 工具通过 {@code McpToolBridge} 统一注入平台 Tool Engine 治理与执行，
 * 本接口聚焦连接/鉴权/生命周期管理与只读资源/提示词访问，绝不暴露绕过 Tool Engine 的工具调用旁路。</p>
 */
public interface McpApi {

    /** 宿主交互式 Elicitation UI 处理回调。 */
    @FunctionalInterface
    interface ElicitationHandler {
        @NonNull
        CompletableFuture<McpElicitationResponse> handle(@NonNull McpElicitationRequest request);
    }

    /** 宿主反向 Sampling 审批与预算限额决策。 */
    sealed interface SamplingDecision {
        record Approved(int maxAllowedTokens) implements SamplingDecision {
            public Approved {
                if (maxAllowedTokens <= 0) {
                    throw new IllegalArgumentException("maxAllowedTokens must be > 0");
                }
            }
        }

        record Rejected(@NonNull String reason) implements SamplingDecision {
            public Rejected {
                Objects.requireNonNull(reason, "reason");
            }
        }
    }

    /** 宿主反向 Sampling 授权与预算闸门。 */
    @FunctionalInterface
    interface SamplingGate {
        @NonNull
        CompletableFuture<SamplingDecision> authorize(
                @NonNull McpServerConfig config,
                @NonNull McpSamplingRequest request);
    }

    /** 宿主反向 Sampling 模型补全委托。 */
    @FunctionalInterface
    interface SamplingModelInvoker {
        @NonNull
        CompletableFuture<McpSamplingResponse> complete(@NonNull McpSamplingRequest approvedRequest);
    }

    /** 登记一个 MCP Server 配置（进入 {@code REGISTERED} 状态）。 */
    void addServer(@NonNull McpServerConfig config);

    /** 移除指定 MCP Server（若仍活跃则优雅下线并原子摘除其全部桥接能力）。 */
    void removeServer(@NonNull String serverId);

    /** 发起鉴权、传输连接、握手与能力同步，就绪后返回快照。 */
    @NonNull
    CompletableFuture<McpServerSnapshot> connect(@NonNull String serverId);

    /** 优雅断开指定 Server（释放 Session、取消在途 RPC 并原子注销工具与资源）。 */
    @NonNull
    CompletableFuture<Void> disconnect(@NonNull String serverId);

    /** 当 Server 处于 {@code AWAITING_USER_AUTH} 或 {@code AUTH_FAILED} 时，以 OAuth 回调 URI 恢复连接。 */
    @NonNull
    CompletableFuture<McpServerSnapshot> completeUserAuth(
            @NonNull String serverId,
            @NonNull String callbackUri);

    /** 主动重新同步指定 Server 的 tools / resources / resourceTemplates / prompts 能力。 */
    @NonNull
    CompletableFuture<McpServerSnapshot> refreshCapabilities(@NonNull String serverId);

    /** 列出所有已登记 MCP Server 的当前状态快照。 */
    @NonNull
    List<McpServerSnapshot> listServerSnapshots();

    /** 订阅所有 MCP Server 的状态快照变更。 */
    @NonNull
    AgentSubscription subscribeSnapshots(@NonNull Consumer<McpServerSnapshot> listener);

    /** 读取指定 MCP Server 的只读资源（支持精确 URI 与 RFC 6570 模板匹配及 TTL 缓存）。 */
    @NonNull
    CompletableFuture<List<ContentPart>> readResource(@NonNull String serverId, @NonNull String uri);

    /** 获取指定 MCP Server 的结构化提示词消息列表（{@code prompts/get}）。 */
    @NonNull
    CompletableFuture<List<McpPromptMessage>> getPrompt(
            @NonNull String serverId,
            @NonNull String promptName,
            @NonNull Map<String, String> arguments);

    /** 查询指定 Server 已发现的精确资源元数据列表。 */
    @NonNull
    List<McpResourceDefinition> listResources(@NonNull String serverId);

    /** 查询指定 Server 已发现的 RFC 6570 资源模板列表。 */
    @NonNull
    List<McpResourceTemplate> listResourceTemplates(@NonNull String serverId);

    /** 查询指定 Server 已发现的结构化提示词定义列表。 */
    @NonNull
    List<McpPromptDefinition> listPrompts(@NonNull String serverId);

    /** 注册宿主交互式 MCP Elicitation UI 处理器（传 {@code null} 恢复默认拒绝）。 */
    default void setElicitationHandler(@Nullable ElicitationHandler handler) {
    }

    /** 注册宿主 MCP Sampling 安全审批闸门与模型执行器（传 {@code null} 恢复默认 Fail-Closed 拒绝）。 */
    default void setSamplingGate(@Nullable SamplingGate gate, @Nullable SamplingModelInvoker modelInvoker) {
    }
}
