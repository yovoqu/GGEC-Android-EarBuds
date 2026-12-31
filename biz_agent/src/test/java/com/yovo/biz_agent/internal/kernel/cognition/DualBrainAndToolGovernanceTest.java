package com.yovo.biz_agent.internal.kernel.cognition;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.runtime.AgentRuntimeCore;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.PlatformExecutors;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.kernel.tool.InMemoryArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.ToolBatchScheduler;
import com.yovo.biz_agent.internal.kernel.tool.ToolCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.tool.ToolNamespaceResolver;
import com.yovo.biz_agent.internal.kernel.tool.ToolRateLimiter;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 验证大小脑双认知协同（YoBot System 1 -> escalate_to_reasoner -> System 2 -> WorkingBeliefState）
 * 与四维工具治理（ToolPolicy 4D 过滤 + ToolEngineImpl 幂等自动重试与产物溢出）。
 */
public final class DualBrainAndToolGovernanceTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void yoBotEscalatesComplexGoalToSystem2AndUpdatesWorkingBeliefState() throws Exception {
        AtomicLong now = new AtomicLong(500_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("dual_brain_" + System.nanoTime());
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new YoBotAgentPlugin());

            ModelRef rtRef = new ModelRef("voice_preset:test", "gpt-realtime");
            ModelDescriptor rtDesc = new ModelDescriptor(
                    rtRef, "Realtime", "gpt-realtime",
                    ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                    Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                    null, null, true);

            ModelRef reasonerRef = new ModelRef("chat:test", "o3-reasoner");
            ModelDescriptor reasonerDesc = new ModelDescriptor(
                    reasonerRef, "Reasoner", "o3-reasoner",
                    ModelTransportKind.HTTP_CHAT, ModelTier.REASONING,
                    Set.of(ModelCapability.TEXT_STREAM, ModelCapability.REASONING, ModelCapability.TOOL_CALLING),
                    64_000, 4_096, true);

            ModelPoolPort pool = new ModelPoolPort() {
                @NonNull
                @Override
                public List<ModelDescriptor> listModels() {
                    return List.of(rtDesc, reasonerDesc);
                }

                @NonNull
                @Override
                public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                    return Map.of(
                            ModelCapabilitySlot.DEFAULT_REALTIME, rtRef,
                            ModelCapabilitySlot.DEFAULT_CHAT, reasonerRef);
                }

                @NonNull
                @Override
                public Map<String, ModelRef> perAgentBindings() {
                    return Map.of();
                }

