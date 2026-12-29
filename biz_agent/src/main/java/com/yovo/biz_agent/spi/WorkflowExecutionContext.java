package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.tool.ToolOutcome;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * 工作流节点执行上下文（纯公开 SPI 契约，零 internal 依赖）。
 * 为节点提供只读强类型状态、取消探测、记忆、模型、工具、子代理回调及一等 {@code interrupt()} 原语。
 */
public interface WorkflowExecutionContext {

    @NonNull
    String runId();

    @NonNull
    String graphId();

    @NonNull
    String nodeId();

    int superstep();

    /** 当前 Superstep 开始时的只读强类型状态快照（禁止原地修改，状态变更请通过 StatePatch 返回）。 */
    @NonNull
    Map<String, Object> state();

    boolean isCancelled();

    long nowMs();

    @NonNull
    MemoryApi memory();

    @NonNull
    ModelInvocationResult invokeModel(@NonNull ModelInvocationRequest request);

    @NonNull
    ToolOutcome invokeTool(@NonNull String toolName, @NonNull String argumentsJson);

    @NonNull
    SubAgentInvocationResult invokeSubAgent(@NonNull SubAgentInvocationRequest request);

    /**
     * 一等中断原语：
     * <ul>
     *   <li>首次执行时抛出 {@code WorkflowInterruptException}，由引擎原子落盘并发布 {@code PendingApproval}；</li>
     *   <li>收到 {@code WorkflowCommand.Resume} 恢复重入该节点时，直接返回人工/外部注入的恢复载荷。</li>
     * </ul>
     */
    @Nullable
    <T> T interrupt(@NonNull String prompt, @Nullable String inputSchemaJson);

    @Nullable
    default <T> T interrupt(@NonNull String prompt) {
        return interrupt(prompt, null);
    }

    void logInfo(@NonNull String message);

    record ModelInvocationRequest(
            @NonNull ModelRole role,
            @NonNull String systemPrompt,
            @NonNull String userPrompt,
            @Nullable String outputSchemaJson,
            @Nullable Double temperature,
            @Nullable Integer maxOutputTokens) {
        public ModelInvocationRequest {
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(systemPrompt, "systemPrompt");
            Objects.requireNonNull(userPrompt, "userPrompt");
        }

        @NonNull
        public static ModelInvocationRequest of(
                @NonNull ModelRole role,
                @NonNull String systemPrompt,
                @NonNull String userPrompt) {
            return new ModelInvocationRequest(role, systemPrompt, userPrompt, null, null, null);
        }
    }

    record ModelInvocationResult(
            @NonNull String text,
            @Nullable String reasoning,
            @Nullable String finishReason) {
        public ModelInvocationResult {
            Objects.requireNonNull(text, "text");
        }
    }

    record SubAgentInvocationRequest(
            @NonNull String targetAgentIdOrCapability,
            @NonNull String prompt,
            @NonNull Map<String, Object> inputs) {
        public SubAgentInvocationRequest {
            Objects.requireNonNull(targetAgentIdOrCapability, "targetAgentIdOrCapability");
            Objects.requireNonNull(prompt, "prompt");
            Map<String, Object> copy = new LinkedHashMap<>(Objects.requireNonNull(inputs, "inputs"));
            inputs = Collections.unmodifiableMap(copy);
        }
    }

    record SubAgentInvocationResult(
            boolean success,
            @NonNull String outputText,
            @NonNull Map<String, Object> outputs,
            @Nullable String errorMessage) {
        public SubAgentInvocationResult {
            Objects.requireNonNull(outputText, "outputText");
            Map<String, Object> copy = new LinkedHashMap<>(Objects.requireNonNull(outputs, "outputs"));
            outputs = Collections.unmodifiableMap(copy);
        }
    }

    /** 节点调用模型/工具/子代理时透传的真实运行身份与取消探针元数据。 */
    record InvocationMeta(
            @NonNull String runId,
            @NonNull String graphId,
            @NonNull String nodeId,
            int superstep,
            @NonNull BooleanSupplier isCancelled) {
        public InvocationMeta {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(isCancelled, "isCancelled");
        }
    }

    @FunctionalInterface
    interface ModelInvoker {
        @NonNull
        ModelInvocationResult invoke(@NonNull ModelInvocationRequest request);

        @NonNull
        default ModelInvocationResult invoke(
                @NonNull InvocationMeta meta,
                @NonNull ModelInvocationRequest request) {
            return invoke(request);
        }
    }

    @FunctionalInterface
    interface ToolInvoker {
        @NonNull
        ToolOutcome invoke(@NonNull String toolName, @NonNull String argumentsJson);

        @NonNull
        default ToolOutcome invoke(
                @NonNull InvocationMeta meta,
                @NonNull String toolName,
                @NonNull String argumentsJson) {
            return invoke(toolName, argumentsJson);
        }
    }

    @FunctionalInterface
    interface SubAgentInvoker {
        @NonNull
        SubAgentInvocationResult invoke(@NonNull SubAgentInvocationRequest request);

        @NonNull
        default SubAgentInvocationResult invoke(
                @NonNull InvocationMeta meta,
                @NonNull SubAgentInvocationRequest request) {
            return invoke(request);
        }
    }
}
