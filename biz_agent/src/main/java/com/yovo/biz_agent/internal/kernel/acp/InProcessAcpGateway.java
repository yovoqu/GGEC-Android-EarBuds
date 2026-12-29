package com.yovo.biz_agent.internal.kernel.acp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AcpApi;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.model.acp.AcpNotification;
import com.yovo.biz_agent.model.acp.AcpRequest;
import com.yovo.biz_agent.model.acp.AcpResponse;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.session.ContentPart;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 进程内 ACP（Agent Client Protocol）JSON-RPC 2.0 网关实现（实现 {@link AcpApi}）。
 * <p>完整桥接 {@code session/new}、{@code session/load}、{@code session/prompt}、{@code session/cancel}、
 * {@code session/update}、{@code session/request_permission}、{@code node/invoke}。</p>
 */
public final class InProcessAcpGateway implements AcpApi, AutoCloseable {

    private static final String TAG = "InProcessAcpGateway";

    private final ConversationApi conversationApi;
    private final RunCoordinator runCoordinator;
    private final WorkflowApi workflowApi;
    private final SessionStore sessionStore;
    private final AgentLogger logger;
    private final String defaultAgentId;
    private final CopyOnWriteArrayList<Consumer<AcpNotification>> listeners = new CopyOnWriteArrayList<>();
    private final AgentSubscription runEventSub;
    @Nullable
    private volatile NodeInvokeHandler nodeInvokeHandler;

    public InProcessAcpGateway(
            @NonNull ConversationApi conversationApi,
            @NonNull RunCoordinator runCoordinator,
            @NonNull WorkflowApi workflowApi,
            @NonNull SessionStore sessionStore,
            @NonNull AgentLogger logger,
            @NonNull String defaultAgentId) {
        this.conversationApi = Objects.requireNonNull(conversationApi, "conversationApi");
        this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator");
        this.workflowApi = Objects.requireNonNull(workflowApi, "workflowApi");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.defaultAgentId = Objects.requireNonNull(defaultAgentId, "defaultAgentId");
        this.runEventSub = runCoordinator.subscribeAll(this::onRunEvent);
    }