                @Nullable
                @Override
                public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                    ModelDescriptor d = ref.equals(rtRef) ? rtDesc : reasonerDesc;
                    return new ResolvedModelEndpoint(d, "https://api.example.com", "sk-test", "chat", null);
                }

                @Nullable
                @Override
                public String userCustomInstructions() {
                    return null;
                }

                @Override
                public boolean isMemoryEnabled() {
                    return true;
                }
            };

            AtomicReference<ModelGatewayPort.RealtimeListener> rtListenerRef = new AtomicReference<>();
            List<String> toolOutputs = new ArrayList<>();
            List<String> proactiveTexts = new ArrayList<>();
            AtomicInteger reasonerCalls = new AtomicInteger();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    reasonerCalls.incrementAndGet();
                    listener.onTextDelta("Plan B saves 30% latency and keeps zero hardware coupling.");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    rtListenerRef.set(listener);
                    return new RealtimeChannel() {
                        @Override
                        public void sendAudio(@NonNull byte[] pcm16) {
                        }

                        @Override
                        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                        }

                        @Override
                        public void sendText(@NonNull String role, @NonNull String text) {
                            proactiveTexts.add(role + ":" + text);
                        }

                        @Override
                        public void commitAudio() {
                        }

                        @Override
                        public void clearAudio() {
                        }

                        @Override
                        public void createResponse(@Nullable String instructionsOverride) {
                            if (instructionsOverride != null && !instructionsOverride.isBlank()) {
                                proactiveTexts.add("instructions:" + instructionsOverride);
                            }
                        }

                        @Override
                        public void cancelResponse() {
                        }

                        @Override
                        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                        }

                        @Override
                        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
                            toolOutputs.add(outputJson);
                        }

                        @Override
                        public void updateSession(
                                @Nullable RealtimeBehaviorHook.TurnDetectionPreference td,
                                @Nullable String instructions,
                                @Nullable List<ToolSpec> tools) {
                        }

                        @Override
                        public void muteInput(boolean muted) {
                        }

                        @Override
                        public void close() {
                        }
                    };
                }
            };

            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, now::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, now::get, true);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, new DefaultToolRegistry(), new DefaultResourceRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(now::get)), gateway,
                    new FileSessionStore(root, now::get, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(now::get, AgentLogger.SILENT),
                    now::get, AgentLogger.SILENT,
                    PlatformExecutors.wrapShared(Runnable::run, Runnable::run, timer),
                    Runnable::run, HostPersonaOverride.NONE, AmbientPolicySpi.DEFAULT, root, null);

            String sid = core.realtime().open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID, null, null, List.of(), null,
                    AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                    null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000));
            rtListenerRef.get().onOpened(24_000, 24_000, false);

            // System 1 调用 YoBot 私有工具 escalate_to_reasoner -> 触发 System 2 异步推理并写入 WorkingBeliefState
            rtListenerRef.get().onToolCall(
                    "call_s2",
                    "escalate_to_reasoner",
                    "{\"goal\":\"Compare Plan A vs Plan B\",\"urgency\":8}");

            assertEquals(1, reasonerCalls.get());
            assertEquals(1, toolOutputs.size());
            assertTrue(toolOutputs.get(0).contains("\"accepted\":true"));
            WorkingBeliefSnapshot beliefBeforeIdle = core.governance().snapshot().workingBelief();
            assertFalse("WorkingBeliefState must record System 2 insight while System 1 ack is in flight",
                    beliefBeforeIdle.pendingInsights().isEmpty());
            assertTrue(beliefBeforeIdle.pendingInsights().get(0).summary().contains("Plan B saves 30% latency"));
            assertTrue("System 2 insight must not interrupt in-flight System 1 verbal acknowledgment",
                    proactiveTexts.isEmpty());

            // 当 System 1 简短口头确认结束回到 IDLE 后，待播队列自动以系统级指令播报 System 2 结论并消费洞见
            rtListenerRef.get().onResponseDone(AgentUsage.EMPTY);
            assertTrue("System 2 result must smoothly deliver to System 1 once IDLE",
                    proactiveTexts.stream().anyMatch(t -> t.contains("Plan B saves 30% latency")));
            assertTrue("Delivered System 2 insight must be consumed from WorkingBeliefState",
                    core.governance().snapshot().workingBelief().pendingInsights().isEmpty());
            assertTrue("System 2 delivery must never forge a fake Role.USER message",
                    core.governance().snapshot().activeRealtimeSession().messages().stream()
                            .noneMatch(m -> m.role() == AgentMessage.Role.USER));

            core.realtime().close(sid);
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void toolPolicyFilters4DCategoriesAndDispatcherRetriesIdempotentAndTruncatesOversizedOutput()
            throws Exception {
        ToolSpec controlTool = new ToolSpec(
                "toggle_device", "Control endpoint", ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_CONTROL, ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL, ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_1_STATE_MUTATING, 5_000L, Set.of(ModelCapability.TOOL_CALLING));
        ToolSpec telemetryTool = new ToolSpec(
                "read_battery", "Read battery", ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_TELEMETRY, ToolExecutionClass.REFLEX_INLINE,
                ToolAnnotations.READ_ONLY_LOCAL, ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY, 5_000L, Set.of(ModelCapability.TOOL_CALLING));

        assertTrue(ToolPolicy.PERSONAL_AGENT_FULL.allows(controlTool));
        assertFalse(ToolPolicy.CONVERSATIONAL_STANDARD.allows(controlTool));
        assertTrue(ToolPolicy.CONVERSATIONAL_STANDARD.allows(telemetryTool));
        assertFalse(ToolPolicy.READ_ONLY_SAFE.allows(controlTool));

        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(System::currentTimeMillis),
                new ToolRateLimiter(System::currentTimeMillis),
                new HitlPolicyEngine(System::currentTimeMillis, timer),
                new ToolBatchScheduler(Runnable::run),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                System::currentTimeMillis,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                ToolEngineImpl.Config.defaults())) {
            AtomicInteger attempts = new AtomicInteger();
            ToolExecutor flakyIdempotent = new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return telemetryTool;
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    if (attempts.incrementAndGet() == 1) {
                        callback.accept(new ToolOutcome.Failure("NETWORK_TRANSIENT", "temporary network blip"));
                    } else {
                        callback.accept(ToolOutcome.Respond.json("{\"dump\":\"" + "a".repeat(15_000) + "\"}"));
                    }
                }
            };
            engine.registerSourceTools("test.device", ToolOrigin.HOST_ENDPOINT, List.of(flakyIdempotent));

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<ToolCallOutput> outputRef = new AtomicReference<>();
            ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                    "tr", "r1", "s1", YoBotAgentPlugin.AGENT_ID, "m1",
                    ToolPolicy.PERSONAL_AGENT_FULL, List.of(),
                    Set.of(ModelCapability.TOOL_CALLING), List.of(), () -> false);
            engine.executeSingle(
                    new ToolCallRequest("c1", "ep__test_device__read_battery", "{}"),
                    ctx,
                    out -> {
                        outputRef.set(out);
                        latch.countDown();
                    });

            assertTrue(latch.await(3, TimeUnit.SECONDS));
            assertEquals("Idempotent tool must retry once on transient BUSY error", 2, attempts.get());
            assertNotNull(outputRef.get());
            assertTrue(outputRef.get().outcome() instanceof ToolOutcome.Respond);
            assertNotNull("Oversized JSON must spill to ArtifactSpillPort", outputRef.get().artifactUri());
        } finally {
            timer.shutdownNow();
        }
    }
}
