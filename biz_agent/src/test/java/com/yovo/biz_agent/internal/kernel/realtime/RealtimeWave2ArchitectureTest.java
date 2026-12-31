package com.yovo.biz_agent.internal.kernel.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.core.ReasoningLoop;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.tool.ToolExecutionEvent;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentFaultEvent;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillPort;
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
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCandidate;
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
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class RealtimeWave2ArchitectureTest {

    private ScheduledExecutorService timer;
    private AtomicLong clockMs;

    @Before
    public void setUp() {
        timer = Executors.newSingleThreadScheduledExecutor();
        clockMs = new AtomicLong(1_700_000_000_000L);
    }

    @After
    public void tearDown() {
        timer.shutdownNow();
    }

    @Test
    public void turnCommitOwnershipResolvesAllFourModes() {
        assertEquals(TurnCommitOwnership.CLIENT_MANUAL,
                TurnCommitOwnership.resolve(true, RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT));
        assertEquals(TurnCommitOwnership.SERVER_VAD_NO_AUTO_REPLY,
                TurnCommitOwnership.resolve(true, RealtimeBehaviorHook.TurnDetectionPreference.AMBIENT_SILENT_OBSERVE));
        assertEquals(TurnCommitOwnership.SERVER_VAD_AUTO_REPLY,
                TurnCommitOwnership.resolve(true, RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN));
        assertEquals(TurnCommitOwnership.SERVER_VAD_AUTO_REPLY,
                TurnCommitOwnership.resolve(true, RealtimeBehaviorHook.TurnDetectionPreference.SEMANTIC_VAD_LOW_EAGERNESS));
        assertEquals(TurnCommitOwnership.NATIVE_FULL_DUPLEX,
                TurnCommitOwnership.resolve(false, RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN));
    }

    @Test
    public void serverVadModesSkipEmptyCommitAndIgnoreStaleEmptyCommitDuringActiveResponse() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // ActivityStart clears audio buffer even in SERVER_VAD_BARGE_IN
        h.runner.handleSignal(new SessionSignal.ActivityStart("btn", "tok_1", true));
        assertEquals(1, h.channel.clearAudioCalls.get());

        // Server VAD already committed audio -> ActivityEnd must NOT send empty commitAudio
        h.listener.onInputCommitted("item_1");
        h.runner.handleSignal(new SessionSignal.ActivityEnd("btn", "tok_1", null, false));
        assertEquals(0, h.channel.commitAudioCalls.get());
        assertEquals(AgentTurnState.THINKING, h.latestSnapshot().turnState());

        // Server starts healthy response, then a stale 0.00ms TURN_REJECTED arrives -> must NOT tear down response
        h.listener.onResponseCreated("resp_healthy");
        h.listener.onError(new AgentError(
                AgentError.Kind.TURN_REJECTED,
                "input_audio_buffer_commit_empty",
                "Error committing input audio buffer: buffer too small. Expected at least 100ms of audio, but buffer only has 0.00ms of audio.",
                false));
        assertEquals(AgentTurnState.THINKING, h.latestSnapshot().turnState());
        assertNull(h.latestSnapshot().error());

        // Audio delta still plays on healthy response
        h.listener.onAudioDelta("resp_healthy", "item_a", 0, audiblePcm16(960));
        assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot().turnState());
        assertTrue(h.sink.writtenBytes.get() > 0);
    }

    @Test
    public void serverVadNoAutoReplySkipsCommitAndCallsCreateResponseWhenServerCommitted() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.AMBIENT_SILENT_OBSERVE);
        h.open(RealtimeSessionMode.AMBIENT_COMPANION);

        h.runner.handleSignal(new SessionSignal.ActivityStart("btn", "tok_2", true));
        assertEquals(1, h.channel.clearAudioCalls.get());

        h.listener.onInputCommitted("item_srv");
        h.runner.handleSignal(new SessionSignal.ActivityEnd("btn", "tok_2", null, false));
        assertEquals(0, h.channel.commitAudioCalls.get());
        assertEquals(1, h.channel.createResponseCalls.get());
        assertEquals(AgentTurnState.THINKING, h.latestSnapshot().turnState());
    }

    @Test
    public void nativeFullDuplexPauseResumeRecoversAudioAndAmbientDoesNotBlackhole() {
        Harness h = new Harness(false, true, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        h.open(RealtimeSessionMode.AMBIENT_COMPANION);

        // 1. Pause -> Resume must clear CANCELLED_BY_PAUSE so downstream live audio is NOT dropped
        h.runner.handleSignal(new SessionSignal.SetPaused(true));
        assertEquals(SessionPhase.PAUSED, h.latestSnapshot().sessionPhase());

        h.runner.handleSignal(new SessionSignal.SetPaused(false));
        assertEquals(SessionPhase.RUNNING, h.latestSnapshot().sessionPhase());

        h.listener.onAudioDelta(null, "live_1", 0, audiblePcm16(960));
        assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot().turnState());
        assertTrue("Resumed native full-duplex session must render downstream audio", h.sink.writtenBytes.get() > 0);

        // 2. SendContent on !supportsManualTurnControl must NOT call createResponse(null)
        h.runner.handleSignal(new SessionSignal.SendContent("ui", "hello live"));
        assertEquals(0, h.channel.createResponseCalls.get());

        // 3. Post-interrupt transcript must recover once LIVE_INTERRUPT_SUPPRESS_WINDOW_MS expires
        h.runner.handleSignal(new SessionSignal.Interrupt());
        clockMs.addAndGet(ActiveResponseLedger.LIVE_INTERRUPT_SUPPRESS_WINDOW_MS + 100L);
        h.listener.onAssistantTranscriptDelta(null, "Recovered transcript");
        assertEquals("Recovered transcript", h.latestSnapshot().liveAssistantText());
    }

    @Test
    public void nativeFullDuplexAmbientSuppressionIsBoundedNotPermanent() {
        Harness h = new Harness(false, true, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        // Disable proactivity initially so first ambient audio is suppressed
        h.proactivityEngine.setPolicy(new ProactivityPolicy(false, 0L, 10, 10, false, 23, 7));
        h.open(RealtimeSessionMode.AMBIENT_COMPANION);

        h.listener.onAudioDelta(null, "amb_1", 0, audiblePcm16(960));
        assertEquals(0, h.sink.writtenBytes.get());

        // Re-enable proactivity and advance clock past bounded LIVE_AMBIENT_SUPPRESS_WINDOW_MS
        h.proactivityEngine.setPolicy(ProactivityPolicy.BALANCED);
        clockMs.addAndGet(ActiveResponseLedger.LIVE_AMBIENT_SUPPRESS_WINDOW_MS + 100L);

        h.listener.onAudioDelta(null, "amb_2", 0, audiblePcm16(960));
        assertTrue("Ambient audio must recover after bounded suppression window expires",
                h.sink.writtenBytes.get() > 0);
    }

    @Test
    public void delegationSuspendsWatchdogsAndExposesDelegatedHitlApprovalOnSnapshot() throws Exception {
        AtomicReference<RealtimeDelegationPort.ProgressSink> sinkRef = new AtomicReference<>();
        RealtimeDelegationPort fakeDelegation = (request, progressSink) -> {
            sinkRef.set(progressSink);
            return () -> {
            };
        };
        Harness h = new Harness(false, true, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, fakeDelegation);
        h.runner.setWatchdogTimeoutsForTest(40L, 40L, 200L);
        h.runner.setDrainFallbackTimeoutMsForTest(50L);
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // Trigger delegation
        h.listener.onDelegationCreated("del_1", "action", "client", "{\"q\":\"turn on light\"}");
        assertNotNull(sinkRef.get());
        assertEquals(TurnActivityStage.DELEGATING, h.latestSnapshot().activity().stage());

        // Wait longer than watchdog timeout (40ms): delegation watchdog suspension keeps stage DELEGATING
        Thread.sleep(100L);
        assertEquals(TurnActivityStage.DELEGATING, h.latestSnapshot().activity().stage());

        // Delegation requests HITL approval from ephemeral session -> snapshot exposes pendingApproval & AWAITING_APPROVAL
        PendingApproval delegatedApproval = new PendingApproval(
                "appr_del_1",
                "run_del_1",
                "live_del_ephemeral",
                "agent.rt",
                "call_1",
                "toggle_device",
                "{\"on\":true}",
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                clockMs.get());
        sinkRef.get().onApprovalPrompt("del_1", delegatedApproval);
        assertEquals(delegatedApproval, h.latestSnapshot().pendingApproval());
        assertEquals(TurnActivityStage.AWAITING_APPROVAL, h.latestSnapshot().activity().stage());

        // Resolving ticket clears delegated approval from snapshot immediately
        h.runner.onApprovalResolved("appr_del_1");
        assertNull(h.latestSnapshot().pendingApproval());

        // Delegation completes -> sends commentary
        sinkRef.get().onCompleted("del_1", "Light is now on.");
        assertTrue(h.channel.commentaries.contains("Light is now on."));
    }

    @Test
    public void transportErrorWhilePausedSleepsTransportWithoutFailingSession() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        h.runner.handleSignal(new SessionSignal.SetPaused(true));
        h.listener.onError(AgentError.of(AgentError.Kind.TRANSPORT_DROPPED, "socket closed"));

        assertEquals(SessionPhase.PAUSED, h.latestSnapshot().sessionPhase());
        assertEquals(TransportState.DISCONNECTED, h.latestSnapshot().transportState());
        assertEquals(0, h.sessionFailedCount.get());
    }

    @Test
    public void perceivedImageInjectsSilentPrimerOnlyWhenChannelRequiresIt() {
        MediaInputSource stubCam = new MediaInputSource() {
            @NonNull
            @Override
            public MediaSourceDescriptor descriptor() {
                return new MediaSourceDescriptor("cam", MediaModality.IMAGE, true, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(
                    @NonNull Consumer<MediaFrame> onFrame,
                    @NonNull Consumer<AgentError> onError) {
                return () -> {
                };
            }
        };

        // OpenAI GA (requiresAudioPrimerBeforeImage == false) -> zero silent primer audio sent
        Harness openai = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        openai.open(RealtimeSessionMode.INTERACTIVE_CALL);
        openai.runner.handleSignal(new SessionSignal.AttachMediaSource(stubCam));
        openai.mediaPerception.emit(new PerceivedMediaFrame(
                "cam", MediaModality.IMAGE, "image/jpeg", new byte[]{1, 2, 3, 4}, clockMs.get(), null, Map.of()));
        assertEquals(0, openai.channel.audioChunksSent.get());
        assertEquals(1, openai.channel.imagesSent.get());

        // Qwen (requiresAudioPrimerBeforeImage == true) -> 1 silent primer audio chunk before image
        Harness qwen = new Harness(true, false, true,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        qwen.open(RealtimeSessionMode.INTERACTIVE_CALL);
        qwen.runner.handleSignal(new SessionSignal.AttachMediaSource(stubCam));
        qwen.mediaPerception.emit(new PerceivedMediaFrame(
                "cam", MediaModality.IMAGE, "image/jpeg", new byte[]{1, 2, 3, 4}, clockMs.get(), null, Map.of()));
        assertEquals(1, qwen.channel.audioChunksSent.get());
        assertEquals(1, qwen.channel.imagesSent.get());
    }

    @Test
    public void drainControllerFallbackGenerationAndSuspendPreventStaleClose() throws Exception {
        RealtimeDrainController controller = new RealtimeDrainController(Runnable::run, timer);
        controller.setFallbackTimeoutMsForTest(50L);
        AtomicInteger closeCount = new AtomicInteger(0);

        controller.arm(1L, () -> true, closeCount::incrementAndGet);
        controller.suspendFallback();
        Thread.sleep(100L);
        assertEquals("Suspended fallback must not close session", 0, closeCount.get());

        // Reset before resume -> stale fallback must never fire
        controller.reset();
        controller.resumeFallback();
        Thread.sleep(100L);
        assertEquals(0, closeCount.get());

        // Re-arm and re-arm again quickly: first timer generation is invalidated, only 1 close fires
        controller.arm(2L, () -> true, closeCount::incrementAndGet);
        controller.arm(2L, () -> true, closeCount::incrementAndGet);
        Thread.sleep(120L);
        assertEquals(1, closeCount.get());
    }

    @Test
    public void closeAndFailCleanUpSessionPoliciesContextSkillAndReportFault() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN);
        String sid = h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        h.listener.onError(AgentError.of(AgentError.Kind.AUTH_INVALID, "invalid key"));
        assertEquals(1, h.sessionFailedCount.get());
        assertTrue(h.toolPort.clearedPolicySessions.contains(sid));
        assertTrue(h.contextPort.clearedSessions.contains(sid));
        assertTrue(h.skillPort.clearedSessions.contains(sid));
        assertEquals(1, h.publishedFaultEvents.size());
    }

    @Test
    public void implicitVisualContextNeverCreatesUserImageMessage() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.AMBIENT_SILENT_OBSERVE, null);
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // 1. 后台持续环境视觉帧（AMBIENT_STREAM）：仅静默送云端，绝不写入会话消息
        MediaInputSource fakeCam = new MediaInputSource() {
            @NonNull
            @Override
            public MediaSourceDescriptor descriptor() {
                return new MediaSourceDescriptor("cam:image", MediaModality.IMAGE, true, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(
                    @NonNull Consumer<MediaFrame> onFrame,
                    @NonNull Consumer<AgentError> onError) {
                return () -> {
                };
            }
        };
        h.runner.handleSignal(new SessionSignal.AttachMediaSource(fakeCam));
        byte[] ambientJpeg = new byte[]{1, 2, 3, 4};
        h.mediaPerception.emit(new PerceivedMediaFrame(
                "cam:image", MediaModality.IMAGE, "image/jpeg",
                ambientJpeg, clockMs.get() - 500L, null, Map.of()));
        assertEquals(1, h.channel.imagesSent.get());
        assertTrue(h.latestSnapshot().messages().isEmpty());

        // 2. 普通即时语音消息附带新鲜画面（TURN_VISUAL_CONTEXT）：静默送云端辅助推理，绝不生成 USER 图片消息
        byte[] instantJpeg = new byte[]{9, 8, 7, 6, 5};
        h.mediaPerception.latestImage = new PerceivedMediaFrame(
                "cam:image", MediaModality.IMAGE, "image/jpeg",
                instantJpeg, clockMs.get() - 200L, null, Map.of());

        h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok-img-1", true));
        h.listener.onInputCommitted("item_u_1");
        h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok-img-1", null, false));
        assertEquals(2, h.channel.imagesSent.get());
        assertTrue("隐式即时对话绝不得伪造用户图片消息", h.latestSnapshot().messages().isEmpty());

        h.listener.onUserTranscriptDone("今天天气怎么样", "item_u_1");
        List<AgentMessage> afterTranscript = h.latestSnapshot().messages();
        assertEquals(1, afterTranscript.size());
        assertEquals(AgentMessage.Role.USER, afterTranscript.get(0).role());
        assertEquals("今天天气怎么样", afterTranscript.get(0).plainText());
        assertFalse(afterTranscript.get(0).parts().stream().anyMatch(p -> p instanceof ContentPart.Image));
        h.runner.close();
    }

    @Test
    public void toolTraceEvolvesInPlaceAcrossBusEventsAndCompletesWithAttachments() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        ToolSpec photoSpec = new ToolSpec(
                "ep__cam__take_photo",
                "Take a photo",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                10_000L,
                Set.of(),
                "拍摄照片",
                null,
                true);
        h.toolPort.visibleSpecs = List.of(photoSpec);
        h.toolPort.deferExecution = true;
        String sid = h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // 1. 工具调用开始 -> 成对创建 ASSISTANT(ToolInvocation) + TOOL(PREPARING) 轨迹
        h.listener.onToolCall("call_trace_1", "take_photo", "{\"flash\":false}");
        List<AgentMessage> runningMsgs = h.latestSnapshot().messages();
        assertEquals(2, runningMsgs.size());
        assertEquals(AgentMessage.Role.ASSISTANT, runningMsgs.get(0).role());
        assertEquals(AgentMessage.FinishReason.TOOL_CALLS, runningMsgs.get(0).finishReason());
        ContentPart.ToolInvocation pairedInvocation = (ContentPart.ToolInvocation) runningMsgs.get(0).parts().get(0);
        assertEquals("call_trace_1", pairedInvocation.callId());
        assertEquals("ep__cam__take_photo", pairedInvocation.toolName());

        String msgId = runningMsgs.get(1).id();
        assertEquals(AgentMessage.Role.TOOL, runningMsgs.get(1).role());
        ContentPart.ToolTrace runningTrace = (ContentPart.ToolTrace) runningMsgs.get(1).parts().get(0);
        assertEquals("call_trace_1", runningTrace.callId());
        assertEquals("拍摄照片", runningTrace.displayName());
        assertEquals(ToolCategory.MEDIA_PERCEPTION, runningTrace.category());
        assertEquals(ToolTraceStatus.PREPARING, runningTrace.status());

        // 2. 总线推送 AWAITING_HUMAN 与 RETRY_BACKOFF -> 原地收敛到对外 8 态并复用同一消息 ID
        h.bus.publish(new EventEnvelope<>(
                "ev1", "tr1", TopicId.TOOL, sid, "agent.rt", clockMs.get(),
                new ToolExecutionEvent("call_trace_1", "ep__cam__take_photo",
                        ToolInvocationState.AWAITING_HUMAN, "ticket-42", null, null, 20L, 0)));
        ContentPart.ToolTrace approvalTrace = (ContentPart.ToolTrace) h.latestSnapshot().messages().get(1).parts().get(0);
        assertEquals(msgId, h.latestSnapshot().messages().get(1).id());
        assertEquals(ToolTraceStatus.AWAITING_APPROVAL, approvalTrace.status());

        h.bus.publish(new EventEnvelope<>(
                "ev2", "tr1", TopicId.TOOL, sid, "agent.rt", clockMs.get(),
                new ToolExecutionEvent("call_trace_1", "ep__cam__take_photo",
                        ToolInvocationState.RETRY_BACKOFF, null, null, null, 55L, 1)));
        ContentPart.ToolTrace retryTrace = (ContentPart.ToolTrace) h.latestSnapshot().messages().get(1).parts().get(0);
        assertEquals(ToolTraceStatus.RETRYING, retryTrace.status());
        assertEquals(1, retryTrace.metrics().retryCount());

        // 3. 工具完成并返回照片 -> 仍为同一消息 ID，终态 COMPLETED + 照片附件，且无任何悬空 tool_call_id
        byte[] toolJpeg = new byte[]{42, 43, 44, 45};
        h.toolPort.completeDeferred(new ToolCallOutput(
                "call_trace_1",
                "ep__cam__take_photo",
                ToolInvocationState.SUCCEEDED,
                new ToolOutcome.Respond(
                        "{\"ok\":true,\"resolution\":\"640x480\"}",
                        List.of(new ContentPart.Image(toolJpeg, "image/jpeg", 1_000L))),
                "{\"ok\":true,\"resolution\":\"640x480\"}",
                null,
                180L,
                1));

        List<AgentMessage> finalMsgs = h.latestSnapshot().messages();
        assertEquals(2, finalMsgs.size());
        assertEquals(msgId, finalMsgs.get(1).id());
        ContentPart.ToolTrace doneTrace = (ContentPart.ToolTrace) finalMsgs.get(1).parts().get(0);
        assertEquals(ToolTraceStatus.COMPLETED, doneTrace.status());
        assertEquals(180L, doneTrace.metrics().durationMs());
        assertEquals("resolution=640x480", doneTrace.payload().summary());
        assertTrue(finalMsgs.get(1).parts().stream().anyMatch(p -> p instanceof ContentPart.Image));
        assertTrue("Paired ASSISTANT(ToolInvocation) + TOOL must have zero dangling tool_call_ids",
                ReasoningLoop.findDanglingToolCallIds(finalMsgs).isEmpty());

        // 4. Silence 工具必须同时移除可见占位轨迹及其配对 ASSISTANT(ToolInvocation)
        h.toolPort.deferExecution = false;
        h.toolPort.nextOutcome = new ToolOutcome.Silence("{\"silent\":true}");
        h.listener.onToolCall("call_silent_1", "stay_silent", "{}");
        assertEquals(2, h.latestSnapshot().messages().size());
        assertTrue(ReasoningLoop.findDanglingToolCallIds(h.latestSnapshot().messages()).isEmpty());
        h.runner.close();
    }

    @Test
    public void fastToolFailureBeforeResponseDoneCoalescesContinuationWithoutPrematureDrainClose() throws Exception {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT, null);
        ToolSpec camSpec = new ToolSpec(
                "ep__cam__take_photo",
                "Capture photo",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                10_000L,
                Set.of(),
                "拍摄照片",
                null,
                false);
        h.toolPort.visibleSpecs = List.of(camSpec);
        h.toolPort.deferExecution = false;
        h.toolPort.nextOutcome = new ToolOutcome.Failure(ToolError.precondition(
                "CAMERA_COVERED",
                "Camera lens is covered",
                "Politely ask the user to uncover the camera lens."));
        h.toolPort.nextOutputJson = "{\"ok\":false,\"error\":{\"code\":\"CAMERA_COVERED\","
                + "\"category\":\"PRECONDITION\",\"retryable\":false,"
                + "\"message\":\"Camera lens is covered\","
                + "\"recoveryGuidance\":\"Politely ask the user to uncover the camera lens.\"}}";

        h.open(RealtimeSessionMode.SINGLE_TURN_QA);
        h.runner.handleSignal(new SessionSignal.ActivityStart("btn", "tok_fast_fail", true));
        h.listener.onInputCommitted("item_ff");
        h.runner.handleSignal(new SessionSignal.ActivityEnd("btn", "tok_fast_fail", null, true));
        assertEquals(1, h.channel.createResponseCalls.get());

        // Response #1 starts and emits tool call that FAILS INSTANTLY BEFORE Response #1's response.done
        h.listener.onResponseCreated("resp_1");
        h.listener.onToolCall("call_covered", "take_photo", "{}");

        // Verbatim canonical failure JSON (including recoveryGuidance) sent; createResponse NOT sent yet while resp_1 open
        assertEquals(1, h.channel.toolOutputsSent.size());
        assertTrue(h.channel.toolOutputsSent.get(0).contains("CAMERA_COVERED"));
        assertTrue(h.channel.toolOutputsSent.get(0).contains("recoveryGuidance"));
        assertEquals("Must wait for Response #1 response.done before firing coalesced createResponse",
                1, h.channel.createResponseCalls.get());

        // Response #1 response.done arrives -> MUST NOT close SINGLE_TURN_QA; MUST fire single coalesced createResponse(null)!
        h.listener.onResponseDone(AgentUsage.EMPTY);
        assertTrue("Single-turn session must stay alive for Response #2 after fast tool failure", h.runner.isRunning());
        assertEquals(AgentTurnState.THINKING, h.latestSnapshot().turnState());
        assertEquals("Response #1 done must trigger coalesced continuation createResponse",
                2, h.channel.createResponseCalls.get());

        // Response #2 delivers verbal explanation and completes -> session closes cleanly after drain poll
        h.listener.onResponseCreated("resp_2");
        h.listener.onAudioDelta("resp_2", "item_2", 0, audiblePcm16(960));
        h.listener.onResponseDone(AgentUsage.EMPTY);
        Thread.sleep(350L);
        assertFalse("Single-turn session should close after Response #2 finishes", h.runner.isRunning());
    }

    @Test
    public void realtimeContextBuilderForwardsUserCustomInstructionsForVoiceTextParity() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        h.userCustomInstructions = "Always answer concisely in Mandarin.";
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        assertNotNull(h.contextPort.lastAssemblyRequest);
        assertEquals("Always answer concisely in Mandarin.", h.contextPort.lastAssemblyRequest.userCustomInstructions());
        h.runner.close();
    }

    @Test
    public void userInterruptDuringInFlightToolEmitsCancelledOutputAndLeavesZeroDanglingCalls() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        ToolSpec slowSpec = new ToolSpec(
                "ep__node__slow_op",
                "Slow operation",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_CONTROL,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                10_000L,
                Set.of());
        h.toolPort.visibleSpecs = List.of(slowSpec);
        h.toolPort.deferExecution = true;
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        h.listener.onResponseCreated("resp_in_flight");
        h.listener.onToolCall("call_cancel_1", "slow_op", "{}");

        // Transient ambient speech_started while tool in flight must NOT wipe pending tool turn
        h.listener.onSpeechStarted();
        assertEquals(0, h.channel.toolOutputsSent.size());

        // Explicit user interrupt emits synthetic CANCELLED_BY_USER output and leaves zero dangling callIds
        h.runner.handleSignal(new SessionSignal.Interrupt());
        assertEquals(1, h.channel.toolOutputsSent.size());
        assertTrue(h.channel.toolOutputsSent.get(0).contains("CANCELLED_BY_USER"));
        assertTrue(ReasoningLoop.findDanglingToolCallIds(h.latestSnapshot().messages()).isEmpty());
        h.runner.close();
    }

    @Test
    public void silenceDispositionResetsAfterResponseDoneAndMixedBatchPreservesResponseFence() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        ToolSpec silentSpec = new ToolSpec(
                "stay_silent",
                "Stay silent",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.REFLEX_INLINE,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
        ToolSpec actionSpec = new ToolSpec(
                "query_status",
                "Query status",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
        h.toolPort.visibleSpecs = List.of(silentSpec, actionSpec);
        h.toolPort.deferExecution = true;
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // Part A: single tool returns Silence while Response #1 is open -> response.done must clear SILENCED_BY_TOOL
        h.listener.onResponseCreated("resp_s1");
        h.listener.onToolCall("call_s1", "stay_silent", "{}");
        h.toolPort.completeDeferredFor("call_s1", new ToolCallOutput(
                "call_s1", "stay_silent", ToolInvocationState.SUCCEEDED,
                new ToolOutcome.Silence("{\"silent\":true}"), "{\"silent\":true}", null, 5L, 0));
        // Trailing audio for silenced response is dropped
        h.listener.onAudioDelta("resp_s1", "item_drop", 0, audiblePcm16(640));
        assertEquals(0, h.sink.writtenBytes.get());
        // Consuming response.done clears SILENCED_BY_TOOL back to NONE (even before a new response.created arrives)
        h.listener.onResponseDone(AgentUsage.EMPTY);
        assertEquals(AgentTurnState.IDLE, h.latestSnapshot().turnState());
        h.listener.onAssistantTranscriptDelta(null, "Next turn unlocked");
        assertEquals("SILENCED_BY_TOOL must be reset to NONE after response.done",
                "Next turn unlocked", h.latestSnapshot().liveAssistantText());

        // Subsequent turn plays normally without stuck SILENCED_BY_TOOL suppression
        h.listener.onResponseCreated("resp_next");
        h.listener.onAudioDelta("resp_next", "item_ok", 0, audiblePcm16(640));
        assertTrue("Subsequent turn audio must not be blocked by stale SILENCED_BY_TOOL",
                h.sink.writtenBytes.get() > 0);
        h.listener.onResponseDone(AgentUsage.EMPTY);

        // Direct ledger contract check for clearAfterResponseDone across silenced/suppressed/cancelled dispositions
        ActiveResponseLedger ledger = new ActiveResponseLedger();
        for (ActiveResponseLedger.ResponseDisposition d : List.of(
                ActiveResponseLedger.ResponseDisposition.SILENCED_BY_TOOL,
                ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT,
                ActiveResponseLedger.ResponseDisposition.CANCELLED_BY_USER,
                ActiveResponseLedger.ResponseDisposition.EXPIRED_WATCHDOG)) {
            ledger.beginActive(1L, "r_" + d.name());
            ledger.markDisposed(d);
            assertTrue(ledger.isSuppressedOrSilenced());
            ledger.clearAfterResponseDone();
            assertEquals(ActiveResponseLedger.ResponseDisposition.NONE, ledger.disposition());
            assertFalse(ledger.isSuppressedOrSilenced());
        }

        // Part B: mixed batch {Silence, Respond} — Tool 1 returns Silence while Tool 2 is still in-flight
        int createBeforeMixed = h.channel.createResponseCalls.get();
        h.listener.onResponseCreated("resp_mix");
        h.listener.onToolCall("call_mix_1", "stay_silent", "{}");
        h.listener.onToolCall("call_mix_2", "query_status", "{}");
        h.toolPort.completeDeferredFor("call_mix_1", new ToolCallOutput(
                "call_mix_1", "stay_silent", ToolInvocationState.SUCCEEDED,
                new ToolOutcome.Silence("{\"silent\":true}"), "{\"silent\":true}", null, 5L, 0));
        // Tool 2 still running: turn must remain THINKING and Response #1 fence must remain intact
        assertEquals(AgentTurnState.THINKING, h.latestSnapshot().turnState());
        h.toolPort.completeDeferredFor("call_mix_2", new ToolCallOutput(
                "call_mix_2", "query_status", ToolInvocationState.SUCCEEDED,
                ToolOutcome.Respond.json("{\"battery\":85}"), "{\"battery\":85}", null, 10L, 0));
        // Still waiting for resp_mix response.done before firing coalesced createResponse
        assertEquals(createBeforeMixed, h.channel.createResponseCalls.get());
        h.listener.onResponseDone(AgentUsage.EMPTY);
        assertEquals("Mixed batch with Respond tool must fire coalesced createResponse after response.done",
                createBeforeMixed + 1, h.channel.createResponseCalls.get());
        h.runner.close();
    }

    @Test
    public void setTurnPolicyNoOpGuardSkipsDuplicateSessionUpdate() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // Initial turnPolicy is BARGE_IN: sending BARGE_IN again must be an idempotent no-op
        h.runner.handleSignal(new SessionSignal.SetTurnPolicy(AgentTurnPolicy.BARGE_IN));
        assertEquals(0, h.channel.updateSessionCalls.get());

        // Changing to TURN_BY_TURN issues exactly 1 updateSession
        h.runner.handleSignal(new SessionSignal.SetTurnPolicy(AgentTurnPolicy.TURN_BY_TURN));
        assertEquals(1, h.channel.updateSessionCalls.get());

        // Repeating TURN_BY_TURN is again a no-op
        h.runner.handleSignal(new SessionSignal.SetTurnPolicy(AgentTurnPolicy.TURN_BY_TURN));
        assertEquals(1, h.channel.updateSessionCalls.get());
        h.runner.close();
    }

    @Test
    public void handoffReconnectingDefersFollowupCreateResponseUntilNewChannelOpens() {
        Harness h = new Harness(true, false, false,
                RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN, null);
        h.deferNextOpen = false;
        h.open(RealtimeSessionMode.INTERACTIVE_CALL);

        // Configure handoff callback to hotSwapPlugin with a different modelOverride forcing reconnect
        ModelRef targetModel = new ModelRef("openai", "gpt-realtime-next");
        h.onHandoffCallback = (sid, target) -> {
            h.deferNextOpen = true;
            boolean kept = h.runner.hotSwapPlugin(
                    h.plugin, new HandoffOptions(true, targetModel, null, null));
            assertFalse("Model override hotSwapPlugin must report reconnect (keptLiveChannel=false)", kept);
        };

        ToolSpec handoffSpec = new ToolSpec(
                "handoff_specialist",
                "Handoff to specialist",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.REFLEX_INLINE,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
        h.toolPort.visibleSpecs = List.of(handoffSpec);
        h.toolPort.deferExecution = false;
        h.toolPort.nextOutcome = new ToolOutcome.Handoff("agent.rt", "Switching specialist", Map.of());
        h.toolPort.nextOutputJson = "{\"handoff\":true}";

        h.listener.onResponseCreated("resp_ho");
        int opensBefore = h.openCalls.get();
        int createsBefore = h.channel.createResponseCalls.get();

        h.listener.onToolCall("call_ho", "handoff_specialist", "{}");
        assertEquals("Handoff must have initiated transport reconnect", opensBefore + 1, h.openCalls.get());
        assertEquals("Must NOT fire createResponse against old/closing channel while reconnecting",
                createsBefore, h.channel.createResponseCalls.get());

        // Once new channel opens, deferred followup createResponse(null) fires on the new channel
        h.listener.onOpened(24_000, 24_000, false);
        assertEquals("Deferred followup createResponse must fire once new transport opens",
                createsBefore + 1, h.channel.createResponseCalls.get());
        h.runner.close();
    }

    @Test
    public void compactReplaySummaryIncludesToolTraceSummariesAndBridgeClearsMeta() {
        ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                "call_r1",
                "ep__dev__get_battery",
                "查询电量",
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"level\":88}", "当前电量 88%"),
                null,
                new ContentPart.ToolTrace.Metrics(1_000L, 45L, 0));
        AgentMessage userMsg = new AgentMessage(
                "m1", AgentMessage.Role.USER, List.of(new ContentPart.Text("电量还有多少")),
                AgentMessage.Status.COMPLETE, "agent.rt", null, AgentUsage.EMPTY, null, null, 1_000L, 1_000L);
        AgentMessage toolMsg = new AgentMessage(
                "m2", AgentMessage.Role.TOOL, List.of(trace),
                AgentMessage.Status.COMPLETE, "agent.rt", null, AgentUsage.EMPTY, null, null, 1_050L, 1_050L);
        AgentMessage assistantMsg = new AgentMessage(
                "m3", AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text("还有 88%。")),
                AgentMessage.Status.COMPLETE, "agent.rt", null, AgentUsage.EMPTY, null, null, 1_100L, 1_100L);

        String summary = RealtimeContextBuilder.buildCompactReplaySummary(List.of(userMsg, toolMsg, assistantMsg));
        assertTrue(summary.contains("User: 电量还有多少"));
        assertTrue(summary.contains("[Tool 查询电量: 当前电量 88%]"));
        assertTrue(summary.contains("Assistant: 还有 88%。"));

        // RealtimeToolBridge: unmatched tool defaults to HOST_ENDPOINT and clear() wipes activeTraceMeta
        RealtimeToolBridge bridge = new RealtimeToolBridge();
        var started = bridge.onToolStarted("call_u1", "unknown_tool", null, 1_000L);
        assertEquals(ToolOrigin.HOST_ENDPOINT, started.origin());
        bridge.putTraceMeta("call_u1", new RealtimeToolBridge.ToolTraceMeta(
                "unknown_tool", ToolCategory.EXTERNAL_SERVICE, ToolOrigin.HOST_ENDPOINT, "{}", 1_000L));
        assertEquals(1, bridge.activeTraceMetaCount());
        bridge.clear();
        assertEquals(0, bridge.activeTraceMetaCount());
    }

    private static byte[] audiblePcm16(int bytes) {
        byte[] pcm = new byte[bytes];
        for (int i = 0; i + 1 < bytes; i += 2) {
            short val = (short) ((i % 4 == 0) ? 2000 : -2000);
            pcm[i] = (byte) (val & 0xFF);
            pcm[i + 1] = (byte) ((val >> 8) & 0xFF);
        }
        return pcm;
    }

    private final class Harness {
        final FakeChannel channel;
        final FakeAudioSink sink = new FakeAudioSink();
        final FakeMediaPerception mediaPerception = new FakeMediaPerception();
        final FakeToolPort toolPort = new FakeToolPort();
        final FakeContextPort contextPort = new FakeContextPort();
        final FakeSkillPort skillPort = new FakeSkillPort();
        final ProactivityEngine proactivityEngine = new ProactivityEngine(clockMs::get);
        final List<AgentFaultEvent> publishedFaultEvents = new CopyOnWriteArrayList<>();
        final List<Consumer<EventEnvelope<?>>> toolBusSubscribers = new CopyOnWriteArrayList<>();
        final AgentEventBus bus;
        final AtomicInteger sessionFailedCount = new AtomicInteger(0);
        final AtomicInteger openCalls = new AtomicInteger(0);
        final AtomicReference<AgentSessionSnapshot> latestSnapshotRef = new AtomicReference<>();
        final RealtimeRunner runner;
        final AgentPlugin plugin;
        @Nullable
        volatile String userCustomInstructions;
        volatile boolean deferNextOpen;
        @Nullable
        volatile java.util.function.BiConsumer<String, String> onHandoffCallback;
        ModelGatewayPort.RealtimeListener listener;

        Harness(
                boolean manualTurn,
                boolean nativeFullDuplex,
                boolean requiresPrimer,
                RealtimeBehaviorHook.TurnDetectionPreference tdPref) {
            this(manualTurn, nativeFullDuplex, requiresPrimer, tdPref, null);
        }

        Harness(
                boolean manualTurn,
                boolean nativeFullDuplex,
                boolean requiresPrimer,
                RealtimeBehaviorHook.TurnDetectionPreference tdPref,
                @Nullable RealtimeDelegationPort delegationPort) {
            this.channel = new FakeChannel(manualTurn, nativeFullDuplex, requiresPrimer);
            ModelDescriptor desc = new ModelDescriptor(
                    new ModelRef("openai", nativeFullDuplex ? "gpt-live-1.2" : "gpt-realtime"),
                    "Test Realtime",
                    nativeFullDuplex ? "gpt-live-1.2" : "gpt-realtime",
                    ModelTransportKind.WEBSOCKET_REALTIME,
                    ModelTier.BALANCED,
                    Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE, ModelCapability.CLIENT_DELEGATION),
                    32_000,
                    2_048,
                    true);
            ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(desc, "https://api.example.com", "sk-test", "openai", "alloy");
            ModelRoutingPort router = new ModelRoutingPort() {
                @NonNull
                @Override
                public ModelResolution resolve(@NonNull String agentId, @NonNull ModelRequirement req, @Nullable ModelRef override) {
                    return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
                }

                @NonNull
                @Override
                public ModelResolution resolveForRole(@NonNull ModelRole role, @NonNull ModelRequirement req) {
                    return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
                }

                @NonNull
                @Override
                public ModelResolution resolveForRole(
                        @NonNull String agentId,
                        @NonNull ModelRole role,
                        @NonNull ModelRequirement req,
                        @Nullable ModelRef override) {
                    return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
                }

                @NonNull
                @Override
                public List<ResolvedModelEndpoint> resolveCandidates(
                        @NonNull String agentId,
                        @NonNull ModelRole role,
                        @NonNull ModelRequirement req,
                        @Nullable ModelRef override) {
                    return List.of(endpoint);
                }

                @NonNull
                @Override
                public List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement req) {
                    return List.of(endpoint);
                }

                @NonNull
                @Override
                public List<ModelCandidate> compatibleModelsFor(@NonNull String agentId, @NonNull ModelRequirement req) {
                    return List.of();
                }

                @Override
                public void recordSuccess(@NonNull ModelRef ref) {
                }

                @Override
                public void recordFailure(@NonNull ModelRef ref) {
                }

                @Override
                public void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs) {
                }
            };
            ModelGatewayPort gateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(@NonNull ResolvedModelEndpoint ep, @NonNull ChatRequest req, @NonNull ChatListener l) {
                    return () -> {
                    };
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint ep,
                        @NonNull RealtimeOpenRequest req,
                        @NonNull RealtimeListener l) {
                    openCalls.incrementAndGet();
                    Harness.this.listener = l;
                    if (!deferNextOpen) {
                        l.onOpened(24_000, 24_000, nativeFullDuplex);
                    }
                    return channel;
                }
            };
            this.bus = new AgentEventBus() {
                @Override
                public <T> void publish(@NonNull EventEnvelope<T> envelope) {
                    if (envelope.payload() instanceof AgentFaultEvent fault) {
                        publishedFaultEvents.add(fault);
                    }
                    if (envelope.topic() == TopicId.TOOL) {
                        for (Consumer<EventEnvelope<?>> sub : toolBusSubscribers) {
                            sub.accept(envelope);
                        }
                    }
                }

                @NonNull
                @Override
                public AgentSubscription subscribe(@NonNull TopicId topic, @NonNull Consumer<EventEnvelope<?>> l) {
                    if (topic == TopicId.TOOL) {
                        toolBusSubscribers.add(l);
                        return () -> toolBusSubscribers.remove(l);
                    }
                    return () -> {
                    };
                }
            };
            ResourceRegistry resourceRegistry = new ResourceRegistry() {
                @NonNull
                @Override
                public AgentSubscription register(@NonNull ResourceProvider provider) {
                    return () -> {
                    };
                }

                @NonNull
                @Override
                public List<ResourceDescriptor> listAll() {
                    return List.of();
                }

                @Override
                public void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback) {
                    callback.onError("not_found");
                }
            };
            KeepAlivePort keepAlive = new KeepAlivePort() {
                @Override
                public void acquire(@NonNull String sessionId, @NonNull String title, boolean mic) {
                }

                @Override
                public void update(@NonNull String sessionId, @NonNull String title) {
                }

                @Override
                public void release(@NonNull String sessionId) {
                }
            };
            this.runner = new RealtimeRunner(
                    router,
                    gateway,
                    toolPort,
                    resourceRegistry,
                    mediaPerception,
                    contextPort,
                    skillPort,
                    new GuardrailChain(),
                    null,
                    delegationPort,
                    new NoOpMemoryService(),
                    keepAlive,
                    HostPersonaOverride.NONE,
                    AmbientPolicySpi.DEFAULT,
                    proactivityEngine,
                    null,
                    null,
                    bus,
                    AgentFaultPort.NO_OP,
                    new AgentTracer(clockMs::get, AgentLogger.SILENT),
                    clockMs::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new RealtimeRunner.Callback() {
                        @Override
                        public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                            latestSnapshotRef.set(snapshot);
                        }

                        @Override
                        public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                        }

                        @Override
                        public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                            java.util.function.BiConsumer<String, String> cb = onHandoffCallback;
                            if (cb != null) {
                                cb.accept(sessionId, target);
                            }
                        }

                        @Override
                        public void onSessionFailed(@NonNull String sessionId, @NonNull AgentError error) {
                            sessionFailedCount.incrementAndGet();
                        }
                    },
                    () -> userCustomInstructions);
            this.plugin = new AgentPlugin() {
                private final AgentSpec spec = new AgentSpec(
                        new AgentDescriptor(
                                "agent.rt", "Realtime Agent", "Test", AgentArchetype.REALTIME_STREAM,
                                ExecutionChannel.AUDIO_REALTIME, 10,
                                Set.of(Modality.AUDIO), Set.of(Modality.AUDIO), Set.of("realtime")),
                        caps -> "You are a test realtime agent.",
                        Map.of(ModelRole.PRIMARY, new ModelRequirement(
                                ModelCapabilitySlot.DEFAULT_REALTIME,
                                Set.of(ModelCapability.AUDIO_BIDI),
                                Set.of(),
                                ModelTier.BALANCED,
                                0)),
                        ToolPolicy.READ_ONLY_SAFE,
                        List.of(),
                        List.of(),
                        MemoryPolicy.DISABLED,
                        List.of());

                private final RealtimeBehaviorHook hook = new RealtimeBehaviorHook() {
                    @NonNull
                    @Override
                    public TurnDetectionPreference turnDetectionPreference(
                            @NonNull RealtimeSessionMode mode,
                            @NonNull AgentTurnPolicy turnPolicy,
                            @NonNull Set<ModelCapability> caps) {
                        return tdPref;
                    }
                };

                @NonNull
                @Override
                public AgentSpec spec() {
                    return spec;
                }

                @NonNull
                @Override
                public RealtimeBehaviorHook realtimeBehavior() {
                    return hook;
                }
            };
        }

        String open(RealtimeSessionMode mode) {
            RealtimeSessionRequest req = new RealtimeSessionRequest(
                    "agent.rt", null, null, List.of(), sink,
                    AudioOutputProfile.VOICE_COMMUNICATION, AgentTurnPolicy.BARGE_IN,
                    null, mode, null, 0);
            return runner.open(plugin, req, List.of());
        }

        AgentSessionSnapshot latestSnapshot() {
            return latestSnapshotRef.get();
        }
    }

    private static final class FakeChannel implements ModelGatewayPort.RealtimeChannel {
        private final boolean manualTurn;
        private final boolean nativeFullDuplex;
        private final boolean requiresPrimer;
        final AtomicInteger clearAudioCalls = new AtomicInteger();
        final AtomicInteger commitAudioCalls = new AtomicInteger();
        final AtomicInteger createResponseCalls = new AtomicInteger();
        final AtomicInteger updateSessionCalls = new AtomicInteger();
        final AtomicInteger audioChunksSent = new AtomicInteger();
        final AtomicInteger imagesSent = new AtomicInteger();
        final List<String> commentaries = new CopyOnWriteArrayList<>();
        final List<String> toolOutputsSent = new CopyOnWriteArrayList<>();

        FakeChannel(boolean manualTurn, boolean nativeFullDuplex, boolean requiresPrimer) {
            this.manualTurn = manualTurn;
            this.nativeFullDuplex = nativeFullDuplex;
            this.requiresPrimer = requiresPrimer;
        }

        @Override
        public boolean supportsManualTurnControl() {
            return manualTurn;
        }

        @Override
        public boolean nativeFullDuplex() {
            return nativeFullDuplex;
        }

        @Override
        public boolean supportsLiveContextInjection() {
            return nativeFullDuplex;
        }

        @Override
        public boolean requiresAudioPrimerBeforeImage() {
            return requiresPrimer;
        }

        @Override
        public void appendCommentary(@NonNull String content, @Nullable String delegationId) {
            commentaries.add(content);
        }

        @Override
        public void sendAudio(@NonNull byte[] pcm16) {
            audioChunksSent.incrementAndGet();
        }

        @Override
        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
            imagesSent.incrementAndGet();
        }

        @Override
        public void sendText(@NonNull String role, @NonNull String text) {
        }

        @Override
        public void commitAudio() {
            commitAudioCalls.incrementAndGet();
        }

        @Override
        public void clearAudio() {
            clearAudioCalls.incrementAndGet();
        }

        @Override
        public void createResponse(@Nullable String instructionsOverride) {
            createResponseCalls.incrementAndGet();
        }

        @Override
        public void cancelResponse() {
        }

        @Override
        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
        }

        @Override
        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
            toolOutputsSent.add(outputJson);
        }

        @Override
        public void updateSession(
                @Nullable RealtimeBehaviorHook.TurnDetectionPreference td,
                @Nullable String instructions,
                @Nullable List<ToolSpec> tools) {
            updateSessionCalls.incrementAndGet();
        }

        @Override
        public void muteInput(boolean muted) {
        }

        @Override
        public void close() {
        }
    }

    private static final class FakeAudioSink implements AudioOutputSink {
        final AtomicInteger writtenBytes = new AtomicInteger();

        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
            writtenBytes.addAndGet(pcm16.length);
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16, @NonNull String itemId, int contentIndex) {
            writtenBytes.addAndGet(pcm16.length);
        }

        @Override
        public void clearBuffer() {
        }

        @Override
        public int playedDurationMs() {
            return 0;
        }

        @Override
        public boolean isPlaying() {
            return false;
        }

        @Override
        public void stop() {
        }
    }

    private static final class FakeMediaPerception implements MediaPerceptionPort {
        private Consumer<PerceivedMediaFrame> sink;
        @Nullable
        PerceivedMediaFrame latestImage;

        void emit(PerceivedMediaFrame frame) {
            if (sink != null) {
                sink.accept(frame);
            }
        }

        @Override
        public void attachSource(@NonNull MediaInputSource source, @NonNull Consumer<PerceivedMediaFrame> frameSink) {
            this.sink = frameSink;
        }

        @Override
        public void detachSource(@NonNull String sourceId) {
        }

        @Override
        public void detachAll() {
        }

        @Override
        public void updateModelCapabilities(@NonNull Set<ModelCapability> capabilities) {
        }

        @Override
        public void onAssistantSpeakingChanged(boolean speaking) {
        }

        @Override
        public void onUserCaptureActiveChanged(boolean capturing) {
        }

        @Override
        public void onLowPowerChanged(boolean lowPower) {
        }

        @Nullable
        @Override
        public PerceivedMediaFrame latest(@NonNull MediaModality modality) {
            return modality == MediaModality.IMAGE ? latestImage : null;
        }

        @NonNull
        @Override
        public MediaPerceptionSnapshot snapshot() {
            return MediaPerceptionSnapshot.EMPTY;
        }

        @NonNull
        @Override
        public List<ResourceDescriptor> listResources() {
            return List.of();
        }

        @Override
        public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
            callback.onResult(List.of());
        }
    }

    private static final class FakeToolPort implements ToolPort {
        final List<String> clearedPolicySessions = new ArrayList<>();
        List<ToolSpec> visibleSpecs = List.of();
        @Nullable
        ToolOutcome nextOutcome;
        @Nullable
        String nextOutputJson;
        boolean deferExecution;
        @Nullable
        Consumer<ToolCallOutput> deferredCallback;
        final Map<String, Consumer<ToolCallOutput>> deferredCallbacksByCallId = new LinkedHashMap<>();

        void completeDeferred(@NonNull ToolCallOutput output) {
            Consumer<ToolCallOutput> cb = deferredCallbacksByCallId.remove(output.callId());
            if (cb == null) {
                cb = deferredCallback;
            }
            deferredCallback = null;
            if (cb != null) {
                cb.accept(output);
            }
        }

        void completeDeferredFor(@NonNull String callId, @NonNull ToolCallOutput output) {
            Consumer<ToolCallOutput> cb = deferredCallbacksByCallId.remove(callId);
            if (cb != null) {
                cb.accept(output);
            }
        }

        @NonNull
        @Override
        public AgentSubscription registerSourceTools(@NonNull String owner, @NonNull ToolOrigin origin, @NonNull List<ToolExecutor> tools) {
            return () -> {
            };
        }

        @Override
        public void detachSourceTools(@NonNull String owner) {
        }

        @NonNull
        @Override
        public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
            return () -> {
            };
        }

        @Nullable
        @Override
        public ToolSourceMapping resolveToolSource(@NonNull String exposedToolName) {
            return null;
        }

        @NonNull
        @Override
        public List<ToolSpec> listVisibleTools(@NonNull ToolPolicy policy, @NonNull List<ToolExecutor> priv, @Nullable Set<ModelCapability> caps) {
            return visibleSpecs;
        }

        @Override
        public void executeBatch(@NonNull List<ToolCallRequest> calls, @NonNull ExecutionContext ctx, @NonNull Consumer<ToolBatchDispatchResult> cb) {
        }

        @Override
        public void executeSingle(@NonNull ToolCallRequest req, @NonNull ExecutionContext ctx, @NonNull Consumer<ToolCallOutput> cb) {
            if (deferExecution) {
                deferredCallback = cb;
                deferredCallbacksByCallId.put(req.callId(), cb);
                return;
            }
            if (nextOutcome != null) {
                ToolInvocationState state = (nextOutcome instanceof ToolOutcome.Failure)
                        ? ToolInvocationState.EXEC_FAILED
                        : ToolInvocationState.SUCCEEDED;
                String outputJson = nextOutputJson != null ? nextOutputJson : "{\"ok\":true}";
                cb.accept(new ToolCallOutput(
                        req.callId(),
                        req.toolName(),
                        state,
                        nextOutcome,
                        outputJson,
                        null,
                        10L,
                        0));
            }
        }

        @Override
        public boolean resolveApproval(@NonNull ApprovalResolution resolution, @Nullable Consumer<ToolCallOutput> onResolved) {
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
            clearedPolicySessions.add(sessionId);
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

    private static final class FakeContextPort implements ContextPort {
        final List<String> clearedSessions = new ArrayList<>();
        @Nullable
        volatile AssemblyRequest lastAssemblyRequest;

        @NonNull
        @Override
        public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
            lastAssemblyRequest = request;
            return new AssembledPrompt(
                    List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true, "system")),
                    request.fullHistory(),
                    new ContextBudgetReport(32_000, 30_976, 50, 50, 100, 0, false, false, false,
                            ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    null);
        }

        @NonNull
        @Override
        public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
            throw new UnsupportedOperationException();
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
            clearedSessions.add(sessionId);
        }
    }

    private static final class FakeSkillPort implements SkillPort {
        final List<String> clearedSessions = new ArrayList<>();

        @NonNull
        @Override
        public List<SkillManifest> listAvailableForAgent(@NonNull String agentId, @NonNull Set<String> availableTools) {
            return List.of();
        }

        @NonNull
        @Override
        public String renderLevel1CatalogPrompt(@NonNull List<SkillManifest> availableSkills) {
            return "";
        }

        @NonNull
        @Override
        public ActivatedSkillPayload activate(@NonNull String sessionId, @NonNull String skillName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean deactivate(@NonNull String sessionId, @NonNull String skillName) {
            return false;
        }

        @NonNull
        @Override
        public SkillResourcePayload readResource(@NonNull String sessionId, @NonNull String skillName, @NonNull String relativePath) {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public List<ActivatedSkillPayload> listActivatedInSession(@NonNull String sessionId) {
            return List.of();
        }

        @Override
        public void clearSession(@NonNull String sessionId) {
            clearedSessions.add(sessionId);
        }

        @Override
        public void onAvailableToolsChanged(@NonNull Set<String> availableToolNames) {
        }
    }

    private static final class NoOpMemoryService implements MemoryService {
        @NonNull
        @Override
        public MemoryBackendMode mode() {
            return MemoryBackendMode.DISABLED;
        }

        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public void setEnabled(boolean enabled) {
        }

        @NonNull
        @Override
        public String loadRules() {
            return "";
        }

        @Override
        public void saveRules(@NonNull String rulesMarkdown) {
        }

        @NonNull
        @Override
        public List<CoreMemoryBlock> listCoreBlocks() {
            return List.of();
        }

        @Override
        public void updateCoreBlock(@NonNull String key, @NonNull String content, int maxChars) {
        }

        @Override
        public void appendCoreBlock(@NonNull String key, @NonNull String addition, int maxChars) {
        }

        @Override
        public void recordEpisode(@NonNull MemoryEpisode episode) {
        }

        @NonNull
        @Override
        public MemoryFact saveFact(
                @NonNull MemoryScope scope, @NonNull MemoryCategory category,
                @NonNull String title, @NonNull String content,
                @NonNull List<String> tags, @NonNull List<String> links,
                double importance, @Nullable String sourceEpisodeId) {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public List<MemoryHit> retrieve(@NonNull MemoryQuery query) {
            return List.of();
        }

        @NonNull
        @Override
        public List<MemoryEpisode> recentEpisodes(int limit) {
            return List.of();
        }

        @Override
        public void upsertFact(@NonNull MemoryFact fact) {
        }

        @NonNull
        @Override
        public List<MemoryFact> listActiveFacts(@Nullable MemoryScope scope) {
            return List.of();
        }

        @Override
        public void deleteFact(@NonNull String factId) {
        }

        @Override
        public void compact() {
        }

        @Override
        public void clearAll() {
        }

        @NonNull
        @Override
        public String exportMarkdownReport() {
            return "";
        }
    }
}