    @NonNull
    @Override
    public CompletableFuture<AcpResponse> dispatch(@NonNull AcpRequest request) {
        Objects.requireNonNull(request, "request");
        String id = request.id();
        try {
            JSONObject params = request.paramsJson().isBlank()
                    ? new JSONObject()
                    : new JSONObject(request.paramsJson());
            return switch (request.method()) {
                case METHOD_SESSION_NEW -> handleSessionNew(id, params);
                case METHOD_SESSION_LOAD -> handleSessionLoad(id, params);
                case METHOD_SESSION_PROMPT -> handleSessionPrompt(id, params);
                case METHOD_SESSION_CANCEL -> handleSessionCancel(id, params);
                case METHOD_SESSION_REQUEST_PERMISSION -> handlePermissionResponse(id, params);
                case METHOD_NODE_INVOKE -> handleNodeInvoke(id, params);
                default -> CompletableFuture.completedFuture(AcpResponse.error(
                        id, AcpResponse.AcpError.METHOD_NOT_FOUND,
                        "Unknown ACP method: " + request.method()));
            };
        } catch (JSONException ex) {
            return CompletableFuture.completedFuture(AcpResponse.error(
                    id, AcpResponse.AcpError.PARSE_ERROR,
                    "Invalid ACP JSON params: " + ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return CompletableFuture.completedFuture(AcpResponse.error(
                    id, AcpResponse.AcpError.INVALID_PARAMS,
                    ex.getMessage() != null ? ex.getMessage() : "Invalid params"));
        } catch (RuntimeException ex) {
            logger.w(TAG, "ACP dispatch failed method=" + request.method() + ": " + ex.getMessage());
            return CompletableFuture.completedFuture(AcpResponse.error(
                    id, AcpResponse.AcpError.INTERNAL_ERROR,
                    ex.getMessage() != null ? ex.getMessage() : "Internal error"));
        }
    }

    @NonNull
    @Override
    public AgentSubscription subscribeNotifications(@NonNull Consumer<AcpNotification> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        return () -> listeners.remove(listener);
    }

    @Override
    public void setNodeInvokeHandler(@Nullable NodeInvokeHandler handler) {
        this.nodeInvokeHandler = handler;
    }

    @Override
    public void close() {
        runEventSub.cancel();
        listeners.clear();
    }

    private CompletableFuture<AcpResponse> handleSessionNew(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        String agentId = params.optString("agentId", defaultAgentId);
        if (agentId.isBlank()) {
            agentId = defaultAgentId;
        }
        String sessionId = conversationApi.create(agentId);
        JSONObject result = new JSONObject()
                .put("sessionId", sessionId)
                .put("agentId", agentId);
        return CompletableFuture.completedFuture(AcpResponse.ok(id, result.toString()));
    }

    private CompletableFuture<AcpResponse> handleSessionLoad(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        String sessionId = requireNonBlank(params, "sessionId");
        String agentId = params.optString("agentId", defaultAgentId);
        conversationApi.openOrLoad(sessionId, agentId);
        AgentSessionRecord record = sessionStore.load(sessionId);
        int msgCount = record != null ? record.messages().size() : 0;
        JSONObject result = new JSONObject()
                .put("sessionId", sessionId)
                .put("found", record != null)
                .put("messageCount", msgCount);
        return CompletableFuture.completedFuture(AcpResponse.ok(id, result.toString()));
    }

    private CompletableFuture<AcpResponse> handleSessionPrompt(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        String sessionId = requireNonBlank(params, "sessionId");
        String text = requireNonBlank(params, "text");
        conversationApi.sendUserMessage(sessionId, List.of(new ContentPart.Text(text)), null);
        JSONObject result = new JSONObject()
                .put("sessionId", sessionId)
                .put("accepted", true);
        return CompletableFuture.completedFuture(AcpResponse.ok(id, result.toString()));
    }

    private CompletableFuture<AcpResponse> handleSessionCancel(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        String sessionId = params.optString("sessionId", "");
        String runId = params.optString("runId", "");
        String reason = params.optString("reason", "Cancelled via ACP");
        boolean cancelled = false;
        if (!runId.isBlank()) {
            cancelled = runCoordinator.cancelRun(runId, reason);
        } else if (!sessionId.isBlank()) {
            conversationApi.stopGeneration(sessionId);
            cancelled = runCoordinator.cancelSession(sessionId, reason) > 0;
        }
        JSONObject result = new JSONObject().put("cancelled", cancelled);
        return CompletableFuture.completedFuture(AcpResponse.ok(id, result.toString()));
    }

    private CompletableFuture<AcpResponse> handlePermissionResponse(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        String approvalId = requireNonBlank(params, "approvalId");
        boolean approved = params.optBoolean("approved", false);
        String modifiedArgs = params.isNull("modifiedArgsJson") ? null : params.optString("modifiedArgsJson", null);
        workflowApi.resolveToolApproval(approvalId, approved, modifiedArgs);
        JSONObject result = new JSONObject()
                .put("approvalId", approvalId)
                .put("resolved", true);
        return CompletableFuture.completedFuture(AcpResponse.ok(id, result.toString()));
    }

    private CompletableFuture<AcpResponse> handleNodeInvoke(@Nullable String id, @NonNull JSONObject params)
            throws JSONException {
        NodeInvokeHandler handler = this.nodeInvokeHandler;
        if (handler == null) {
            return CompletableFuture.completedFuture(AcpResponse.error(
                    id, AcpResponse.AcpError.INTERNAL_ERROR, "No node invoke handler registered"));
        }
        String nodeId = requireNonBlank(params, "nodeId");
        String action = requireNonBlank(params, "action");
        String payload = params.has("params") ? params.get("params").toString() : "{}";
        return handler.invoke(nodeId, action, payload)
                .thenApply(res -> AcpResponse.ok(id, res != null ? res : "{}"))
                .exceptionally(ex -> AcpResponse.error(
                        id,
                        AcpResponse.AcpError.INTERNAL_ERROR,
                        ex.getMessage() != null ? ex.getMessage() : "Node invocation failed"));
    }

    private void onRunEvent(@NonNull RunEvent event) {
        if (listeners.isEmpty()) {
            return;
        }
        try {
            if (event instanceof RunEvent.TextDelta td) {
                emitNotification(METHOD_SESSION_UPDATE, new JSONObject()
                        .put("type", "text_delta")
                        .put("runId", td.runId())
                        .put("sessionId", td.sessionId())
                        .put("agentId", td.agentId())
                        .put("delta", td.delta())
                        .toString());
            } else if (event instanceof RunEvent.StateChanged sc) {
                emitNotification(METHOD_SESSION_UPDATE, new JSONObject()
                        .put("type", "state_changed")
                        .put("runId", sc.runId())
                        .put("sessionId", sc.sessionId())
                        .put("previous", sc.previousState().name())
                        .put("current", sc.currentState().name())
                        .toString());
            } else if (event instanceof RunEvent.ApprovalRequested ar) {
                emitNotification(METHOD_SESSION_REQUEST_PERMISSION, new JSONObject()
                        .put("runId", ar.runId())
                        .put("sessionId", ar.sessionId())
                        .put("ticketCount", ar.approvals().size())
                        .toString());
            } else if (event instanceof RunEvent.RunCompleted rc) {
                emitNotification(METHOD_SESSION_UPDATE, new JSONObject()
                        .put("type", "run_completed")
                        .put("runId", rc.runId())
                        .put("sessionId", rc.sessionId())
                        .put("finalState", rc.result().finalState().name())
                        .toString());
            }
        } catch (JSONException ex) {
            logger.w(TAG, "Failed to encode ACP notification: " + ex.getMessage());
        }
    }

    private void emitNotification(@NonNull String method, @NonNull String paramsJson) {
        AcpNotification notification = AcpNotification.of(method, paramsJson);
        for (Consumer<AcpNotification> listener : listeners) {
            try {
                listener.accept(notification);
            } catch (RuntimeException ex) {
                logger.w(TAG, "ACP notification listener failed: " + ex.getMessage());
            }
        }
    }

    @NonNull
    private static String requireNonBlank(@NonNull JSONObject params, @NonNull String key) throws JSONException {
        String val = params.optString(key, "").trim();
        if (val.isEmpty()) {
            throw new IllegalArgumentException("Missing required ACP param: " + key);
        }
        return val;
    }
}
