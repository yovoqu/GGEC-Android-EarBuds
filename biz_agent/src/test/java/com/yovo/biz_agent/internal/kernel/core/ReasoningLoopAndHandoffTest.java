package com.yovo.biz_agent.internal.kernel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.ContextBudgetReport;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class ReasoningLoopAndHandoffTest {

    @Test
    public void fullStateMachineWithApprovalHandoffAndEscalationWorksEndToEnd() throws Exception {
        AtomicLong now = new AtomicLong(10_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.triage", "Triage Agent", Set.of("triage")));
        registry.register(simplePlugin("agent.specialist", "Specialist Agent", Set.of("billing")));

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();
        ModelRouter router = createTwoEndpointRouter(now);

        AtomicInteger modelStep = new AtomicInteger(0);
        ModelGatewayPort gateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            int step = modelStep.incrementAndGet();
            if (step == 1) {
                listener.onToolCall("call_approve", "approve_and_handoff", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(100, 20, 120, 0));
            } else if (step == 2) {
                // 此步已原子切换为 agent.specialist 并重新装配其上下文
                assertTrue(req.systemPrompt().contains("Specialist Agent"));
                listener.onToolCall("call_escalate", "ask_reasoner", "{\"q\":\"complex\"}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(150, 25, 175, 0));
            } else {
                // 验证真实 Reasoner 推理结果已回传至模型上下文（非假占位 JSON）
                boolean sawRealAnalysis = req.messages().stream()
                        .anyMatch(m -> m.role() == AgentMessage.Role.TOOL
                                && m.parts().stream().anyMatch(p -> p instanceof ContentPart.ToolOutput to
                                && to.resultJson().contains("DEEP_ANALYSIS_42")));
                assertTrue("Model must receive real reasoner analysis", sawRealAnalysis);
                listener.onReasoningDelta("Synthesizing...");
                listener.onTextDelta("Final specialist answer");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(180, 40, 220, 15));
            }
        });

        CountDownLatch approvalRequestedLatch = new CountDownLatch(1);
        FakeToolPort toolPort = new FakeToolPort((calls, ctx, cb) -> {
            ToolCallRequest first = calls.get(0);
            if ("approve_and_handoff".equals(first.toolName())) {
                PendingApproval ticket = new PendingApproval(
                        "ticket_1", ctx.sessionId(), ctx.agentId(), first.callId(),
                        first.toolName(), first.rawArgumentsJson(),
                        ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, now.get());
                cb.accept(new ToolBatchDispatchResult.SuspendedForApproval(List.of(ticket), List.of()));
            } else {
                ToolCallOutput escOut = new ToolCallOutput(
                        first.callId(), first.toolName(), ToolInvocationState.SUCCEEDED,
                        new ToolOutcome.EscalateToReasoner("Solve complex billing", "extra", 8),
                        "{}", null, 5L, 0);
                cb.accept(new ToolBatchDispatchResult.Completed(List.of(escOut)));
            }
        });
        toolPort.onApprovalResolve = (res, outCb) -> {
            ToolCallOutput handoffOut = new ToolCallOutput(
                    "call_approve", "approve_and_handoff", ToolInvocationState.SUCCEEDED,
                    new ToolOutcome.Handoff("agent.specialist", "Needs billing specialist", Map.of("tier", "vip")),
                    "{}", null, 10L, 0);
            if (outCb != null) {
                outCb.accept(handoffOut);
            }
            return true;
        };

        ReasonerEscalator escalator = req -> CompletableFuture.completedFuture(
                ReasonerEscalator.EscalationResult.success("DEEP_ANALYSIS_42", new AgentUsage(60, 30, 90, 20)));

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                escalator, HostPersonaOverride.NONE);

        List<AgentRunState> visitedStates = new ArrayList<>();
        List<RunEvent> events = new ArrayList<>();
        ReasoningLoop.ApprovalBridge approvalBridge = new ReasoningLoop.ApprovalBridge(toolPort);
        CancellationScope scope = CancellationScope.root("run-full");

        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<RunResult> future = CompletableFuture.supplyAsync(() -> loop.execute(
                    "run_1",
                    RunRequest.ofText("sess_full", "agent.triage", "Help with billing", now.get()),
                    scope,
                    approvalBridge,
                    new ReasoningLoop.RunSink() {
                        @Override
                        public void onStateChanged(
                                @NonNull AgentRunState previous,
                                @NonNull AgentRunState current,
                                @Nullable String reason) {
                            visitedStates.add(current);
                            if (current == AgentRunState.AWAITING_APPROVAL) {
                                approvalRequestedLatch.countDown();
                            }
                        }

                        @Override
                        public void onEvent(@NonNull RunEvent event) {
                            events.add(event);
                        }
                    }), bg);

            assertTrue(approvalRequestedLatch.await(3, TimeUnit.SECONDS));
            assertTrue(approvalBridge.resolve(ApprovalResolution.allowOnce("ticket_1")));

            RunResult result = future.get(5, TimeUnit.SECONDS);
            assertEquals(AgentRunState.COMPLETED, result.finalState());
            assertEquals("agent.specialist", result.finalAgentId());
            assertEquals(1, result.handoffCount());
            assertEquals(3, result.reasoningSteps());
            assertEquals(2, result.toolCallCount());
            assertNotNull(result.finalAssistantMessage());
            assertEquals("Final specialist answer", result.finalAssistantMessage().plainText());
            assertEquals(100 + 150 + 180 + 60, result.totalUsage().inputTokens());

            // 验证完整状态轨迹覆盖全部核心运行态
            assertTrue(visitedStates.contains(AgentRunState.PREPARING));
            assertTrue(visitedStates.contains(AgentRunState.REASONING));
            assertTrue(visitedStates.contains(AgentRunState.EXECUTING_TOOLS));
            assertTrue(visitedStates.contains(AgentRunState.AWAITING_APPROVAL));
            assertTrue(visitedStates.contains(AgentRunState.DELEGATING));
            assertTrue(visitedStates.contains(AgentRunState.FINALIZING));
            assertTrue(visitedStates.contains(AgentRunState.COMPLETED));

            assertTrue(events.stream().anyMatch(e -> e instanceof RunEvent.HandoffOccurred));
            assertTrue(events.stream().anyMatch(e -> e instanceof RunEvent.ApprovalRequested));
            assertTrue(events.stream().anyMatch(e -> e instanceof RunEvent.DelegationStarted));

            AgentSessionRecord saved = sessionStore.load("sess_full");
            assertNotNull(saved);
            assertEquals("agent.specialist", saved.primaryAgentId());
            assertEquals("vip", saved.metadata().get("tier"));
            assertTrue(ReasoningLoop.findDanglingToolCallIds(saved.messages()).isEmpty());
        } finally {
            bg.shutdownNow();
        }
    }

    @Test
    public void handoffPingPongRespectsMaxDepthCap() {
        AtomicLong now = new AtomicLong(20_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.a", "Agent A", Set.of("a")));
        registry.register(simplePlugin("agent.b", "Agent B", Set.of("b")));

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();
        ModelRouter router = createTwoEndpointRouter(now);

        AtomicInteger step = new AtomicInteger(0);
        ModelGatewayPort gateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            int n = step.incrementAndGet();
            String target = (n % 2 == 1) ? "agent.b" : "agent.a";
            listener.onToolCall("call_" + n, "handoff_tool", "{\"target\":\"" + target + "\"}");
            listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(50, 10, 60, 0));
        });

        FakeToolPort toolPort = new FakeToolPort((calls, ctx, cb) -> {
            ToolCallRequest req = calls.get(0);
            String target = req.rawArgumentsJson().contains("agent.b") ? "agent.b" : "agent.a";
            ToolCallOutput out = new ToolCallOutput(
                    req.callId(), req.toolName(), ToolInvocationState.SUCCEEDED,
                    new ToolOutcome.Handoff(target, "ping-pong", Map.of()),
                    "{}", null, 1L, 0);
            cb.accept(new ToolBatchDispatchResult.Completed(List.of(out)));
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        RunBudget budget = new RunBudget(10, 10, 2, 64_000, 30_000L);
        RunResult result = loop.execute(
                "run_pingpong",
                RunRequest.ofText("sess_pp", "agent.a", "Ping pong", budget, now.get()),
                CancellationScope.root("pp"),
                new ReasoningLoop.ApprovalBridge(toolPort),
                NO_OP_SINK);

        assertEquals(AgentRunState.FAILED, result.finalState());
        assertNotNull(result.error());
        assertEquals(AgentError.Kind.BUDGET_EXCEEDED, result.error().kind());
        assertEquals(2, result.handoffCount());
        AgentSessionRecord saved = sessionStore.load("sess_pp");
        assertNotNull(saved);
        assertTrue(ReasoningLoop.findDanglingToolCallIds(saved.messages()).isEmpty());
    }

    @Test
    public void cancelDuringAwaitingApprovalAtomicallyPairsDanglingToolCallIds() throws Exception {
        AtomicLong now = new AtomicLong(30_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.main", "Main", Set.of()));

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();
        ModelRouter router = createTwoEndpointRouter(now);

        ModelGatewayPort gateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            listener.onToolCall("call_read", "read_info", "{}");
            listener.onToolCall("call_danger", "delete_all", "{}");
            listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(80, 20, 100, 0));
        });

        CountDownLatch suspendedLatch = new CountDownLatch(1);
        FakeToolPort toolPort = new FakeToolPort((calls, ctx, cb) -> {
            ToolCallOutput readDone = new ToolCallOutput(
                    "call_read", "read_info", ToolInvocationState.SUCCEEDED,
                    ToolOutcome.Respond.json("{\"ok\":true}"), "{\"ok\":true}", null, 2L, 0);
            PendingApproval ticket = new PendingApproval(
                    "t_danger", ctx.sessionId(), ctx.agentId(), "call_danger",
                    "delete_all", "{}", ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, now.get());
            cb.accept(new ToolBatchDispatchResult.SuspendedForApproval(List.of(ticket), List.of(readDone)));
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        CancellationScope scope = CancellationScope.root("cancel-hitl");
        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<RunResult> future = CompletableFuture.supplyAsync(() -> loop.execute(
                    "run_cancel_hitl",
                    RunRequest.ofText("sess_cancel", "agent.main", "Do risky thing", now.get()),
                    scope,
                    new ReasoningLoop.ApprovalBridge(toolPort),
                    new ReasoningLoop.RunSink() {
                        @Override
                        public void onStateChanged(
                                @NonNull AgentRunState previous,
                                @NonNull AgentRunState current,
                                @Nullable String reason) {
                            if (current == AgentRunState.AWAITING_APPROVAL) {
                                suspendedLatch.countDown();
                            }
                        }

                        @Override
                        public void onEvent(@NonNull RunEvent event) {
                        }
                    }), bg);

            assertTrue(suspendedLatch.await(3, TimeUnit.SECONDS));
            scope.cancel("user_cancelled_approval");

            RunResult result = future.get(3, TimeUnit.SECONDS);
            assertEquals(AgentRunState.CANCELLED, result.finalState());

            AgentSessionRecord saved = sessionStore.load("sess_cancel");
            assertNotNull(saved);
            // 绝对不能留下悬空 tool_call_id（call_read 已完成，call_danger 必须成对补齐 tool_result(cancelled)）
            assertTrue(
                    "SessionStore must contain zero dangling tool_call_ids",
                    ReasoningLoop.findDanglingToolCallIds(saved.messages()).isEmpty());
            long toolMsgCount = saved.messages().stream()
                    .filter(m -> m.role() == AgentMessage.Role.TOOL)
                    .count();
            assertEquals(2L, toolMsgCount);
        } finally {
            bg.shutdownNow();
        }
    }

    @Test
    public void preFirstToken429AutomaticallyFailsOverAndPostFirstTokenDoesNotSwitch() {
        AtomicLong now = new AtomicLong(40_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.chat", "Chat", Set.of()));

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();
        EndpointCircuitBreaker breaker = new EndpointCircuitBreaker(now::get, 3, 30_000L);
        ModelRouter router = createTwoEndpointRouterWithBreaker(breaker);

        // 验证 429 冷却默认 15s 与 resolveForRole
        ModelRequirement reasonerReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.REASONING),
                ModelTier.REASONING,
                0);
        ModelResolution roleRes = router.resolveForRole(ModelRole.REASONER, reasonerReq);
        assertTrue(roleRes instanceof ModelResolution.Resolved);
        assertEquals("secondary", ((ModelResolution.Resolved) roleRes).endpoint().descriptor().ref().providerId());

        // 场景 1：主端点在吐出首字前返回 429(retryAfter=20s) -> 自动切换至备选健康端点并成功
        List<String> calledProviders = new ArrayList<>();
        ModelGatewayPort failoverGateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            String provider = endpoint.descriptor().ref().providerId();
            calledProviders.add(provider);
            if ("primary".equals(provider)) {
                listener.onError(AgentError.rateLimited("HTTP 429 Too Many Requests", 20_000L));
            } else {
                listener.onTextDelta("Recovered from secondary");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(40, 15, 55, 0));
            }
        });

        ReasoningLoop failoverLoop = new ReasoningLoop(
                contextPort, new FakeToolPort((c, ctx, cb) -> cb.accept(new ToolBatchDispatchResult.Completed(List.of()))),
                failoverGateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        RunResult res1 = failoverLoop.execute(
                "run_failover",
                RunRequest.ofText("sess_fo", "agent.chat", "Hello", now.get()),
                CancellationScope.root("fo"),
                new ReasoningLoop.ApprovalBridge(new FakeToolPort((c, ctx, cb) -> {})),
                NO_OP_SINK);

        assertEquals(AgentRunState.COMPLETED, res1.finalState());
        assertNotNull(res1.finalAssistantMessage());
        assertEquals("Recovered from secondary", res1.finalAssistantMessage().plainText());
        assertEquals(List.of("primary", "secondary"), calledProviders);
        // 验证 primary 处于 429 冷却而非 5xx 熔断，且 resolveCandidates 自动跳过 primary
        assertTrue(breaker.isRateLimited("primary:chat-a"));
        assertFalse(breaker.isOpen("primary:chat-a"));
        assertEquals(20_000L, breaker.remainingCooldownMs("primary:chat-a"));
        List<ResolvedModelEndpoint> healthyNow = router.resolveCandidates(
                new ModelRequirement(ModelCapabilitySlot.DEFAULT_CHAT,
                        Set.of(ModelCapability.TEXT_STREAM), Set.of(), ModelTier.BALANCED, 0));
        assertEquals(1, healthyNow.size());
        assertEquals("secondary", healthyNow.get(0).descriptor().ref().providerId());

        // 推进时钟越过 20s 冷却后恢复健康；并测试无 Retry-After 头默认冷却 15s
        now.addAndGet(21_000L);
        assertEquals(0L, breaker.remainingCooldownMs("primary:chat-a"));
        breaker.recordRateLimit("primary:chat-a", -1L);
        assertEquals(EndpointCircuitBreaker.DEFAULT_RATE_LIMIT_COOLDOWN_MS,
                breaker.remainingCooldownMs("primary:chat-a"));

        // 场景 2：已吐出可见首字后出错 -> 绝不静默切换至备选端点
        now.addAndGet(20_000L);
        List<String> postTokenProviders = new ArrayList<>();
        ModelGatewayPort partialFailGateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            postTokenProviders.add(endpoint.descriptor().ref().providerId());
            listener.onTextDelta("Partial visible text");
            listener.onError(AgentError.rateLimited("Mid-stream 429", 5_000L));
        });
        ReasoningLoop noSilentSwitchLoop = new ReasoningLoop(
                contextPort, new FakeToolPort((c, ctx, cb) -> cb.accept(new ToolBatchDispatchResult.Completed(List.of()))),
                partialFailGateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        RunResult res2 = noSilentSwitchLoop.execute(
                "run_post_token",
                RunRequest.ofText("sess_pt", "agent.chat", "Stream me", now.get()),
                CancellationScope.root("pt"),
                new ReasoningLoop.ApprovalBridge(new FakeToolPort((c, ctx, cb) -> {})),
                NO_OP_SINK);

        assertEquals(AgentRunState.FAILED, res2.finalState());
        assertEquals(List.of("primary"), postTokenProviders);
    }

    @Test
    public void loopDetectorIntegrationInjectsWarningOnThirdAndTripsOnFourth() {
        AtomicLong now = new AtomicLong(50_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.loopy", "Loopy", Set.of()));

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();
        ModelRouter router = createTwoEndpointRouter(now);

        AtomicInteger calls = new AtomicInteger(0);
        ModelGatewayPort gateway = new ScriptedModelGateway((endpoint, req, listener) -> {
            int n = calls.incrementAndGet();
            listener.onToolCall("c_" + n, "lookup", "{\"k\":\"same\"}");
            listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(30, 10, 40, 0));
        });

        FakeToolPort toolPort = new FakeToolPort((reqs, ctx, cb) -> {
            ToolCallRequest r = reqs.get(0);
            cb.accept(new ToolBatchDispatchResult.Completed(List.of(
                    new ToolCallOutput(r.callId(), r.toolName(), ToolInvocationState.SUCCEEDED,
                            ToolOutcome.Respond.json("{\"found\":false}"), "{\"found\":false}", null, 1L, 0))));
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        RunResult result = loop.execute(
                "run_loop_break",
                RunRequest.ofText("sess_loop", "agent.loopy", "Find it", now.get()),
                CancellationScope.root("loop"),
                new ReasoningLoop.ApprovalBridge(toolPort),
                NO_OP_SINK);

        assertEquals(AgentRunState.FAILED, result.finalState());
        assertNotNull(result.error());
        assertEquals(AgentError.Kind.LOOP_DETECTED, result.error().kind());
        // 第 3 次之后注入纠偏提示给第 4 步模型上下文
        assertTrue(contextPort.dynamicNotes.stream()
                .anyMatch(note -> note != null && note.contains("System loop warning")));
    }

    @Test
    public void textReasoningLoopClassifiesAudioRealtimeAgentAsTextAndNormalizesToolNames() {
        AtomicLong now = new AtomicLong(200_000L);
        ModelRouter router = createTwoEndpointRouter(now);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        // Register an AUDIO_REALTIME agent (like YoBotAgentPlugin) and a BACKGROUND_WORKFLOW agent
        ModelRequirement chatReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.TOOL_CALLING),
                ModelTier.BALANCED,
                0);
        AgentSpec realtimePrimarySpec = new AgentSpec(
                new AgentDescriptor("agent.realtime_capable", "Realtime Capable", "test",
                        AgentArchetype.REALTIME_STREAM, ExecutionChannel.AUDIO_REALTIME, 80,
                        Set.of(Modality.AUDIO, Modality.TEXT), Set.of(Modality.AUDIO, Modality.TEXT), Set.of("text_chat")),
                caps -> "You are a personal companion.",
                Map.of(ModelRole.PRIMARY, chatReq),
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        registry.register(() -> realtimePrimarySpec);

        AgentSpec bgSpec = new AgentSpec(
                new AgentDescriptor("agent.bg_wf", "BG Workflow", "test",
                        AgentArchetype.BACKGROUND_WORKFLOW, ExecutionChannel.BACKGROUND_WORKFLOW, 20,
                        Set.of(Modality.TEXT), Set.of(Modality.STRUCTURED), Set.of()),
                caps -> "Background worker.",
                Map.of(ModelRole.PRIMARY, chatReq),
                ToolPolicy.NONE,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        registry.register(() -> bgSpec);

        InMemorySessionStore sessionStore = new InMemorySessionStore();
        RecordingContextPort contextPort = new RecordingContextPort();

        List<AgentMessage> round2MessagesSeen = new ArrayList<>();
        AtomicInteger callCount = new AtomicInteger(0);
        ScriptedModelGateway gateway = new ScriptedModelGateway((ep, req, listener) -> {
            int round = callCount.incrementAndGet();
            if (round == 1) {
                // Model emits unprefixed tool name "get_camera_image" while registered canonical name is "ep__wearable__get_camera_image"
                listener.onToolCall("call_cam_1", "get_camera_image", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(10, 5, 15, 0));
            } else {
                round2MessagesSeen.addAll(req.messages());
                listener.onTextDelta("I see a coffee cup on your desk.");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(20, 10, 30, 0));
            }
        });

        ToolSpec canonicalCameraSpec = new ToolSpec(
                "ep__wearable__get_camera_image",
                "Inspect camera",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
        FakeToolPort toolPort = new FakeToolPort((calls, ctx, cb) -> {
            List<ToolCallOutput> outs = new ArrayList<>();
            for (ToolCallRequest call : calls) {
                outs.add(new ToolCallOutput(
                        call.callId(),
                        "ep__wearable__get_camera_image",
                        ToolInvocationState.SUCCEEDED,
                        ToolOutcome.Respond.json("{\"ok\":true}"),
                        "{\"ok\":true}",
                        null,
                        15L,
                        0));
            }
            cb.accept(new ToolBatchDispatchResult.Completed(outs));
        });
        toolPort.visibleTools = List.of(canonicalCameraSpec);
        toolPort.canonicalNameMap = Map.of("get_camera_image", "ep__wearable__get_camera_image");

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore, null,
                now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE);

        RunResult res = loop.execute(
                "run_norm_1",
                RunRequest.ofText("sess_norm", "agent.realtime_capable", "What is in front of me?", now.get()),
                CancellationScope.root("norm"),
                new ReasoningLoop.ApprovalBridge(toolPort),
                NO_OP_SINK);
        assertEquals(AgentRunState.COMPLETED, res.finalState());

        // 1. Text turn on AUDIO_REALTIME agent MUST use ContextPort.ChannelType.TEXT (NOT VOICE_REALTIME!)
        assertFalse(contextPort.recordedChannels.isEmpty());
        for (ContextPort.ChannelType ch : contextPort.recordedChannels) {
            assertEquals("Text chat in ReasoningLoop must classify as TEXT, never VOICE_REALTIME",
                    ContextPort.ChannelType.TEXT, ch);
        }

        // 2. Round 2 history MUST have matching canonical names on BOTH ToolInvocation and ToolOutput!
        String invocationName = null;
        String outputName = null;
        for (AgentMessage m : round2MessagesSeen) {
            for (ContentPart part : m.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    invocationName = inv.toolName();
                } else if (part instanceof ContentPart.ToolOutput out) {
                    outputName = out.toolName();
                }
            }
        }
        assertEquals("ep__wearable__get_camera_image", invocationName);
        assertEquals("ep__wearable__get_camera_image", outputName);

        // 3. BACKGROUND_WORKFLOW agent still classifies as BACKGROUND_STRUCTURED
        contextPort.recordedChannels.clear();
        ScriptedModelGateway bgGateway = new ScriptedModelGateway((ep, req, listener) -> {
            listener.onTextDelta("{\"ok\":true}");
            listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
        });
        ReasoningLoop bgLoop = new ReasoningLoop(
                contextPort, toolPort, bgGateway, router, registry, sessionStore, null,
                now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE);
        RunResult bgRes = bgLoop.execute(
                "run_bg_1",
                RunRequest.ofText("sess_bg", "agent.bg_wf", "extract", now.get()),
                CancellationScope.root("bg"),
                new ReasoningLoop.ApprovalBridge(toolPort),
                NO_OP_SINK);
        assertEquals(AgentRunState.COMPLETED, bgRes.finalState());
        assertEquals(List.of(ContextPort.ChannelType.BACKGROUND_STRUCTURED), contextPort.recordedChannels);
    }

    // ---- Test Fixtures ----

    private static final ReasoningLoop.RunSink NO_OP_SINK = new ReasoningLoop.RunSink() {
        @Override
        public void onStateChanged(@NonNull AgentRunState prev, @NonNull AgentRunState cur, @Nullable String r) {
        }

        @Override
        public void onEvent(@NonNull RunEvent event) {
        }
    };

    private static AgentPlugin simplePlugin(String id, String displayName, Set<String> tags) {
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.TOOL_CALLING),
                ModelTier.BALANCED,
                0);
        AgentSpec spec = new AgentSpec(
                new AgentDescriptor(id, displayName, displayName, AgentArchetype.TURN_BASED,
                        ExecutionChannel.TEXT_CONCURRENT, 10, Set.of(Modality.TEXT), Set.of(Modality.TEXT), tags),
                caps -> "You are " + displayName,
                Map.of(ModelRole.PRIMARY, req),
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        return () -> spec;
    }

    private static ModelRouter createTwoEndpointRouter(AtomicLong now) {
        return createTwoEndpointRouterWithBreaker(new EndpointCircuitBreaker(now::get, 3, 30_000L));
    }

    private static ModelRouter createTwoEndpointRouterWithBreaker(EndpointCircuitBreaker breaker) {
        ModelRef primaryRef = new ModelRef("primary", "chat-a");
        ModelRef secondaryRef = new ModelRef("secondary", "reasoner-b");
        ModelDescriptor primaryDesc = new ModelDescriptor(
                primaryRef, "Primary", "chat-a", ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING), 64_000, 4096, true);
        ModelDescriptor secondaryDesc = new ModelDescriptor(
                secondaryRef, "Secondary", "reasoner-b", ModelTransportKind.HTTP_CHAT, ModelTier.REASONING,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING, ModelCapability.REASONING),
                128_000, 4096, true);

        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(primaryDesc, secondaryDesc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(ModelCapabilitySlot.DEFAULT_CHAT, primaryRef);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                for (ModelDescriptor d : listModels()) {
                    if (d.ref().equals(ref)) {
                        return new ResolvedModelEndpoint(d, "https://api.example.com", "sk-test", "openai", null);
                    }
                }
                return null;
            }

            @Nullable
            @Override
            public String userCustomInstructions() {
                return null;
            }

            @Override
            public boolean isMemoryEnabled() {
                return false;
            }
        };
        return new ModelRouter(pool, breaker);
    }

    private static final class InMemoryAgentRegistry implements AgentRegistry {
        private final Map<String, AgentPlugin> plugins = new LinkedHashMap<>();

        @Override
        public void register(@NonNull AgentPlugin plugin) {
            plugins.put(plugin.spec().descriptor().id(), plugin);
        }

        @Override
        public void unregister(@NonNull String agentId) {
            plugins.remove(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin find(@NonNull String agentId) {
            return plugins.get(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin findByCapability(@NonNull String capabilityTag) {
            for (AgentPlugin p : plugins.values()) {
                if (p.spec().descriptor().capabilityTags().contains(capabilityTag)) {
                    return p;
                }
            }
            return null;
        }

        @NonNull
        @Override
        public List<AgentDescriptor> listAll() {
            return plugins.values().stream().map(p -> p.spec().descriptor()).toList();
        }
    }

    private static final class InMemorySessionStore implements SessionStore {
        private final Map<String, AgentSessionRecord> records = new HashMap<>();

        @NonNull
        @Override
        public List<AgentSessionSummary> listSummaries() {
            return records.values().stream().map(AgentSessionRecord::toSummary).toList();
        }

        @Nullable
        @Override
        public AgentSessionRecord load(@NonNull String sessionId) {
            return records.get(sessionId);
        }

        @Override
        public void save(@NonNull AgentSessionRecord record) {
            records.put(record.sessionId(), record);
        }

        @Override
        public void delete(@NonNull String sessionId) {
            records.remove(sessionId);
        }
    }

    private static final class RecordingContextPort implements ContextPort {
        final List<String> dynamicNotes = new ArrayList<>();
        final List<ChannelType> recordedChannels = new ArrayList<>();

        @NonNull
        @Override
        public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
            dynamicNotes.add(request.dynamicContextNote());
            recordedChannels.add(request.channelType());
            String sys = request.agentSpec().instructions().resolve(Set.of());
            List<PromptBlock> blocks = new ArrayList<>();
            blocks.add(new PromptBlock("sys.agent", PromptZone.ZONE_A_STATIC, true, sys));
            if (request.dynamicContextNote() != null) {
                blocks.add(new PromptBlock("sys.dyn", PromptZone.ZONE_C_DYNAMIC, false, request.dynamicContextNote()));
            }
            return new AssembledPrompt(
                    blocks,
                    request.fullHistory(),
                    new ContextBudgetReport(request.modelContextWindowTokens(), 16_000, 100, 100, 200,
                            0, false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    "cache-key");
        }

        @NonNull
        @Override
        public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
            return new AssembledPrompt(
                    List.of(new PromptBlock("sub.sys", PromptZone.ZONE_A_STATIC, true, request.taskBrief())),
                    List.of(),
                    new ContextBudgetReport(request.modelContextWindowTokens(), 8_000, 50, 50, 100,
                            0, false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    null);
        }

        @Override
        public void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
        }

        @Nullable
        @Override
        public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
            return null;
        }

        @Override
        public void clearSession(@NonNull String sessionId) {
        }
    }

    @FunctionalInterface
    private interface StreamHandler {
        void handle(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ModelGatewayPort.ChatRequest request,
                @NonNull ModelGatewayPort.ChatListener listener);
    }

    private static final class ScriptedModelGateway implements ModelGatewayPort {
        private final StreamHandler handler;

        ScriptedModelGateway(StreamHandler handler) {
            this.handler = handler;
        }

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            handler.handle(endpoint, request, listener);
            return AgentSubscription.NO_OP;
        }

        @NonNull
        @Override
        public RealtimeChannel openRealtime(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull RealtimeOpenRequest request,
                @NonNull RealtimeListener listener) {
            throw new UnsupportedOperationException();
        }
    }

    @FunctionalInterface
    private interface BatchHandler {
        void handle(
                @NonNull List<ToolCallRequest> calls,
                @NonNull ToolPort.ExecutionContext context,
                @NonNull Consumer<ToolBatchDispatchResult> callback);
    }

    private static final class FakeToolPort implements ToolPort {
        private final BatchHandler batchHandler;
        List<ToolSpec> visibleTools = List.of();
        Map<String, String> canonicalNameMap = Map.of();
        @Nullable
        BiConsumer<ApprovalResolution, Consumer<ToolCallOutput>> onApprovalCallback;
        @Nullable
        ApprovalResolver onApprovalResolve;

        @FunctionalInterface
        interface ApprovalResolver {
            boolean resolve(ApprovalResolution resolution, @Nullable Consumer<ToolCallOutput> onResolved);
        }

        FakeToolPort(BatchHandler batchHandler) {
            this.batchHandler = batchHandler;
        }

        @NonNull
        @Override
        public AgentSubscription registerSourceTools(
                @NonNull String sourceOwnerId,
                @NonNull ToolOrigin origin,
                @NonNull List<ToolExecutor> tools) {
            return AgentSubscription.NO_OP;
        }

        @Override
        public void detachSourceTools(@NonNull String sourceOwnerId) {
        }

        @NonNull
        @Override
        public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
            return AgentSubscription.NO_OP;
        }

        @Nullable
        @Override
        public ToolSourceMapping resolveToolSource(@NonNull String exposedToolName) {
            return null;
        }

        @NonNull
        @Override
        public String resolveCanonicalToolName(@NonNull String requestedToolName) {
            return canonicalNameMap.getOrDefault(requestedToolName, requestedToolName);
        }

        @NonNull
        @Override
        public List<ToolSpec> listVisibleTools(
                @NonNull ToolPolicy policy,
                @NonNull List<ToolExecutor> privateTools,
                @Nullable Set<ModelCapability> modelCapabilities) {
            return visibleTools;
        }

        @Override
        public void executeBatch(
                @NonNull List<ToolCallRequest> calls,
                @NonNull ExecutionContext context,
                @NonNull Consumer<ToolBatchDispatchResult> callback) {
            batchHandler.handle(calls, context, callback);
        }

        @Override
        public void executeSingle(
                @NonNull ToolCallRequest request,
                @NonNull ExecutionContext context,
                @NonNull Consumer<ToolCallOutput> callback) {
        }

        @Override
        public boolean resolveApproval(
                @NonNull ApprovalResolution resolution,
                @Nullable Consumer<ToolCallOutput> onResolved) {
            if (onApprovalResolve != null) {
                return onApprovalResolve.resolve(resolution, onResolved);
            }
            if (onApprovalCallback != null) {
                onApprovalCallback.accept(resolution, onResolved);
                return true;
            }
            return false;
        }

        @NonNull
        @Override
        public List<PendingApproval> listPendingApprovals() {
            return List.of();
        }

        @NonNull
        @Override
        public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
            return List.of();
        }

        @Override
        public void clearSessionPolicies(@NonNull String sessionId) {
        }

        @NonNull
        @Override
        public List<ToolHealthSnapshot> getHealthSnapshots() {
            return List.of();
        }

        @Override
        public int cancelPendingForSession(@NonNull String sessionId) {
            return 0;
        }
    }
}
