package com.yovo.biz_agent.internal.kernel.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.context.DefaultSkillRegistry;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.runtime.AgentRuntimeCore;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.storage.FileCheckpointStore;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 通用 Agent Tool 架构全链路回归单测（零具体设备耦合）：
 * <ol>
 *   <li>{@link DefaultToolRegistry} 多 owner 命名空间隔离 + 模型能力门控（{@code requiredModelCapabilities}）+ 变更通知；</li>
 *   <li>{@code SINGLE_TURN_QA} 模式下异步工具调用期间提前到达 {@code onResponseDone()} 绝不触发提前关流，
 *       工具返回图像 + JSON 后触发二次 {@code createResponse} 并在最终音频 {@code onResponseDone()} 后干净关流；</li>
 *   <li>实时会话运行期间动态注册/卸载工具立即触发 {@code session.update(tools)}；</li>
 *   <li>文本对话 {@code TurnExecutionLoop} 完整保留工具返回的多模态 {@link ContentPart.Image} 附件。</li>
 * </ol>
 */
public final class ToolArchitectureAndSingleTurnTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void toolRegistryIsolatesOwnersFiltersByModelCapabilitiesAndNotifiesListeners() {
        DefaultToolRegistry registry = new DefaultToolRegistry();
        AtomicInteger notifications = new AtomicInteger();
        AgentSubscription listenerSub = registry.addChangeListener(notifications::incrementAndGet);

