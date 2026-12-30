package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * 实时全双工客户端委派处理器（包内高内聚协作者）：
 * <ul>
 *   <li>委派创建时捕获并校验 {@code activeTurnEpoch}，挂起 {@link TurnEngine} 看门狗与 {@link RealtimeDrainController} 兜底定时器；</li>
 *   <li>将委派临时会话内的 HITL 审批票据同步暴露至 {@link RealtimeToolBridge}，使 {@code AgentSessionSnapshot} 实时呈现
 *       {@code pendingApproval} 与 {@link TurnActivityStage#AWAITING_APPROVAL}；</li>
 *   <li>委派完成或失败后按需恢复看门狗/兜底回收并执行统一 {@code onTurnSettledIdle} 收敛。</li>
 * </ul>
 */
final class RealtimeDelegationHandler {

    private static final String TAG = "RealtimeDelegationHandler";

    private final long gen;
    private final RealtimeSessionState state;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    @Nullable
    private final RealtimeDelegationPort delegationPort;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final RealtimeInboundRouter.Actions actions;
    private final Function<String, String> outputSanitizer;
    private final Function<String, String> textRedactor;

    RealtimeDelegationHandler(
            long gen,
            @NonNull RealtimeSessionState state,
            @NonNull RealtimeReconnectPolicy reconnectPolicy,
            @NonNull RealtimeDrainController drainController,
            @Nullable RealtimeDelegationPort delegationPort,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull RealtimeInboundRouter.Actions actions,
            @NonNull Function<String, String> outputSanitizer,
            @NonNull Function<String, String> textRedactor) {
        this.gen = gen;
        this.state = state;
        this.reconnectPolicy = reconnectPolicy;
        this.drainController = drainController;
        this.delegationPort = delegationPort;
        this.logger = logger;
        this.actorExecutor = actorExecutor;
        this.actions = actions;
        this.outputSanitizer = outputSanitizer;
        this.textRedactor = textRedactor;
    }

    void handleDelegationCreated(
            @NonNull String delegationId,
            @NonNull String delegationType,
            @Nullable String target,
            @Nullable String payloadJson) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null
                    || state.sessionId == null
                    || state.channel == null) {
                return;
            }
            // 仅接管客户端委派（云端托管 responses 委派由远端自行闭环，仅做状态观测）
            if ("responses".equalsIgnoreCase(target)) {
                logger.i(TAG, "Observed server-managed responses delegation id=" + delegationId);
                state.turnEngine.setActivityStage(TurnActivityStage.DELEGATING, delegationId);
                actions.publishSnapshot();
                return;
            }
            state.responseLedger.clearLiveInterruptSuppression();
            state.responseLedger.clearLiveAmbientSuppression();
            // 委派执行期间挂起 TurnEngine 看门狗与 DrainController 兜底定时器，防止长任务或 60s HITL 审批被误杀
            state.turnEngine.suspendWatchdogsForTools();
            drainController.suspendFallback();

            // 第一时间下发静默 thinking 确认，抑制快脑自行猜测或空口承诺
            if (state.channel.supportsLiveContextInjection()) {
                state.channel.appendThinking(
                        "Backend agent accepted this request and is checking available tools and context.",
                        delegationId);
            }
            state.turnEngine.setActivityStage(TurnActivityStage.DELEGATING, delegationId);

            if (delegationPort == null) {
                actions.publishSnapshot();
                drainController.resumeFallback();
                String fallbackGoal = RealtimeContextBuilder.buildDelegationFallbackGoal(state, target, payloadJson);
                String taskId = actions.escalateToReasoner(fallbackGoal, payloadJson, 8);
                if (taskId == null && state.channel.supportsLiveContextInjection()) {
                    state.channel.appendCommentary(
                            "Sorry, my backend assistant is temporarily unavailable right now.",
                            delegationId);
                }
                return;
            }

            List<ToolSpec> delegatableTools = actions.collectDelegatableTools();
            PerceivedMediaFrame visualFrame = actions.captureFreshVisualFrameForDelegation();
            RealtimeDelegationPort.DelegationRequest req = new RealtimeDelegationPort.DelegationRequest(
                    delegationId,
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id(),
                    delegationType,
                    target,
                    payloadJson,
                    state.snapshotSessionMessages(),
                    state.liveUserText != null ? state.liveUserText : state.lastTurnUserText,
                    visualFrame,
                    delegatableTools);

            logger.i(TAG, "Client delegation accepted id=" + delegationId
                    + " type=" + delegationType
                    + " target=" + target
                    + " visual=" + (visualFrame != null)
                    + " tools=" + delegatableTools.size());

            AgentSubscription sub = delegationPort.execute(req, new RealtimeDelegationPort.ProgressSink() {
                @Override
                public void onSilentProgress(@NonNull String id, @NonNull String statusText) {
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen)
                                || state.channel == null
                                || state.logicalSession.isPaused()) {
                            return;
                        }
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendThinking(statusText, id);
                        }
                    });
                }

                @Override
                public void onApprovalPrompt(@NonNull String id, @NonNull PendingApproval approval) {
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        state.responseLedger.clearLiveAmbientSuppression();
                        state.toolBridge.trackDelegatedApproval(id, approval);
                        String prompt = "Before executing " + approval.toolName()
                                + ", please confirm or deny the approval request on your screen.";
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(prompt, id);
                        }
                        actions.publishSnapshot();
                    });
                }

                @Override
                public void onCompleted(@NonNull String id, @NonNull String speakableResult) {
                    actorExecutor.execute(() -> {
                        state.finishDelegation(id);
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        boolean allIdle = !state.hasActiveDelegations() && !state.toolBridge.hasInFlightTools();
                        if (allIdle) {
                            drainController.resumeFallback();
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        state.responseLedger.clearLiveAmbientSuppression();
                        String safe = outputSanitizer.apply(speakableResult);
                        String delivery = safe.isBlank() ? "Done." : safe;
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(delivery, id);
                        } else {
                            state.channel.sendToolOutput(id, delivery);
                        }
                        if (allIdle) {
                            if (state.turnEngine.isResponseActive()) {
                                state.turnEngine.setActivityStage(TurnActivityStage.THINKING_FAST, null);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                            } else {
                                state.turnEngine.setActivityStage(TurnActivityStage.IDLE, null);
                                if (actions.onTurnSettledIdle()) {
                                    return;
                                }
                            }
                        }
                        actions.publishSnapshot();
                    });
                }

                @Override
                public void onFailed(@NonNull String id, @NonNull String errorSummary) {
                    actorExecutor.execute(() -> {
                        state.finishDelegation(id);
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        boolean allIdle = !state.hasActiveDelegations() && !state.toolBridge.hasInFlightTools();
                        if (allIdle) {
                            drainController.resumeFallback();
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        state.responseLedger.clearLiveAmbientSuppression();
                        String safeErr = textRedactor.apply(errorSummary);
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(
                                    "I could not complete that backend task: " + safeErr, id);
                        }
                        if (allIdle && !state.turnEngine.isResponseActive()) {
                            state.turnEngine.onTurnSettled("delegation_failed", "id=" + id);
                            if (actions.onTurnSettledIdle()) {
                                return;
                            }
                        }
                        actions.publishSnapshot();
                    });
                }
            });
            state.registerDelegation(delegationId, sub);
            actions.publishSnapshot();
        });
    }

    void handleDelegationCompleted(@NonNull String delegationId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            logger.i(TAG, "Server acknowledged delegation completed id=" + delegationId);
            if (!state.hasActiveDelegations() && !state.toolBridge.hasInFlightTools()) {
                drainController.resumeFallback();
                if (!state.turnEngine.isResponseActive()) {
                    state.turnEngine.onTurnSettled("delegation_completed", "id=" + delegationId);
                    if (actions.onTurnSettledIdle()) {
                        return;
                    }
                    actions.publishSnapshot();
                }
            }
        });
    }
}
