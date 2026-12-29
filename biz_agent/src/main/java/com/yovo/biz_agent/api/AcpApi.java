package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.acp.AcpNotification;
import com.yovo.biz_agent.model.acp.AcpRequest;
import com.yovo.biz_agent.model.acp.AcpResponse;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * ACP（Agent Client Protocol）统一 JSON-RPC 2.0 协议接缝：
 * 支持进程内直接调用与未来 WebSocket / stdio 远程传输无缝替换。
 * <p>标准方法集：
 * {@code session/new}、{@code session/load}、{@code session/prompt}、
 * {@code session/cancel}、{@code session/update}、{@code session/request_permission}、
 * {@code node/invoke}。</p>
 */
public interface AcpApi {

    String METHOD_SESSION_NEW = "session/new";
    String METHOD_SESSION_LOAD = "session/load";
    String METHOD_SESSION_PROMPT = "session/prompt";
    String METHOD_SESSION_CANCEL = "session/cancel";
    String METHOD_SESSION_UPDATE = "session/update";
    String METHOD_SESSION_REQUEST_PERMISSION = "session/request_permission";
    String METHOD_NODE_INVOKE = "node/invoke";

    /** 分发一条 ACP JSON-RPC 2.0 请求并返回异步响应。 */
    @NonNull
    CompletableFuture<AcpResponse> dispatch(@NonNull AcpRequest request);

    /** 订阅 ACP 下行通知（{@code session/update}、{@code session/request_permission}）。 */
    @NonNull
    AgentSubscription subscribeNotifications(@NonNull Consumer<AcpNotification> listener);

    /** 可选注册外部节点调用处理器以服务 {@code node/invoke} 请求。 */
    void setNodeInvokeHandler(@Nullable NodeInvokeHandler handler);

    /** 节点调用处理器契约（宿主桥接设备/端侧节点能力）。 */
    @FunctionalInterface
    interface NodeInvokeHandler {
        @NonNull
        CompletableFuture<String> invoke(@NonNull String nodeId, @NonNull String action, @NonNull String paramsJson);
    }
}
