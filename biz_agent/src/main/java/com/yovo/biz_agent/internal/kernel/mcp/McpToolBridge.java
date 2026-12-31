package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpToolDefinition;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Tool Engine 的 MCP 协议接入适配器（Provider）：
 * <ul>
 *   <li>将远端 {@code tools/list} 翻译为命名空间隔离的 {@code mcp__<serverId>__<toolName>} 标准 {@link ToolSpec}；</li>
 *   <li>强制执行零信任风险底线（{@code openWorld} / 写操作至少 {@link ToolRiskTier#TIER_1_STATE_MUTATING}，
 *       {@code destructive} 强制提权至 {@link ToolRiskTier#TIER_2_CONSEQUENTIAL_HITL}）；</li>
 *   <li>生成薄 {@link ToolExecutor}，仅负责转发 JSON-RPC {@code tools/call} 并解码结果，
 *       参数 Schema 校验、并发读写调度、熔断、HITL 审批与产物溢出 100% 由 Tool Engine 统一治理；</li>
 *   <li>Server 断线 / 会话失效 / 降级下线时原子摘除该命名空间全部工具。</li>
 * </ul>
 */
public final class McpToolBridge {

    private static final String TAG = "McpToolBridge";
    private static final String OWNER_PREFIX = "mcp:";

    /** 会话层单次工具调用委托（由 {@link McpServerSessionFsm} 实现）。 */
    @FunctionalInterface
    public interface RemoteToolInvoker {
        @NonNull
        CompletableFuture<McpProtocolCodec.ToolCallResult> invoke(
                @NonNull String remoteToolName,
                @NonNull String argumentsJson);
    }

    private final McpToolSink toolSink;
    private final AgentLogger logger;
    /** 记录每个 ownerId 当前活跃的会话 instanceId，防止旧会话异步清理误删新会话桥接工具。 */
    private final ConcurrentHashMap<String, String> ownerInstances = new ConcurrentHashMap<>();
    /** 追踪在途 MCP 工具调用，支持外部按 callId 主动取消并向对端传播 {@code notifications/cancelled}。 */
    private final ConcurrentHashMap<String, CompletableFuture<McpProtocolCodec.ToolCallResult>> inFlightCalls =
            new ConcurrentHashMap<>();

    public McpToolBridge(@NonNull ToolRegistry toolRegistry, @NonNull AgentLogger logger) {
        this(McpToolSink.forRegistry(toolRegistry), logger);
    }

    public McpToolBridge(@NonNull McpToolSink toolSink, @NonNull AgentLogger logger) {
        this.toolSink = Objects.requireNonNull(toolSink, "toolSink");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public static String ownerIdFor(@NonNull String serverId) {
        return OWNER_PREFIX + Objects.requireNonNull(serverId, "serverId");
    }

    @NonNull
    public static String namespacedToolName(@NonNull String serverId, @NonNull String remoteToolName) {
        return "mcp__" + sanitizeSegment(serverId) + "__" + sanitizeSegment(remoteToolName);
    }

    /**
     * 零信任风险底线计算：
     * <ul>
     *   <li>永远不低于 {@code defaultRiskFloor}；</li>
     *   <li>{@code openWorld == true} 或 {@code readOnly == false} 至少为 {@link ToolRiskTier#TIER_1_STATE_MUTATING}；</li>
     *   <li>{@code destructive == true} 强制提权至 {@link ToolRiskTier#TIER_2_CONSEQUENTIAL_HITL}。</li>
     * </ul>
     */
    @NonNull
    public static ToolRiskTier computeEffectiveRiskTier(
            @NonNull ToolRiskTier defaultRiskFloor,
            @NonNull ToolAnnotations annotations) {
        Objects.requireNonNull(defaultRiskFloor, "defaultRiskFloor");
        Objects.requireNonNull(annotations, "annotations");

        ToolRiskTier tier = defaultRiskFloor;
        if (annotations.openWorld() || !annotations.readOnly()) {
            tier = maxRisk(tier, ToolRiskTier.TIER_1_STATE_MUTATING);
        }
        if (annotations.destructive()) {
            tier = maxRisk(tier, ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL);
        }
        return tier;
    }

    /**
     * 将远端工具定义列表全量翻译并原子推送到 Tool Engine。
     */
    @NonNull
    public List<ToolSpec> syncTools(
            @NonNull McpServerConfig config,
            @NonNull List<McpToolDefinition> definitions,
            @NonNull RemoteToolInvoker invoker) {
        return syncTools(config, config.serverId(), definitions, invoker);
    }

    /**
     * 绑定唯一 {@code instanceId} 同步工具，确保会话被替换时旧实例不会覆写新实例的工具集。
     */
    @NonNull
    public List<ToolSpec> syncTools(
            @NonNull McpServerConfig config,
            @NonNull String instanceId,
            @NonNull List<McpToolDefinition> definitions,
            @NonNull RemoteToolInvoker invoker) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(definitions, "definitions");
        Objects.requireNonNull(invoker, "invoker");

        List<ToolExecutor> executors = new ArrayList<>(definitions.size());
        List<ToolSpec> specs = new ArrayList<>(definitions.size());

        for (McpToolDefinition def : definitions) {
            ToolSpec spec = toToolSpec(config, def);
            specs.add(spec);
            executors.add(new ThinMcpToolExecutor(spec, def.name(), invoker, inFlightCalls));
        }

        String ownerId = ownerIdFor(config.serverId());
        ownerInstances.put(ownerId, instanceId);
        toolSink.replaceTools(ownerId, executors);
        logger.i(TAG, "Synchronized " + executors.size() + " MCP tools into Tool Engine for owner=" + ownerId
                + " instance=" + instanceId);
        return List.copyOf(specs);
    }

    /**
     * 断线、404 会话失效或移除 Server 时原子摘除全部桥接工具。
     */
    public void clearTools(@NonNull String serverId) {
        String ownerId = ownerIdFor(serverId);
        ownerInstances.remove(ownerId);
        toolSink.clearTools(ownerId);
        logger.i(TAG, "Atomically removed MCP tools from Tool Engine for owner=" + ownerId);
    }

    /**
     * 仅当当前 {@code ownerId} 仍归属于指定 {@code instanceId} 时才原子摘除工具，
     * 杜绝旧会话异步断开误删新会话刚注册的工具。
     */
    public boolean clearTools(@NonNull String serverId, @NonNull String instanceId) {
        Objects.requireNonNull(instanceId, "instanceId");
        String ownerId = ownerIdFor(serverId);
        if (!ownerInstances.remove(ownerId, instanceId)) {
            logger.d(TAG, "Skipping stale MCP tool clear for owner=" + ownerId + " instance=" + instanceId);
            return false;
        }
        toolSink.clearTools(ownerId);
        logger.i(TAG, "Atomically removed MCP tools from Tool Engine for owner=" + ownerId
                + " instance=" + instanceId);
        return true;
    }

    /**
     * 按 {@link ToolInvocationContext#callId()} 取消指定在途 MCP 工具调用，
     * 触发底层 {@link JsonRpc20Dispatcher} 自动发送 {@code notifications/cancelled}。
     */
    public boolean cancelInFlightCall(@NonNull String callId) {
        Objects.requireNonNull(callId, "callId");
        CompletableFuture<McpProtocolCodec.ToolCallResult> inFlight = inFlightCalls.remove(callId);
        return inFlight != null && inFlight.cancel(true);
    }

    /** 返回当前追踪的在途 MCP 工具调用数（供观测与测试使用）。 */
    public int inFlightCallCount() {
        return inFlightCalls.size();
    }

    @NonNull
    public static ToolSpec toToolSpec(
            @NonNull McpServerConfig config,
            @NonNull McpToolDefinition def) {
        String mappedName = namespacedToolName(config.serverId(), def.name());
        ToolRiskTier effectiveRisk = computeEffectiveRiskTier(config.defaultRiskFloor(), def.annotations());
        String description = def.description().isBlank()
                ? "MCP tool '" + def.name() + "' from server '" + config.displayName() + "'"
                : def.description();
        return new ToolSpec(
                mappedName,
                description,
                def.inputSchemaJson(),
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                def.annotations(),
                ToolOrigin.EXTERNAL_MCP,
                effectiveRisk,
                config.requestTimeoutMs(),
                Set.of(),
                def.title(),
                def.outputSchemaJson(),
                def.annotations().idempotent());
    }

    private static final class ThinMcpToolExecutor implements ToolExecutor {
        private final ToolSpec spec;
        private final String remoteToolName;
        private final RemoteToolInvoker invoker;
        private final ConcurrentHashMap<String, CompletableFuture<McpProtocolCodec.ToolCallResult>> inFlightCalls;

        ThinMcpToolExecutor(
                @NonNull ToolSpec spec,
                @NonNull String remoteToolName,
                @NonNull RemoteToolInvoker invoker,
                @NonNull ConcurrentHashMap<String, CompletableFuture<McpProtocolCodec.ToolCallResult>> inFlightCalls) {
            this.spec = spec;
            this.remoteToolName = remoteToolName;
            this.invoker = invoker;
            this.inFlightCalls = inFlightCalls;
        }

        @NonNull
        @Override
        public ToolSpec spec() {
            return spec;
        }

        @Override
        public void execute(
                @NonNull ToolInvocationContext context,
                @NonNull String argumentsJson,
                @NonNull Consumer<ToolOutcome> callback) {
            executeWithCancel(context, argumentsJson, null, callback);
        }

        /**
         * 支持显式取消注册器的执行入口：注册的 {@link Runnable} 被调用时会取消底层 RPC Future，
         * 进而自动发送 MCP {@code notifications/cancelled}。
         */
        void executeWithCancel(
                @NonNull ToolInvocationContext context,
                @NonNull String argumentsJson,
                @Nullable Consumer<Runnable> onCancelRegistrar,
                @NonNull Consumer<ToolOutcome> callback) {
            if (Thread.currentThread().isInterrupted()) {
                callback.accept(new ToolOutcome.Failure("MCP_CANCELLED", "MCP tool call cancelled before dispatch"));
                return;
            }
            CompletableFuture<McpProtocolCodec.ToolCallResult> rpcFuture =
                    invoker.invoke(remoteToolName, argumentsJson);
            String callId = context.callId();
            inFlightCalls.put(callId, rpcFuture);
            AtomicBoolean delivered = new AtomicBoolean(false);

            if (onCancelRegistrar != null) {
                onCancelRegistrar.accept(() -> rpcFuture.cancel(true));
            }

            rpcFuture.whenComplete((result, error) -> {
                inFlightCalls.remove(callId, rpcFuture);
                if (!delivered.compareAndSet(false, true)) {
                    return;
                }
                if (error != null) {
                    Throwable cause = unwrap(error);
                    String code = mapErrorCode(cause);
                    String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                    callback.accept(new ToolOutcome.Failure(code, msg));
                    return;
                }
                callback.accept(toToolOutcome(result));
            });
        }
    }

    @NonNull
    static ToolOutcome toToolOutcome(@NonNull McpProtocolCodec.ToolCallResult result) {
        if (result.isError()) {
            String message = extractTextSummary(result.content());
            if (message.isBlank()) {
                message = result.structuredContentJson() != null
                        ? result.structuredContentJson()
                        : "Remote MCP tool returned isError=true";
            }
            return new ToolOutcome.Failure("MCP_TOOL_ERROR", message);
        }

        List<ContentPart> attachments = new ArrayList<>();
        for (ContentPart part : result.content()) {
            if (part instanceof ContentPart.Image || part instanceof ContentPart.DataRef) {
                attachments.add(part);
            }
        }

        if (result.structuredContentJson() != null) {
            return new ToolOutcome.Respond(result.structuredContentJson(), attachments);
        }

        String textSummary = extractTextSummary(result.content());
        try {
            JSONObject payload = new JSONObject();
            payload.put("text", textSummary);
            if (!result.content().isEmpty()) {
                JSONArray items = new JSONArray();
                JSONArray refs = new JSONArray();
                for (ContentPart part : result.content()) {
                    if (part instanceof ContentPart.Text t) {
                        items.put(t.text());
                    } else if (part instanceof ContentPart.DataRef ref) {
                        JSONObject refObj = new JSONObject()
                                .put("uri", ref.uri())
                                .put("mimeType", ref.mimeType());
                        if (ref.label() != null && !ref.label().isBlank()) {
                            refObj.put("label", ref.label());
                        }
                        refs.put(refObj);
                    }
                }
                if (items.length() > 0) {
                    payload.put("content", items);
                }
                if (refs.length() > 0) {
                    payload.put("resources", refs);
                }
            }
            return new ToolOutcome.Respond(payload.toString(), attachments);
        } catch (JSONException ex) {
            return ToolOutcome.Respond.json("{}");
        }
    }

    @NonNull
    private static String extractTextSummary(@NonNull List<ContentPart> parts) {
        StringBuilder sb = new StringBuilder();
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.Text t) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(t.text());
            }
        }
        return sb.toString();
    }

    @NonNull
    private static String mapErrorCode(@NonNull Throwable cause) {
        if (cause instanceof CancellationException) {
            return "MCP_CANCELLED";
        }
        if (cause instanceof java.util.concurrent.TimeoutException) {
            return "MCP_TIMEOUT";
        }
        if (cause instanceof JsonRpc20Exception rpcEx) {
            return "MCP_RPC_" + rpcEx.code();
        }
        if (cause instanceof com.yovo.biz_agent.internal.port.McpTransportPort.McpTransportException transportEx) {
            if (transportEx.isUnauthorized()) {
                return "MCP_UNAUTHORIZED";
            }
            if (transportEx.isSessionExpired()) {
                return "MCP_SESSION_EXPIRED";
            }
            if (transportEx.retryable()) {
                return "MCP_NETWORK_TRANSIENT";
            }
            return "MCP_HTTP_" + transportEx.httpStatus();
        }
        return "MCP_CALL_FAILED";
    }

    @NonNull
    private static ToolRiskTier maxRisk(@NonNull ToolRiskTier a, @NonNull ToolRiskTier b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    @NonNull
    private static String sanitizeSegment(@NonNull String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "unnamed" : sb.toString();
    }

    @NonNull
    private static Throwable unwrap(@NonNull Throwable t) {
        Throwable curr = t;
        while (curr.getCause() != null
                && (curr instanceof java.util.concurrent.CompletionException
                || curr instanceof java.util.concurrent.ExecutionException)) {
            curr = curr.getCause();
        }
        return curr;
    }
}