        ToolExecutor visionTool = simpleTool(
                "capture_view",
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE));
        ToolExecutor audioTool = simpleTool(
                "toggle_anc",
                Set.of(ModelCapability.TOOL_CALLING));

        registry.replaceOwnerTools("owner.a", List.of(visionTool));
        registry.replaceOwnerTools("owner.b", List.of(audioTool));
        assertEquals(2, notifications.get());

        // 支持视觉 + 工具的模型同时看到两个工具
        List<ToolExecutor> fullCap = registry.resolveFor(
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE));
        assertEquals(2, fullCap.size());

        // 仅支持工具、不支持视觉的模型自动过滤掉需要 VISION_IMAGE 的工具
        List<ToolExecutor> noVision = registry.resolveFor(
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                Set.of(ModelCapability.TOOL_CALLING));
        assertEquals(1, noVision.size());
        assertEquals("toggle_anc", noVision.get(0).spec().name());

        // 卸载 owner.a 绝不误伤 owner.b
        registry.unregisterOwner("owner.a");
        assertEquals(3, notifications.get());
        List<ToolExecutor> remaining = registry.resolveFor(
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE));
        assertEquals(1, remaining.size());
        assertEquals("toggle_anc", remaining.get(0).spec().name());

        listenerSub.cancel();
        registry.unregisterOwner("owner.b");
        assertEquals(3, notifications.get());
    }

    @Test
    public void singleTurnQaWithAsyncImageToolSurvivesIntermediateResponseDoneAndLiveToolRegistration()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(2_000_000L);
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                    tempFolder.newFolder("tool_rt_" + System.nanoTime()), now::get, AgentLogger.SILENT);
            DefaultMemoryService memory = new DefaultMemoryService(vault, now::get, false);
            ContextAssembler assembler = new ContextAssembler(
                    memory, new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                    HostPersonaOverride.named("GGEC Bot"));

            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            AtomicReference<Consumer<ToolOutcome>> pendingToolCallback = new AtomicReference<>();
            ToolExecutor asyncVisionTool = new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "capture_view",
                            "Capture latest image from camera",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            12_000L,
                            Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE));
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    pendingToolCallback.set(callback);
                }
            };

            ModelRef ref = new ModelRef("voice_preset:test", "gpt-realtime");
            ModelDescriptor desc = new ModelDescriptor(
                    ref, "TestRealtime", "gpt-realtime",
                    ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                    Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE,
                            ModelCapability.TOOL_CALLING, ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                    null, null, true);
            ModelPoolPort pool = singleModelPool(ref, desc);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicInteger imageSentCount = new AtomicInteger();
            AtomicInteger toolOutputCount = new AtomicInteger();
            AtomicInteger updateSessionCount = new AtomicInteger();
            AtomicReference<List<ToolSpec>> lastUpdatedTools = new AtomicReference<>();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
            CountDownLatch closedLatch = new CountDownLatch(1);

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    listenerRef.set(listener);
                    return new RealtimeChannel() {
                        @Override
                        public boolean supportsManualTurnControl() {
                            return true;
                        }

                        @Override
                        public void sendAudio(@NonNull byte[] pcm16) {
                        }

                        @Override
                        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                            imageSentCount.incrementAndGet();
                        }

                        @Override
                        public void sendText(@NonNull String role, @NonNull String text) {
                        }

                        @Override
                        public void commitAudio() {
                        }

                        @Override
                        public void clearAudio() {
                        }

                        @Override
                        public void createResponse(@Nullable String instructionsOverride) {
                            createResponseCount.incrementAndGet();
                        }

                        @Override
                        public void cancelResponse() {
                        }

                        @Override
                        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                        }

                        @Override
                        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
                            toolOutputCount.incrementAndGet();
                        }

                        @Override
                        public void updateSession(
                                @Nullable RealtimeBehaviorHook.TurnDetectionPreference td,
                                @Nullable String instructions,
                                @Nullable List<ToolSpec> tools) {
                            updateSessionCount.incrementAndGet();
                            lastUpdatedTools.set(tools);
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

            RealtimeRunner runner = new RealtimeRunner(
                    new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                    pool, gateway, toolRegistry,
                    new ToolDispatcher(Runnable::run, timer, now::get, AgentLogger.SILENT),
                    new DefaultResourceRegistry(), new MediaPerceptionHub(now::get), assembler, new GuardrailChain(),
                    memory, KeepAlivePort.NO_OP, HostPersonaOverride.named("GGEC Bot"),
                    null, null, null, new AgentTracer(now::get, AgentLogger.SILENT),
                    now::get, AgentLogger.SILENT, Runnable::run, timer,
                    new RealtimeRunner.Callback() {
                        @Override
                        public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                            latestSnapshot.set(snapshot);
                            if (snapshot == null) {
                                closedLatch.countDown();
                            }
                        }

                        @Override
                        public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                        }

                        @Override
                        public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                        }
                    });
            toolRegistry.addChangeListener(runner::onToolsChanged);

            SimpleAudioStream audioStream = new SimpleAudioStream();
            SimpleAudioSink audioSink = new SimpleAudioSink();

            // 1. 先建连单轮短问答（此时外部工具尚未注册）
            runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            audioStream, List.of(), audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.SINGLE_TURN_QA, null, 16_000),
                    List.of());
            listenerRef.get().onOpened(16_000, 24_000, false);

            // 2. 会话打开后才动态挂载外部视觉工具 -> 立即触发 session.update 下发工具！
            toolRegistry.replaceOwnerTools("owner.camera", List.of(asyncVisionTool));
            assertEquals(1, updateSessionCount.get());
            assertNotNull(lastUpdatedTools.get());
            assertTrue(lastUpdatedTools.get().stream().anyMatch(t -> "capture_view".equals(t.name())));

            // 3. 用户按下说话并松手（单轮模式 armed drain close）
            runner.handleSignal(new SessionSignal.ActivityStart("ep", "tok:1", true));
            audioStream.emit(new byte[6_400], 16_000, now.get());
            runner.handleSignal(new SessionSignal.ActivityEnd("ep", "tok:1", null, true));
            assertEquals(1, createResponseCount.get());

            // 4. 云端发起异步 ToolCall 并立刻紧跟 response.done（OpenAI Realtime 标准行为）
            listenerRef.get().onResponseCreated("resp_tool_1");
            listenerRef.get().onToolCall("call_1", "capture_view", "{}");
            listenerRef.get().onResponseDone(AgentUsage.EMPTY);

            // 关键断言：异步工具尚在执行中，会话绝不可被提前关闭，应停留在 THINKING 并携带 activeToolName！
            assertTrue("Session must stay open while async tool is executing", runner.isRunning());
            assertEquals(AgentTurnState.THINKING, latestSnapshot.get().turnState());
            assertEquals("capture_view", latestSnapshot.get().activeToolName());

            // 5. 异步工具返回图片 + JSON -> 自动送图、送工具输出并触发第二次 createResponse
            Consumer<ToolOutcome> cb = pendingToolCallback.get();
            assertNotNull(cb);
            cb.accept(new ToolOutcome.Respond(
                    "{\"ok\":true}",
                    List.of(new ContentPart.Image(new byte[]{1, 2, 3, 4}, "image/jpeg", now.get()))));

            assertEquals(1, imageSentCount.get());
            assertEquals(1, toolOutputCount.get());
            assertEquals(2, createResponseCount.get());
            assertTrue(runner.isRunning());

            // 6. 云端基于图片完成最终语音回复 -> onResponseDone 后触发单轮收口关闭
            listenerRef.get().onResponseCreated("resp_final_2");
            listenerRef.get().onAudioDelta("resp_final_2", "item_2", 0, new byte[640]);
            listenerRef.get().onResponseDone(AgentUsage.EMPTY);

            assertTrue("Single-turn session must auto-close after final post-tool response",
                    closedLatch.await(2, TimeUnit.SECONDS));
            assertFalse(runner.isRunning());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void textChatTurnPreservesToolImageAttachmentsForMultimodalFollowup() throws Exception {
        AtomicLong now = new AtomicLong(3_000_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("text_tool_" + System.nanoTime());
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new GeneralChatPlugin());

            DefaultToolRegistry tools = new DefaultToolRegistry();
            tools.replaceOwnerTools("owner.camera", List.of(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "capture_view",
                            "Capture latest image",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            10_000L,
                            Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE));
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    callback.accept(new ToolOutcome.Respond(
                            "{\"ok\":true}",
                            List.of(new ContentPart.Image(new byte[]{9, 8, 7}, "image/jpeg", now.get()))));
                }
            }));

            ModelRef chatRef = new ModelRef("p1", "gpt-4o");
            ModelDescriptor chatDesc = new ModelDescriptor(
                    chatRef, "GPT-4o", "gpt-4o",
                    ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                    Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                    128_000, 4_096, true);
            ModelPoolPort pool = new ModelPoolPort() {
                @NonNull
                @Override
                public List<ModelDescriptor> listModels() {
                    return List.of(chatDesc);
                }

                @NonNull
                @Override
                public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                    return Map.of(ModelCapabilitySlot.DEFAULT_CHAT, chatRef);
                }

                @NonNull
                @Override
                public Map<String, ModelRef> perAgentBindings() {
                    return Map.of();
                }

                @Nullable
                @Override
                public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                    return new ResolvedModelEndpoint(chatDesc, "https://api.openai.com/v1", "sk-test", "openai|chat_completions", null);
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

            AtomicInteger chatCallCount = new AtomicInteger();
            AtomicBoolean secondCallSawToolImage = new AtomicBoolean(false);
            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    int round = chatCallCount.incrementAndGet();
                    if (round == 1) {
                        assertTrue("First chat round must advertise capture_view tool",
                                request.tools().stream().anyMatch(t -> "capture_view".equals(t.name())));
                        listener.onToolCall("tc_1", "capture_view", "{}");
                        listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, AgentUsage.EMPTY);
                    } else {
                        for (AgentMessage msg : request.messages()) {
                            if (msg.role() == AgentMessage.Role.TOOL) {
                                for (ContentPart part : msg.parts()) {
                                    if (part instanceof ContentPart.Image img && img.data().length == 3) {
                                        secondCallSawToolImage.set(true);
                                    }
                                }
                            }
                        }
                        listener.onTextDelta("I see a coffee mug.");
                        listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    }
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
            };

            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, now::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, now::get, false);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, tools, new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(now::get)), gateway,
                    new FileSessionStore(root, now::get, AgentLogger.SILENT),
                    new FileCheckpointStore(root, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(now::get, AgentLogger.SILENT),
                    now::get, AgentLogger.SILENT,
                    Runnable::run, Runnable::run, timer, Runnable::run);

            String sid = core.conversations().create(GeneralChatPlugin.AGENT_ID);
            core.conversations().sendUserMessage(sid, List.of(new ContentPart.Text("What is in front of me?")), null);

            assertEquals(2, chatCallCount.get());
            assertTrue("Second LLM round must receive ContentPart.Image attached to Role.TOOL message",
                    secondCallSawToolImage.get());
        } finally {
            timer.shutdownNow();
        }
    }

    @NonNull
    private static ToolExecutor simpleTool(@NonNull String name, @NonNull Set<ModelCapability> required) {
        ToolSpec spec = new ToolSpec(
                name, "desc", ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                required);
        return new ToolExecutor() {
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
                callback.accept(ToolOutcome.Respond.json("{\"ok\":true}"));
            }
        };
    }

    @NonNull
    private static ModelPoolPort singleModelPool(@NonNull ModelRef ref, @NonNull ModelDescriptor desc) {
        return new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(desc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(ModelCapabilitySlot.DEFAULT_REALTIME, ref);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef r) {
                return new ResolvedModelEndpoint(desc, "https://api.openai.com", "sk-test", "realtime|test", null);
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
    }

    private static final class SimpleAudioStream implements AudioInputStream {
        @Nullable
        private volatile AudioFrameConsumer consumer;

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor("test:stream", 16_000, 1, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
            this.consumer = consumer;
            return () -> this.consumer = null;
        }

        void emit(@NonNull byte[] pcm16, int rate, long ts) {
            AudioFrameConsumer c = consumer;
            assertNotNull(c);
            c.onPcm16(pcm16, rate, ts);
        }
    }

    private static final class SimpleAudioSink implements AudioOutputSink {
        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
        }

        @Override
        public int playedDurationMs() {
            return 0;
        }

        @Override
        public void clearBuffer() {
        }

        @Override
        public boolean isPlaying() {
            return false;
        }

        @Override
        public void stop() {
        }
    }
}
