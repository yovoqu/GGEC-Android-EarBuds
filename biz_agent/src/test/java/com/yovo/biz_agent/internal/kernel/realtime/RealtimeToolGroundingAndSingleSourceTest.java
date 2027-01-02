package com.yovo.biz_agent.internal.kernel.realtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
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
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.RealtimeProtocolProfile;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Verifies the unified bottom-up single-source-of-truth invariants:
 * 1) Non-inline-image realtime protocols (e.g. Qwen input_image_buffer.append) ground the exact
 *    tool-returned image bytes via fast VLM before submitting function_call_output and never send
 *    dangling uncommitted images;
 * 2) Ambient companion mode never passively floods background images into the realtime channel
 *    while MediaPerceptionHub + observerHook still receive every frame;
 * 3) DeliverProactiveCompanion with triggerImageBytes binds the exact trigger image onto the
 *    finalized assistant whisper message with MessageOrigin.PROACTIVE_COMPANION;
 * 4) Duplicate server-queued responses arriving during playback drain are cancelled without
 *    prematurely settling active playback.
 */
public final class RealtimeToolGroundingAndSingleSourceTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void nonInlineImageChannelGroundsExactToolImageBytesIntoFunctionCallOutput() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(10_000L);
            byte[] boardingPassJpeg = "FAKE_BOARDING_PASS_B14".getBytes(StandardCharsets.UTF_8);

            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            toolRegistry.replaceOwnerTools("camera_owner", List.of(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "get_camera_image",
                            "Get camera image",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            8_000L,
                            Set.of(ModelCapability.TOOL_CALLING));
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    callback.accept(new ToolOutcome.Respond(
                            "{\"source\":\"LIVE_STREAM_CACHE\",\"image_ref_id\":\"img_b14\"}",
                            List.of(new ContentPart.Image(boardingPassJpeg, "image/jpeg", now.get()))));
                }
            }));

            ModelRef rtRef = new ModelRef("qwen", "qwen3.8-omni-flash-realtime");
            ModelRef fastRef = new ModelRef("qwen", "qwen3.5-flash");
            ModelPoolPort pool = dualModelPool(rtRef, fastRef);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicReference<byte[]> groundedImageBytes = new AtomicReference<>();
            List<String> sentToolOutputs = new ArrayList<>();
            AtomicInteger sendToolOutputWithImagesCount = new AtomicInteger();
            AtomicInteger sendImageCount = new AtomicInteger();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    for (AgentMessage msg : request.messages()) {
                        for (ContentPart part : msg.parts()) {
                            if (part instanceof ContentPart.Image img) {
                                groundedImageBytes.set(img.data());
                            }
                        }
                    }
                    listener.onTextDelta("{\"scene\":\"A boarding pass for flight CA1832.\","
                            + "\"visible_text\":[\"FLIGHT: CA1832\",\"GATE: B14\",\"SEAT: 12A\"],"
                            + "\"key_details\":\"Gate is B14 and seat is 12A.\"}");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    listenerRef.set(listener);
                    return new StubRealtimeChannel(
                            qwenProtocolProfile(),
                            sendImageCount, sendToolOutputWithImagesCount,
                            sentToolOutputs, createResponseCount, new AtomicInteger());
                }
            };

            MediaPerceptionHub perceptionHub = new MediaPerceptionHub(now::get);
            AtomicInteger observedFrames = new AtomicInteger();
            perceptionHub.setObserverHook(frame -> observedFrames.incrementAndGet());

            RealtimeRunner runner = buildRunner(now, pool, gateway, toolRegistry, perceptionHub, timer, latestSnapshot);
            TestImageSource imageSource = new TestImageSource();
            runner.open(new YoBotAgentPlugin(), new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    null,
                    List.of(imageSource),
                    null,
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentTurnPolicy.BARGE_IN,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    0), List.of());

            ModelGatewayPort.RealtimeListener listener = listenerRef.get();
            assertNotNull(listener);
            listener.onOpened(16_000, 24_000, false);

            // 1. Background image arriving in AMBIENT_COMPANION must reach observerHook, NEVER flood channel.sendImage
            imageSource.emit("CEILING_AC_BG".getBytes(StandardCharsets.UTF_8), now.get());
            assertEquals("Observer hook must still receive every AV stream frame", 1, observedFrames.get());
            assertEquals("Ambient background frame must NOT flood realtime WebSocket", 0, sendImageCount.get());

            // 2. Explicit turn calls get_camera_image on non-inline-image channel (Qwen)
            runner.handleSignal(new SessionSignal.SendContent("user", "看看登机牌是哪个登机口"));
            listener.onResponseCreated("resp_1");
            listener.onToolCall("call_cam_1", "get_camera_image", "{}");
            listener.onResponseDone(AgentUsage.EMPTY);

            assertArrayEquals("Visual grounder must inspect exact tool-returned bytes",
                    boardingPassJpeg, groundedImageBytes.get());
            assertEquals("Must NOT call sendToolOutputWithImages on non-inline-image dialect",
                    0, sendToolOutputWithImagesCount.get());
            assertEquals(1, sentToolOutputs.size());
            String submittedJson = sentToolOutputs.get(0);
            assertTrue("Tool output must contain grounded GATE: B14", submittedJson.contains("GATE: B14"));
            assertTrue("Tool output must contain visual_grounding", submittedJson.contains("visual_grounding"));
            assertTrue("Tool output must contain grounding_rule", submittedJson.contains("grounding_rule"));
            assertTrue("Followup response.create must be triggered", createResponseCount.get() >= 2);

            // Verify tool message in snapshot holds exact same boardingPassJpeg thumbnail
            AgentSessionSnapshot snap = latestSnapshot.get();
            assertNotNull(snap);
            byte[] uiToolThumb = null;
            for (AgentMessage msg : snap.messages()) {
                if (msg.role() == AgentMessage.Role.TOOL) {
                    for (ContentPart part : msg.parts()) {
                        if (part instanceof ContentPart.Image img) {
                            uiToolThumb = img.data();
                        }
                    }
                }
            }
            assertArrayEquals("UI tool card thumbnail must equal exact grounded bytes",
                    boardingPassJpeg, uiToolThumb);

            runner.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void proactiveWhisperBindsExactTriggerImageAndCancelsDuplicateResponseDuringPlaybackDrain()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(20_000L);
            byte[] hazardJpeg = "HIGH_VOLTAGE_10000V".getBytes(StandardCharsets.UTF_8);

            ModelRef rtRef = new ModelRef("qwen", "qwen3.8-omni-flash-realtime");
            ModelRef fastRef = new ModelRef("qwen", "qwen3.5-flash");
            ModelPoolPort pool = dualModelPool(rtRef, fastRef);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicInteger cancelCount = new AtomicInteger();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
            AtomicBoolean sinkPlaying = new AtomicBoolean(true);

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
                    return new StubRealtimeChannel(
                            qwenProtocolProfile(),
                            new AtomicInteger(), new AtomicInteger(),
                            new ArrayList<>(), new AtomicInteger(), cancelCount);
                }
            };

            AudioOutputSink playingSink = new AudioOutputSink() {
                @Override
                public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
                }

                @Override
                public void writePcm16(@NonNull byte[] pcm16) {
                }

                @Override
                public void clearBuffer() {
                }

                @Override
                public void stop() {
                }

                @Override
                public boolean isPlaying() {
                    return sinkPlaying.get();
                }

                @Override
                public int playedDurationMs() {
                    return 500;
                }
            };

            RealtimeRunner runner = buildRunner(
                    now, pool, gateway, new DefaultToolRegistry(), new MediaPerceptionHub(now::get),
                    timer, latestSnapshot);
            runner.open(new YoBotAgentPlugin(), new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    null,
                    List.of(),
                    playingSink,
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentTurnPolicy.BARGE_IN,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    0), List.of());

            ModelGatewayPort.RealtimeListener listener = listenerRef.get();
            assertNotNull(listener);
            listener.onOpened(16_000, 24_000, false);

            // Deliver proactive whisper with exact trigger image bytes via explicit DeliverProactiveCompanion
            runner.handleSignal(new SessionSignal.DeliverProactiveCompanion(
                    "evt_safety_1",
                    ProactiveHelpDomain.SAFETY_ERROR,
                    "前方高压湿滑，请绕行注意安全。",
                    9,
                    hazardJpeg,
                    "image/jpeg"));

            listener.onResponseCreated("resp_pro_1");
            listener.onAssistantTranscriptDone("前方高压湿滑，请绕行注意安全。");
            listener.onResponseDone(AgentUsage.EMPTY);

            // Now sink is still playing -> turn is DRAINING_PLAYBACK.
            // A duplicate server-queued response arrives (like Qwen semantic_vad auto-response):
            int cancelsBefore = cancelCount.get();
            listener.onResponseCreated("resp_dup_2");
            listener.onAssistantTranscriptDone("重复回复不应落盘");
            listener.onResponseDone(AgentUsage.EMPTY);

            assertEquals("Duplicate response during playback drain must be cancelled",
                    cancelsBefore + 1, cancelCount.get());

            AgentSessionSnapshot snap = latestSnapshot.get();
            assertNotNull(snap);
            int assistantCount = 0;
            byte[] attachedImg = null;
            for (AgentMessage msg : snap.messages()) {
                if (msg.role() == AgentMessage.Role.ASSISTANT) {
                    assistantCount++;
                    assertEquals(AgentMessage.MessageOrigin.PROACTIVE_COMPANION, msg.origin());
                    assertFalse("modelLabel must never use proactive: prefix",
                            msg.modelLabel() != null && msg.modelLabel().startsWith("proactive:"));
                    assertFalse("Cancelled duplicate transcript must not be persisted",
                            msg.plainText().contains("重复回复"));
                    for (ContentPart part : msg.parts()) {
                        if (part instanceof ContentPart.Image img) {
                            attachedImg = img.data();
                        }
                    }
                }
            }
            assertEquals("Exactly one proactive assistant message must exist", 1, assistantCount);
            assertArrayEquals("Proactive whisper message must carry exact trigger image bytes",
                    hazardJpeg, attachedImg);

            sinkPlaying.set(false);
            runner.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void qwenAutoVadPromotionSkipsDuplicateCreateResponseAndBlocksUnsolicitedResponseWhileToolInFlight()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(30_000L);
            byte[] ceilingJpeg = "CEILING_AC_PHOTO".getBytes(StandardCharsets.UTF_8);

            AtomicReference<Consumer<ToolOutcome>> deferredToolCallback = new AtomicReference<>();
            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            toolRegistry.replaceOwnerTools("cam", List.of(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "inspect_view",
                            "Inspect current camera frame",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            8_000L,
                            Set.of(ModelCapability.TOOL_CALLING));
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    deferredToolCallback.set(callback);
                }
            }));

            ModelRef rtRef = new ModelRef("qwen", "qwen3.8-omni-flash-realtime");
            ModelRef fastRef = new ModelRef("qwen", "qwen3.5-flash");
            ModelPoolPort pool = dualModelPool(rtRef, fastRef);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicInteger cancelCount = new AtomicInteger();
            List<String> sentToolOutputs = new ArrayList<>();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    listener.onTextDelta("{\"scene\":\"A ceiling-mounted air conditioning unit.\","
                            + "\"visible_text\":[],\"key_details\":\"Only a ceiling AC unit is visible, no boarding pass.\"}");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    listenerRef.set(listener);
                    return new StubRealtimeChannel(
                            qwenProtocolProfile(),
                            new AtomicInteger(), new AtomicInteger(),
                            sentToolOutputs, createResponseCount, cancelCount);
                }
            };

            RealtimeRunner runner = buildRunner(
                    now, pool, gateway, toolRegistry, new MediaPerceptionHub(now::get),
                    directCommandAmbientPolicy("帮我看看", "看看前面"),
                    timer, latestSnapshot);
            runner.open(new YoBotAgentPlugin(), new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    null,
                    List.of(),
                    null,
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentTurnPolicy.BARGE_IN,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    0), List.of());

            ModelGatewayPort.RealtimeListener listener = listenerRef.get();
            assertNotNull(listener);
            listener.onOpened(16_000, 24_000, false);

            // 1) Server commits ambient user speech; fast explicit_direct_command promotes BEFORE auto-response arrives.
            listener.onInputCommitted("item_u1");
            listener.onUserTranscriptDone("帮我看看前面这张登机牌是哪个登机口", "item_u1");
            assertEquals("Must adopt in-flight Qwen auto-VAD response instead of sending duplicate createResponse",
                    0, createResponseCount.get());

            // 2) Server's single auto-VAD response arrives and calls inspect_view (still in-flight).
            listener.onResponseCreated("resp_1");
            listener.onToolCall("call_1", "inspect_view", "{}");
            listener.onResponseDone(AgentUsage.EMPTY);

            // 3) Even if an unsolicited duplicate response arrives while tool is still executing, cancel & drop it!
            int cancelsBefore = cancelCount.get();
            listener.onResponseCreated("resp_unsolicited");
            listener.onAudioDelta("resp_unsolicited", "item_bad", 0, new byte[]{1, 2, 3, 4});
            listener.onAssistantTranscriptDelta("resp_unsolicited", "登机牌上的登机口是B12。");
            listener.onAssistantTranscriptDone("登机牌上的登机口是B12。");
            listener.onResponseDone(AgentUsage.EMPTY);
            assertEquals("Unsolicited response while tool is in flight must be cancelled",
                    cancelsBefore + 1, cancelCount.get());

            // 4) Tool finishes -> ToolImageVisualGrounder grounds ceiling AC -> submits ONE followup response.create
            assertNotNull(deferredToolCallback.get());
            deferredToolCallback.get().accept(new ToolOutcome.Respond(
                    "{\"source\":\"LIVE_STREAM_CACHE\"}",
                    List.of(new ContentPart.Image(ceilingJpeg, "image/jpeg", now.get()))));
            assertEquals("Exactly one followup createResponse must be sent after tool grounding",
                    1, createResponseCount.get());
            assertTrue("Grounded output must enforce mismatch honesty rule",
                    sentToolOutputs.get(0).contains("NEVER invent or guess"));

            // 5) Real grounded followup response speaks cleanly
            listener.onResponseCreated("resp_2");
            listener.onAssistantTranscriptDone("画面里只有天花板空调，没有看到登机牌。");
            listener.onResponseDone(AgentUsage.EMPTY);

            AgentSessionSnapshot snap = latestSnapshot.get();
            assertNotNull(snap);
            List<String> assistantTexts = new ArrayList<>();
            for (AgentMessage msg : snap.messages()) {
                if (msg.role() == AgentMessage.Role.ASSISTANT && !msg.plainText().isBlank()) {
                    assistantTexts.add(msg.plainText());
                }
            }
            assertEquals("Only the single truthful post-tool reply must be persisted", 1, assistantTexts.size());
            assertFalse("Hallucinated B12 from cancelled unsolicited response must NEVER persist",
                    assistantTexts.get(0).contains("B12"));
            assertTrue(assistantTexts.get(0).contains("天花板空调"));

            runner.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void qwenSlowStageBPromotionAfterAutoResponseCancelledSendsSingleCreateResponse() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(40_000L);
            ModelRef rtRef = new ModelRef("qwen", "qwen3.8-omni-flash-realtime");
            ModelRef fastRef = new ModelRef("qwen", "qwen3.5-flash");
            ModelPoolPort pool = dualModelPool(rtRef, fastRef);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicInteger cancelCount = new AtomicInteger();
            AtomicInteger stageBCalls = new AtomicInteger();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    stageBCalls.incrementAndGet();
                    listener.onTextDelta("{\"reply\":true,\"urgency\":8,\"reason\":\"direct_user_question\"}");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    listenerRef.set(listener);
                    return new StubRealtimeChannel(
                            qwenProtocolProfile(),
                            new AtomicInteger(), new AtomicInteger(),
                            new ArrayList<>(), createResponseCount, cancelCount);
                }
            };

            RealtimeRunner runner = buildRunner(
                    now, pool, gateway, new DefaultToolRegistry(), new MediaPerceptionHub(now::get),
                    AmbientPolicySpi.DEFAULT, timer, latestSnapshot);
            runner.open(new YoBotAgentPlugin(), new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    null,
                    List.of(),
                    null,
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentTurnPolicy.BARGE_IN,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    0), List.of());

            ModelGatewayPort.RealtimeListener listener = listenerRef.get();
            assertNotNull(listener);
            listener.onOpened(16_000, 24_000, false);

            // 1) Server commits ambient speech and immediately spawns an auto-VAD response while still silent.
            listener.onInputCommitted("item_slow");
            listener.onResponseCreated("resp_auto");
            listener.onAssistantTranscriptDone("不应落盘的自动抢答");
            listener.onResponseDone(AgentUsage.EMPTY);
            assertEquals("Auto-VAD response arriving during silent observation must be cancelled",
                    1, cancelCount.get());
            assertEquals("No createResponse should be sent before Stage B promotes",
                    0, createResponseCount.get());

            // 2) Transcript completes later -> falls through Stage A to Stage B semantic arbiter -> promotes!
            listener.onUserTranscriptDone("请问前面那家咖啡店的拿铁多少钱？", "item_slow");
            assertEquals("Stage B semantic arbiter must be invoked once", 1, stageBCalls.get());
            assertEquals("Exactly 1 createResponse must be sent after auto-response was cancelled",
                    1, createResponseCount.get());

            // 3) Real promoted response speaks cleanly
            listener.onResponseCreated("resp_promoted");
            listener.onAssistantTranscriptDone("前面咖啡店的拿铁是三十二元。");
            listener.onResponseDone(AgentUsage.EMPTY);

            AgentSessionSnapshot snap = latestSnapshot.get();
            assertNotNull(snap);
            List<String> assistantTexts = new ArrayList<>();
            for (AgentMessage msg : snap.messages()) {
                if (msg.role() == AgentMessage.Role.ASSISTANT && !msg.plainText().isBlank()) {
                    assistantTexts.add(msg.plainText());
                }
            }
            assertEquals("Only the promoted reply must be persisted", 1, assistantTexts.size());
            assertTrue(assistantTexts.get(0).contains("三十二元"));
            assertFalse(assistantTexts.get(0).contains("自动抢答"));

            runner.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void grokAudioOnlyProfileUsesAlwaysAutoAndGroundedTextFallback() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(50_000L);
            byte[] ceilingLampJpeg = "CEILING_LED_LAMP_ONLY".getBytes(StandardCharsets.UTF_8);

            DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
            toolRegistry.replaceOwnerTools("cam", List.of(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "inspect_view",
                            "Inspect current camera frame",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            8_000L,
                            Set.of(ModelCapability.TOOL_CALLING));
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    callback.accept(new ToolOutcome.Respond(
                            "{\"source\":\"LIVE_STREAM_CACHE\"}",
                            List.of(new ContentPart.Image(ceilingLampJpeg, "image/jpeg", now.get()))));
                }
            }));

            ModelRef rtRef = new ModelRef("xai", "grok-voice-agent");
            ModelRef fastRef = new ModelRef("openai", "gpt-4.1-mini");
            ModelPoolPort pool = audioOnlyRealtimeDualModelPool(rtRef, fastRef);

            RealtimeProtocolProfile grokProfile = new RealtimeProtocolProfile(
                    RealtimeProtocolProfile.VadAutoResponsePolicy.ALWAYS_AUTO,
                    RealtimeProtocolProfile.ToolImageDeliveryPolicy.GROUNDED_TEXT_FALLBACK,
                    RealtimeProtocolProfile.ContextInjectionPolicy.PER_TURN_OVERRIDE,
                    true,
                    true,
                    false,
                    false);

            AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef = new AtomicReference<>();
            AtomicReference<byte[]> groundedImageBytes = new AtomicReference<>();
            AtomicInteger sendImageCount = new AtomicInteger();
            AtomicInteger sendToolOutputWithImagesCount = new AtomicInteger();
            AtomicInteger createResponseCount = new AtomicInteger();
            AtomicInteger cancelCount = new AtomicInteger();
            List<String> sentToolOutputs = new ArrayList<>();
            AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();

            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    for (AgentMessage msg : request.messages()) {
                        for (ContentPart part : msg.parts()) {
                            if (part instanceof ContentPart.Image img) {
                                groundedImageBytes.set(img.data());
                            }
                        }
                    }
                    listener.onTextDelta("{\"scene\":\"A plain white ceiling with a round LED lamp.\","
                            + "\"visible_text\":[],"
                            + "\"key_details\":\"Only a ceiling lamp is visible; no coffee menu or prices appear.\"}");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    listenerRef.set(listener);
                    return new StubRealtimeChannel(
                            grokProfile,
                            sendImageCount, sendToolOutputWithImagesCount,
                            sentToolOutputs, createResponseCount, cancelCount);
                }
            };

            RealtimeRunner runner = buildRunner(
                    now, pool, gateway, toolRegistry, new MediaPerceptionHub(now::get),
                    directCommandAmbientPolicy("帮我看看"),
                    timer, latestSnapshot);
            runner.open(new YoBotAgentPlugin(), new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    null,
                    List.of(),
                    null,
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentTurnPolicy.BARGE_IN,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    0), List.of());

            ModelGatewayPort.RealtimeListener listener = listenerRef.get();
            assertNotNull(listener);
            listener.onOpened(24_000, 24_000, false);

            // 1) Fast promotion on ALWAYS_AUTO profile skips duplicate createResponse
            listener.onInputCommitted("item_grok_1");
            listener.onUserTranscriptDone("帮我看看前面菜单上的美式咖啡多少钱", "item_grok_1");
            assertEquals("ALWAYS_AUTO profile must adopt in-flight server auto-response on fast promotion",
                    0, createResponseCount.get());

            // 2) Server auto-response calls inspect_view -> grounded via ToolImageVisualGrounder, NEVER sendImage
            listener.onResponseCreated("resp_grok_1");
            listener.onToolCall("call_grok_1", "inspect_view", "{}");
            listener.onResponseDone(AgentUsage.EMPTY);

            assertArrayEquals("Visual grounder must inspect exact tool-returned bytes",
                    ceilingLampJpeg, groundedImageBytes.get());
            assertEquals("Audio-only GROUNDED_TEXT_FALLBACK must never call sendImage",
                    0, sendImageCount.get());
            assertEquals("Audio-only GROUNDED_TEXT_FALLBACK must never call sendToolOutputWithImages",
                    0, sendToolOutputWithImagesCount.get());
            assertEquals(1, sentToolOutputs.size());
            String groundedOut = sentToolOutputs.get(0);
            assertTrue("Tool output must contain visual_grounding", groundedOut.contains("visual_grounding"));
            assertTrue("Tool output must describe what is actually visible", groundedOut.contains("LED lamp"));
            assertTrue("Tool output must enforce mismatch honesty rule",
                    groundedOut.contains("truthfully describe what IS visible")
                            && groundedOut.contains("NEVER invent or guess"));
            assertEquals("Exactly 1 post-tool followup createResponse must be sent",
                    1, createResponseCount.get());

            runner.close();
        } finally {
            timer.shutdownNow();
        }
    }

    private RealtimeRunner buildRunner(
            AtomicLong now,
            ModelPoolPort pool,
            ModelGatewayPort gateway,
            DefaultToolRegistry toolRegistry,
            MediaPerceptionHub perceptionHub,
            ScheduledExecutorService timer,
            AtomicReference<AgentSessionSnapshot> latestSnapshot) throws Exception {
        return buildRunner(
                now, pool, gateway, toolRegistry, perceptionHub, AmbientPolicySpi.DEFAULT, timer, latestSnapshot);
    }

    private RealtimeRunner buildRunner(
            AtomicLong now,
            ModelPoolPort pool,
            ModelGatewayPort gateway,
            DefaultToolRegistry toolRegistry,
            MediaPerceptionHub perceptionHub,
            AmbientPolicySpi ambientPolicy,
            ScheduledExecutorService timer,
            AtomicReference<AgentSessionSnapshot> latestSnapshot) throws Exception {
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                tempFolder.newFolder("rt_ssot_" + System.nanoTime()), now::get, AgentLogger.SILENT);
        DefaultMemoryService memory = new DefaultMemoryService(vault, now::get, false);
        ContextAssembler assembler = ContextAssembler.builder(memory, new DefaultResourceRegistry())
                .hostPersona(HostPersonaOverride.named("TestBot"))
                .build();
        return new RealtimeRunner(
                new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                gateway,
                new TestToolPort(toolRegistry),
                new DefaultResourceRegistry(),
                perceptionHub,
                assembler,
                new GuardrailChain(),
                memory,
                KeepAlivePort.NO_OP,
                HostPersonaOverride.named("TestBot"),
                ambientPolicy,
                null,
                null,
                null,
                new AgentTracer(now::get, AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                new RealtimeRunner.Callback() {
                    @Override
                    public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        latestSnapshot.set(snapshot);
                    }

                    @Override
                    public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                    }
                });
    }

    private static RealtimeProtocolProfile qwenProtocolProfile() {
        return new RealtimeProtocolProfile(
                RealtimeProtocolProfile.VadAutoResponsePolicy.ALWAYS_AUTO,
                RealtimeProtocolProfile.ToolImageDeliveryPolicy.GROUNDED_TEXT_FALLBACK,
                RealtimeProtocolProfile.ContextInjectionPolicy.SYSTEM_ITEM_THEN_CREATE,
                true,
                true,
                false,
                true);
    }

    private static AmbientPolicySpi directCommandAmbientPolicy(@NonNull String... patterns) {
        List<String> list = List.of(patterns);
        return new AmbientPolicySpi() {
            @NonNull
            @Override
            public List<String> directCommandPatterns() {
                return list;
            }
        };
    }

    private static ModelPoolPort audioOnlyRealtimeDualModelPool(ModelRef rtRef, ModelRef fastRef) {
        ModelDescriptor rtDesc = new ModelDescriptor(
                rtRef, "Grok Voice Agent", rtRef.modelId(),
                ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.TOOL_CALLING,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                null, null, true);
        ModelDescriptor fastDesc = new ModelDescriptor(
                fastRef, "Fast VLM", fastRef.modelId(),
                ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.VISION_IMAGE),
                128_000, 4_096, true);
        ResolvedModelEndpoint rtEp = new ResolvedModelEndpoint(
                rtDesc, "wss://api.x.ai/v1/realtime", "k", "xai", null);
        ResolvedModelEndpoint fastEp = new ResolvedModelEndpoint(
                fastDesc, "https://api.openai.com/v1", "k", "openai_chat", null);
        return new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(rtDesc, fastDesc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(
                        ModelCapabilitySlot.DEFAULT_REALTIME, rtRef,
                        ModelCapabilitySlot.DEFAULT_FAST_UTILITY, fastRef);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                if (ref.equals(rtRef)) {
                    return rtEp;
                }
                if (ref.equals(fastRef)) {
                    return fastEp;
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
    }

    private static ModelPoolPort dualModelPool(ModelRef rtRef, ModelRef fastRef) {
        ModelDescriptor rtDesc = new ModelDescriptor(
                rtRef, "Qwen Realtime", rtRef.modelId(),
                ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING, ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                null, null, true);
        ModelDescriptor fastDesc = new ModelDescriptor(
                fastRef, "Qwen Fast VLM", fastRef.modelId(),
                ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.VISION_IMAGE),
                128_000, 4_096, true);
        ResolvedModelEndpoint rtEp = new ResolvedModelEndpoint(
                rtDesc, "wss://dashscope.aliyuncs.com", "k", "qwen", null);
        ResolvedModelEndpoint fastEp = new ResolvedModelEndpoint(
                fastDesc, "https://dashscope.aliyuncs.com", "k", "qwen_chat", null);
        return new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(rtDesc, fastDesc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(
                        ModelCapabilitySlot.DEFAULT_REALTIME, rtRef,
                        ModelCapabilitySlot.DEFAULT_FAST_UTILITY, fastRef);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                if (ref.equals(rtRef)) {
                    return rtEp;
                }
                if (ref.equals(fastRef)) {
                    return fastEp;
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
    }

    private static final class TestImageSource implements MediaInputSource {
        @Nullable
        private Consumer<MediaFrame> onFrame;

        @NonNull
        @Override
        public MediaSourceDescriptor descriptor() {
            return new MediaSourceDescriptor("cam_stream", MediaModality.IMAGE, true, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(
                @NonNull Consumer<MediaFrame> onFrame,
                @NonNull Consumer<AgentError> onError) {
            this.onFrame = onFrame;
            return () -> this.onFrame = null;
        }

        void emit(byte[] payload, long ts) {
            if (onFrame != null) {
                onFrame.accept(new MediaFrame(
                        "cam_stream", MediaModality.IMAGE, "image/jpeg", payload, ts, 280, 200, 0L, Map.of()));
            }
        }
    }

    private static final class StubRealtimeChannel implements ModelGatewayPort.RealtimeChannel {
        private final RealtimeProtocolProfile protocolProfile;
        private final AtomicInteger sendImageCount;
        private final AtomicInteger sendToolOutputWithImagesCount;
        private final List<String> sentToolOutputs;
        private final AtomicInteger createResponseCount;
        private final AtomicInteger cancelCount;

        StubRealtimeChannel(
                @NonNull RealtimeProtocolProfile protocolProfile,
                AtomicInteger sendImageCount,
                AtomicInteger sendToolOutputWithImagesCount,
                List<String> sentToolOutputs,
                AtomicInteger createResponseCount,
                AtomicInteger cancelCount) {
            this.protocolProfile = protocolProfile;
            this.sendImageCount = sendImageCount;
            this.sendToolOutputWithImagesCount = sendToolOutputWithImagesCount;
            this.sentToolOutputs = sentToolOutputs;
            this.createResponseCount = createResponseCount;
            this.cancelCount = cancelCount;
        }

        @NonNull
        @Override
        public RealtimeProtocolProfile protocolProfile() {
            return protocolProfile;
        }

        @Override
        public void sendAudio(@NonNull byte[] pcm16) {
        }

        @Override
        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
            sendImageCount.incrementAndGet();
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
        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
            sentToolOutputs.add(outputJson);
        }

        @Override
        public int sendToolOutputWithImages(
                @NonNull String callId,
                @NonNull String outputJson,
                @NonNull List<ContentPart.Image> images) {
            sendToolOutputWithImagesCount.incrementAndGet();
            sentToolOutputs.add(outputJson);
            return images.size();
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
    }
}
