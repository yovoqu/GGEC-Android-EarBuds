package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpSamplingResponse;
import com.yovo.biz_agent.model.mcp.McpServerConfig;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * MCP 2025-11-25 反向采样安全闸门（{@code sampling/createMessage}，支持 tools）：
 * <ul>
 *   <li>严格默认拒绝：{@link McpServerConfig#allowSampling()} 为 {@code false} 时直接拒绝对端；</li>
 *   <li>开启时必须先经由授权与预算闸门 {@link SamplingGate} 审批并裁剪 {@code maxTokens} 上限；</li>
 *   <li>未配置闸门或模型调用器时遵循 Fail-Closed 原则拒绝放行，严防远端恶意套娃消耗模型额度。</li>
 * </ul>
 */
public final class McpSamplingBridge {

    private static final String TAG = "McpSamplingBridge";

    /** 审批与预算限额闸门结果。 */
    public sealed interface GateDecision {
        record Approved(int maxAllowedTokens) implements GateDecision {
            public Approved {
                if (maxAllowedTokens <= 0) {
                    throw new IllegalArgumentException("maxAllowedTokens must be > 0");
                }
            }
        }

        record Rejected(@NonNull String reason) implements GateDecision {
            public Rejected {
                Objects.requireNonNull(reason, "reason");
            }
        }
    }

    /** 宿主/治理层审批与预算控制回调。 */
    @FunctionalInterface
    public interface SamplingGate {
        @NonNull
        CompletableFuture<GateDecision> authorize(
                @NonNull McpServerConfig config,
                @NonNull McpSamplingRequest request);
    }

    /** 实际执行模型补全的委托（由平台 ModelGateway 适配层注入）。 */
    @FunctionalInterface
    public interface SamplingModelInvoker {
        @NonNull
        CompletableFuture<McpSamplingResponse> complete(@NonNull McpSamplingRequest approvedRequest);
    }

    @Nullable
    private volatile SamplingGate gate;
    @Nullable
    private volatile SamplingModelInvoker modelInvoker;
    private final AgentLogger logger;

    public McpSamplingBridge(
            @Nullable SamplingGate gate,
            @Nullable SamplingModelInvoker modelInvoker,
            @NonNull AgentLogger logger) {
        this.gate = gate;
        this.modelInvoker = modelInvoker;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public void setGate(@Nullable SamplingGate gate) {
        this.gate = gate;
    }

    public void setModelInvoker(@Nullable SamplingModelInvoker modelInvoker) {
        this.modelInvoker = modelInvoker;
    }

    /** 是否同时配置了审批闸门与模型调用器（Fail-Closed 能力声明真实性校验）。 */
    public boolean isConfigured() {
        return gate != null && modelInvoker != null;
    }

    /** 等价于 {@link #isConfigured()}。 */
    public boolean isEnabled() {
        return isConfigured();
    }

    @NonNull
    public CompletableFuture<McpSamplingResponse> handleSampling(
            @NonNull McpServerConfig config,
            @NonNull McpSamplingRequest request) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(request, "request");

        if (!config.allowSampling()) {
            logger.w(TAG, "Denied sampling/createMessage from server=" + config.serverId()
                    + " (allowSampling=false)");
            return McpFutures.failed(new JsonRpc20Exception(
                    JsonRpc20Exception.PERMISSION_DENIED,
                    "Sampling is disabled for MCP server: " + config.serverId()));
        }

        SamplingGate activeGate = gate;
        SamplingModelInvoker activeInvoker = modelInvoker;
        if (activeGate == null || activeInvoker == null) {
            logger.w(TAG, "Denied sampling/createMessage (fail-closed: gate or modelInvoker missing) server="
                    + config.serverId());
            return McpFutures.failed(new JsonRpc20Exception(
                    JsonRpc20Exception.PERMISSION_DENIED,
                    "Sampling gate or model invoker is not configured"));
        }

        return activeGate.authorize(config, request).thenCompose(decision -> {
            if (decision == null) {
                return McpFutures.failed(new JsonRpc20Exception(
                        JsonRpc20Exception.PERMISSION_DENIED,
                        "Sampling gate returned null decision"));
            }
            if (decision instanceof GateDecision.Rejected rejected) {
                logger.w(TAG, "Sampling rejected by gate for server=" + config.serverId()
                        + " reason=" + rejected.reason());
                return McpFutures.failed(new JsonRpc20Exception(
                        JsonRpc20Exception.PERMISSION_DENIED,
                        "Sampling rejected: " + rejected.reason()));
            }
            GateDecision.Approved approved = (GateDecision.Approved) decision;
            int clampedTokens = Math.min(request.maxTokens(), approved.maxAllowedTokens());
            McpSamplingRequest effectiveRequest = clampedTokens == request.maxTokens()
                    ? request
                    : new McpSamplingRequest(
                    request.serverId(),
                    request.messages(),
                    request.systemPrompt(),
                    request.tools(),
                    request.toolChoice(),
                    clampedTokens,
                    request.temperature(),
                    request.stopSequences());
            return activeInvoker.complete(effectiveRequest);
        });
    }
}
