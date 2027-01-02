package com.yovo.biz_agent.internal.kernel.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.model.catalog.ProviderTemplate;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.time.ZoneOffset;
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
 * 端到端闭环验证：
 * 1) 两级唤醒 Pre-roll 音频按协商采样率自动对齐并 flush；
 * 2) 持续陪伴流 ProactivityEngine 抑制主动开口并静默沉淀 Episodic Memory；
 * 3) asyncBackground 慢工具自动派发至 BackgroundLoopRunner，实时通道秒级确认零阻塞；
 * 4) 挂断仅回写新增对话（不重复回写 seedContext）。
 */
public final class RealtimeDualLoopAndProactivityTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void preRollFlush_proactivitySuppression_asyncToolAndSeedDedup_allWorkEndToEnd() throws Exception {
        AtomicLong now = new AtomicLong(100_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                    tempFolder.newFolder("vault"), now::get, AgentLogger.SILENT);
            DefaultMemoryService memory = new DefaultMemoryService(vault, now::get, true);
            memory.bootstrapCoreDefaults("Identity: TestBot");
            assertEquals(2, memory.listCoreBlocks().size());

            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            AtomicInteger asyncToolRuns = new AtomicInteger();
            ToolSpec slowToolSpec = new ToolSpec(
                    "deep_search",
                    "Slow background research tool",
                    ToolSpec.EMPTY_OBJECT_SCHEMA,
                    ToolCategory.EXTERNAL_SERVICE,
                    ToolExecutionClass.ASYNC_BACKGROUND,
                    ToolAnnotations.READ_ONLY_OPEN_WORLD,
                    ToolOrigin.EXTERNAL_MCP,
                    ToolRiskTier.TIER_0_READ_ONLY,
                    10_000L,
                    Set.of(ModelCapability.TOOL_CALLING));
            toolRegistry.register(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return slowToolSpec;
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    asyncToolRuns.incrementAndGet();
                    callback.accept(ToolOutcome.Respond.json("{\"result\":\"done\"}"));
                }
            });

            DefaultResourceRegistry resources = new DefaultResourceRegistry();
            ContextAssembler assembler = ContextAssembler.builder(memory, resources)
                    .hostPersona(HostPersonaOverride.named("Assistant"))
                    .build();
            GuardrailChain guardrails = new GuardrailChain();
            TestToolPort toolPort = new TestToolPort(toolRegistry);
            AgentTracer tracer = new AgentTracer(now::get, AgentLogger.SILENT);

            ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
            proactivity.setPolicy(new ProactivityPolicy(true, 60_000L, 5, 8, false, 23, 7));

            AtomicReference<BackgroundTask> completedBgTask = new AtomicReference<>();
            BackgroundLoopRunner bgLoop = new BackgroundLoopRunner(
                    now::get, AgentLogger.SILENT, Runnable::run, timer,
                    new BackgroundLoopRunner.Listener() {
                        @Override
                        public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                            completedBgTask.set(task);
                        }

                        @Override
                        public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                        }
                    });

            ModelRef ref = new ModelRef("voice_preset:chatgpt", "gpt-realtime");
            ModelDescriptor desc = new ModelDescriptor(
                    ref, "ChatGPT", "gpt-realtime",
                    ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                    Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                    null, null, true);
            ModelPoolPort pool = new ModelPoolPort() {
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

                @Override
                public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef r) {
                }

                @Nullable
                @Override
                public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef r) {
                    return new ResolvedModelEndpoint(desc, "https://api.openai.com", "sk-test", "realtime|chatgpt", null);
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

            List<byte[]> sentAudio = new ArrayList<>();
            List<byte[]> sentImages = new ArrayList<>();
            List<String> toolOutputs = new ArrayList<>();
            List<String> deletedItemIds = new ArrayList<>();
            AtomicInteger cancelCount = new AtomicInteger();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicReference<ModelGatewayPort.RealtimeListener> capturedListener = new AtomicReference<>();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    return () -> {
                    };
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    capturedListener.set(listener);
                    return new RealtimeChannel() {
                        @Override
                        public void sendAudio(@NonNull byte[] pcm16) {
                            sentAudio.add(pcm16);
                        }

                        @Override
                        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                            sentImages.add(data);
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
                            cancelCount.incrementAndGet();
                        }

                        @Override
                        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                        }

                        @Override
                        public void deleteConversationItem(@NonNull String itemId) {
                            deletedItemIds.add(itemId);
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

            List<AgentMessage> finalizedOut = new ArrayList<>();
            MediaPerceptionHub perception = new MediaPerceptionHub(now::get);
            RealtimeRunner runner = new RealtimeRunner(
                    new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                    gateway, toolPort, resources, perception, assembler, guardrails,
                    memory, KeepAlivePort.NO_OP, HostPersonaOverride.named("TestBot"),
                    AmbientPolicySpi.DEFAULT,
                    proactivity, bgLoop, null, tracer, now::get, AgentLogger.SILENT,
                    Runnable::run, timer,
                    new RealtimeRunner.Callback() {
                        @Override
                        public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        }

                        @Override
                        public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                            finalizedOut.addAll(messages);
                        }

                        @Override
                        public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                        }
                    });

            // 1. 携带 16kHz Pre-roll (3200 bytes = 100ms) 与 1 条种子历史消息打开持续陪伴会话
            AgentMessage seedMsg = new AgentMessage(
                    "seed_1",
                    AgentMessage.Role.USER,
                    List.of(new ContentPart.Text("previous chat message")),
                    AgentMessage.Status.COMPLETE,
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    AgentUsage.EMPTY,
                    null,
                    AgentMessage.FinishReason.STOP,
                    now.get(),
                    now.get());
            byte[] preRoll16k = new byte[3_200];
            runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID,
                            null,
                            null,
                            List.of(),
                            null,
                            AudioOutputProfile.MEDIA_STREAM,
                            AgentTurnPolicy.BARGE_IN,
                            null,
                            RealtimeSessionMode.AMBIENT_COMPANION,
                            preRoll16k,
                            16_000),
                    List.of(seedMsg));

            // 协商 24kHz -> 16kHz Pre-roll 应自动重采样为 24kHz (4800 bytes) 并 flush
            capturedListener.get().onOpened(24_000, 24_000, false);
            assertEquals(1, sentAudio.size());
            assertEquals(4_800, sentAudio.get(0).length);

            // 2. 未经核心仲裁的静默环境声：绝不进入 UI/上下文，服务端自动触发的响应一律立即取消，且同步从服务端删除 itemId！
            capturedListener.get().onInputCommitted("item_amb_drop_1");
            capturedListener.get().onUserTranscriptDelta("ambient talk ");
            capturedListener.get().onUserTranscriptDone("ambient talk in room", "item_amb_drop_1");
            capturedListener.get().onResponseCreated("resp_unsolicited");
            assertEquals(1, cancelCount.get());
            assertTrue("Dropped ambient item must be deleted from server conversation",
                    deletedItemIds.contains("item_amb_drop_1"));
            List<MemoryEpisode> episodes = memory.recentEpisodes(10);
            assertTrue(episodes.stream().anyMatch(e -> "ambient_silent".equals(e.role())
                    && e.content().contains("ambient talk in room")));

            // 3. 明确呼唤核心意图（"TestBot 帮我查一下"）经核心仲裁升格放行 -> 保留该 itemId 并主动 createResponse
            capturedListener.get().onInputCommitted("item_amb_promote_2");
            capturedListener.get().onUserTranscriptDone("TestBot 帮我查一下资料", "item_amb_promote_2");
            assertFalse("Promoted core ambient item must remain in server conversation",
                    deletedItemIds.contains("item_amb_promote_2"));
            assertEquals(1, createResponseCount.get());
            capturedListener.get().onResponseCreated("resp_1");
            assertEquals(1, cancelCount.get());
            capturedListener.get().onAudioDelta("resp_1", "item_1", 0, new byte[640]);

            // 4. 命中 asyncBackground 慢工具 -> 立刻返回 accepted 并后台异步跑完；待 Response #1 response.done 后触发续播 Response #2
            capturedListener.get().onToolCall("call_slow", "deep_search", "{}");
            assertEquals(1, asyncToolRuns.get());
            assertEquals(1, toolOutputs.size());
            assertTrue(toolOutputs.get(0).contains("running_in_background"));
            assertEquals(1, createResponseCount.get());
            assertEquals(BackgroundTask.Status.COMPLETED, completedBgTask.get().status());

            // 5. Response #1 结束后自动触发唯一一次续播 createResponse，Response #2 结束后回到 IDLE 并验证视觉帧发送
            ProviderTemplate customTemplate = new ProviderTemplate(
                    "custom", "Custom", "", List.of("chat_completions"), true, "sk-...", null);
            assertEquals("custom", customTemplate.templateId());
            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            assertEquals(2, createResponseCount.get());
            capturedListener.get().onResponseCreated("resp_2");
            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            capturedListener.get().onInputCommitted();
            int audioCountBeforeImg = sentAudio.size();
            AtomicReference<Consumer<MediaFrame>> imageConsumer = new AtomicReference<>();
            runner.handleSignal(new SessionSignal.AttachMediaSource(new MediaInputSource() {
                @NonNull
                @Override
                public MediaSourceDescriptor descriptor() {
                    return new MediaSourceDescriptor("test:image", MediaModality.IMAGE, true, false);
                }

                @NonNull
                @Override
                public AgentSubscription open(
                        @NonNull Consumer<MediaFrame> onFrame,
                        @NonNull Consumer<AgentError> onError) {
                    imageConsumer.set(onFrame);
                    return () -> imageConsumer.set(null);
                }
            }));
            now.addAndGet(5_000L);
            imageConsumer.get().accept(MediaFrame.image("test:image", new byte[]{1, 2, 3, 4}, "image/jpeg", now.get()));
            assertEquals(audioCountBeforeImg, sentAudio.size());
            // Single Source of Truth: AMBIENT_COMPANION routes continuous background images to
            // MediaPerceptionHub (ContinuousVisualObserver / latest cache) instead of flooding
            // stale background frames into the Realtime WebSocket context.
            assertEquals(0, sentImages.size());
            assertNotNull(perception.latest(MediaModality.IMAGE));

            // 6. 关闭会话：严禁将静默未升格的环境转写写入上下文，仅回写升格后的核心对话，且不重复回写 seed_1
            runner.close();
            assertFalse(finalizedOut.stream().anyMatch(m -> "seed_1".equals(m.id())));
            assertFalse(finalizedOut.stream().anyMatch(m -> m.plainText().contains("ambient talk in room")));
            assertTrue(finalizedOut.stream().anyMatch(m -> m.plainText().contains("TestBot 帮我查一下资料")));

            bgLoop.shutdown();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void turnByTurnVoiceCall_usesServerVadNoBargeIn_gatesEcho_andDoesNotAutoCloseAfterExplicitTurn()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(5_000_000L);
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                    tempFolder.newFolder("vault_half"), now::get, AgentLogger.SILENT);
            DefaultMemoryService memory = new DefaultMemoryService(vault, now::get, false);
            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            DefaultResourceRegistry resources = new DefaultResourceRegistry();
            ContextAssembler assembler = ContextAssembler.builder(memory, resources)
                    .hostPersona(HostPersonaOverride.named("Assistant"))
                    .build();
            GuardrailChain guardrails = new GuardrailChain();
            TestToolPort toolPort = new TestToolPort(toolRegistry);
            AgentTracer tracer = new AgentTracer(now::get, AgentLogger.SILENT);

            ModelRef ref = new ModelRef("voice_preset:qwen", "qwen3.8-omni-flash-realtime");
            ModelDescriptor desc = new ModelDescriptor(
                    ref, "Qwen", "qwen3.8-omni-flash-realtime",
                    ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                    Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                    null, null, true);
            ModelPoolPort pool = new ModelPoolPort() {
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

                @Override
                public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef r) {
                }

                @Nullable
                @Override
                public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef r) {
                    return new ResolvedModelEndpoint(desc, "https://dashscope.aliyuncs.com", "sk-test", "realtime|qwen", null);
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

            List<RealtimeBehaviorHook.TurnDetectionPreference> openedTdPrefs = new ArrayList<>();
            List<byte[]> sentAudio = new ArrayList<>();
            AtomicReference<ModelGatewayPort.RealtimeListener> capturedListener = new AtomicReference<>();
            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    return () -> {
                    };
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    openedTdPrefs.add(request.turnDetection());
                    capturedListener.set(listener);
                    return new RealtimeChannel() {
                        @Override
                        public void sendAudio(@NonNull byte[] pcm16) {
                            sentAudio.add(pcm16);
                        }

                        @Override
                        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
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
                        }

                        @Override
                        public void cancelResponse() {
                        }

                        @Override
                        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                        }

                        @Override
                        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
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

            CountDownLatch singleTurnClosed = new CountDownLatch(1);
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
            RealtimeRunner runner = new RealtimeRunner(
                    new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                    gateway, toolPort, resources, new MediaPerceptionHub(now::get), assembler, guardrails,
                    memory, KeepAlivePort.NO_OP, HostPersonaOverride.named("TestBot"),
                    AmbientPolicySpi.DEFAULT,
                    null, null, null, tracer, now::get, AgentLogger.SILENT,
                    Runnable::run, timer,
                    new RealtimeRunner.Callback() {
                        @Override
                        public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                            latestSnapshot.set(snapshot);
                            if (snapshot == null) {
                                singleTurnClosed.countDown();
                            }
                        }

                        @Override
                        public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                        }

                        @Override
                        public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                        }
                    });

            AtomicReference<AudioInputStream.AudioFrameConsumer> audioConsumer = new AtomicReference<>();
            AudioInputStream stream = new AudioInputStream() {
                @NonNull
                @Override
                public AudioStreamDescriptor descriptor() {
                    return new AudioStreamDescriptor("test:audio", 16_000, 1, false, false, false, false);
                }

                @NonNull
                @Override
                public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                    audioConsumer.set(consumer);
                    return () -> audioConsumer.set(null);
                }
            };

            // 1. 交互式一问一答语音通话（助手播报期不打断，绝不锁死成按住说话）-> SERVER_VAD_NO_BARGE_IN + LISTENING
            runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID,
                            null,
                            stream,
                            List.of(),
                            null,
                            AudioOutputProfile.MEDIA_STREAM,
                            AgentTurnPolicy.TURN_BY_TURN,
                            null,
                            RealtimeSessionMode.INTERACTIVE_CALL,
                            null,
                            16_000),
                    List.of());
            assertEquals(RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_NO_BARGE_IN, openedTdPrefs.get(0));
            capturedListener.get().onOpened(16_000, 24_000, false);
            assertEquals(TransportState.CONNECTED, latestSnapshot.get().transportState());
            assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, latestSnapshot.get().audioGate());

            // 一问一答空闲聆听态可直接说话，无需按住
            audioConsumer.get().onPcm16(new byte[3_840], 16_000, now.get());
            assertEquals(1, sentAudio.size());

            // 助手回复期间一问一答策略闭合上行闸门，防止打断
            capturedListener.get().onResponseCreated("resp_half_turn");
            audioConsumer.get().onPcm16(new byte[3_840], 16_000, now.get());
            assertEquals(1, sentAudio.size());
            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());

            // 按住或物理VAD触发显式活动（ActivityStart）-> 提交后仍不挂断长连
            runner.handleSignal(new SessionSignal.ActivityStart("ui_orb", null, true));
            assertEquals(AudioGateState.HOLDING, latestSnapshot.get().audioGate());
            audioConsumer.get().onPcm16(new byte[4_096], 16_000, now.get());
            assertEquals(2, sentAudio.size());
            runner.handleSignal(new SessionSignal.ActivityEnd("ui_orb", null, null, false));
            capturedListener.get().onResponseCreated("resp_half_instant");
            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            assertTrue(runner.isRunning());
            assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());

            // 按住后上滑取消（ActivityCancel）-> 立刻恢复 OPEN
            runner.handleSignal(new SessionSignal.ActivityStart("ui_orb", null, true));
            runner.handleSignal(new SessionSignal.ActivityCancel("ui_orb", null));
            assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, latestSnapshot.get().audioGate());

            // 2. 切换至实时打断（BARGE_IN）-> 放开自由流式上行；无 AEC 播报期间门控防回声，播报结束自动恢复
            runner.handleSignal(new SessionSignal.SetTurnPolicy(AgentTurnPolicy.BARGE_IN));
            assertEquals(AudioGateState.OPEN, latestSnapshot.get().audioGate());
            audioConsumer.get().onPcm16(new byte[3_840], 16_000, now.get());
            assertEquals(3, sentAudio.size());

            capturedListener.get().onResponseCreated("resp_full_1");
            audioConsumer.get().onPcm16(new byte[3_840], 16_000, now.get());
            assertEquals(3, sentAudio.size());

            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            audioConsumer.get().onPcm16(new byte[3_840], 16_000, now.get());
            assertEquals(4, sentAudio.size());

            // 3. 单轮空闲短会话（SINGLE_TURN_QA）-> 必须使用 MANUAL_COMMIT 并在回答后自动关闭
            runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID,
                            null,
                            stream,
                            List.of(),
                            null,
                            AudioOutputProfile.MEDIA_STREAM,
                            AgentTurnPolicy.BARGE_IN,
                            null,
                            RealtimeSessionMode.SINGLE_TURN_QA,
                            null,
                            16_000),
                    List.of());
            assertEquals(RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT, openedTdPrefs.get(1));
            capturedListener.get().onOpened(16_000, 24_000, false);
            audioConsumer.get().onPcm16(new byte[4_096], 16_000, now.get());
            runner.handleSignal(new SessionSignal.ActivityEnd("ui_orb", null, null, true));
            capturedListener.get().onResponseCreated("resp_single");
            capturedListener.get().onResponseDone(AgentUsage.EMPTY);
            assertTrue(singleTurnClosed.await(2, TimeUnit.SECONDS));
            assertFalse(runner.isRunning());
        } finally {
            timer.shutdownNow();
        }
    }
}
