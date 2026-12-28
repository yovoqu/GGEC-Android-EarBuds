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
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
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
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 三层正交状态机（LogicalSession × TransportChannelFsm × TurnEngine）核心契约单测：
 * 1) OpenAI Live（不支持手动 commit）物理按键活动边界：尾静音断句、音频静默回落；
 * 2) 半双工直接对话：自由开口、播报期 GATED 闭麦、播空自动恢复 OPEN；
 * 3) Commit Watchdog 超时自愈（绝不卡死在 THINKING）；
 * 4) 播报排空受保护，绝不被 SetMuted / SetDuplex 覆盖；
 * 5) 回合令牌（turnToken）校验 + 主动陪伴冷却期绝不误杀用户直问（含 Server-VAD 空缓冲成对容错）；
 * 6) 冷启动建连预缓冲 + 单轮播空自动回收；
 * 7) Pause 热保温秒级恢复 vs 超时休眠断开 + resumptionHandle 无感重连 + GoAway 无感换轨。
 */
public final class RealtimeOrthogonalStateMachineTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void openAiLive_physicalActivity_silenceTailCommit_andIdleDrainRecovery() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, false, true, false);
            h.runner.setWatchdogTimeoutsForTest(200L, 400L, 80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, true);

            assertEquals(SessionPhase.RUNNING, h.latestSnapshot.get().sessionPhase());
            assertEquals(TransportState.CONNECTED, h.latestSnapshot.get().transportState());
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, h.latestSnapshot.get().audioGate());

            h.runner.handleSignal(new SessionSignal.ActivityStart("endpoint.record_wearable", "tok:7", true));
            assertEquals(Boolean.FALSE, h.lastMutedWire.get());
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());
            assertTrue(h.latestSnapshot.get().isExplicitTurnActive());

            int beforeSpeech = h.sentAudio.size();
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            assertEquals(beforeSpeech + 1, h.sentAudio.size());

            h.runner.handleSignal(new SessionSignal.ActivityEnd("endpoint.record_wearable", "tok:7", null, false));
            assertEquals(0, h.commitCount.get());
            assertEquals(0, h.createResponseCount.get());
            assertEquals(beforeSpeech + 4, h.sentAudio.size());
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            h.listener.get().onAudioDelta(null, "live", 0, new byte[1_280]);
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_500L));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void halfDuplexInteractiveCall_allowsFreeSpeechAndGatesUplinkDuringPlaybackOnly() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.VOICE_COMMUNICATION, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, h.latestSnapshot.get().audioGate());
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Half-duplex listening must accept speech without hold", 1, h.sentAudio.size());

            h.audioSink.playing.set(true);
            h.listener.get().onResponseCreated("resp_hd_1");
            h.listener.get().onAudioDelta("resp_hd_1", "item_hd_1", 0, new byte[640]);
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.GATED, h.latestSnapshot.get().audioGate());
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Half-duplex must gate uplink while assistant is speaking", 1, h.sentAudio.size());

            h.listener.get().onResponseDone(AgentUsage.EMPTY);
            h.audioSink.playing.set(false);
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE
                    && h.latestSnapshot.get().audioGate() == AudioGateState.OPEN, 1_500L));
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Half-duplex must re-open uplink after playback drains", 2, h.sentAudio.size());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void commitWatchdogRecoversWhenCloudNeverResponds() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, false, true, false);
            h.runner.setWatchdogTimeoutsForTest(80L, 200L, 80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, true);

            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "t1", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "t1", null, false));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_500L));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void drainingPlaybackIsProtectedFromConcurrentDuplexAndMuteSignals() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            h.audioSink.playing.set(true);
            h.listener.get().onResponseCreated("resp_drain");
            h.listener.get().onAudioDelta("resp_drain", "item_1", 0, new byte[640]);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            // 排空期切双工或静音/取消静音绝不干扰 SPEAKING 回合态
            h.runner.handleSignal(new SessionSignal.SetDuplex(AgentDuplex.FULL_DUPLEX));
            h.runner.handleSignal(new SessionSignal.SetMuted(true));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.MUTED, h.latestSnapshot.get().audioGate());

            h.runner.handleSignal(new SessionSignal.SetMuted(false));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            h.audioSink.playing.set(false);
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_500L));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void turnTokenRejectsStaleCommitAndProactivityNeverSuppressesPostReleaseExplicitReply()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, true);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.FULL_DUPLEX,
                            null, RealtimeSessionMode.AMBIENT_COMPANION, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            // 先通过核心意图触发一次合法的主动陪伴回复，激活 ProactivityEngine 冷却窗口
            h.listener.get().onUserTranscriptDone("GGEC Bot 提醒我喝水");
            h.listener.get().onResponseCreated("pro_1");
            h.listener.get().onAudioDelta("pro_1", "i1", 0, new byte[640]);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            h.now.addAndGet(5_000L);
            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:8", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());

            // 旧令牌 Stop/Cancel 必须被忽略
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:7", null, false));
            h.runner.handleSignal(new SessionSignal.ActivityCancel("wearable", "tok:7"));
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());
            assertEquals(0, h.commitCount.get());

            // 匹配令牌提交
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:8", null, false));
            assertEquals(1, h.commitCount.get());
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
            assertFalse(h.latestSnapshot.get().isExplicitTurnActive());

            h.listener.get().onResponseCreated("resp_explicit_8");
            assertEquals(0, h.cancelCount.get());
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
            h.listener.get().onResponseDone(AgentUsage.EMPTY);
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void emptyCommitRejectionDuringServerVadKeepsExplicitTurnAndBeatsProactivityCooldown()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, true);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.AMBIENT_COMPANION, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            // 先通过核心意图触发一次合法的主动陪伴回复，激活 ProactivityEngine 冷却窗口
            h.listener.get().onUserTranscriptDone("GGEC Bot 查一下电量");
            h.listener.get().onResponseCreated("pro_cool");
            h.listener.get().onAudioDelta("pro_cool", "ic", 0, new byte[640]);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            h.now.addAndGet(4_000L);
            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:11", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:11", null, false));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            h.listener.get().onError(AgentError.of(
                    AgentError.Kind.TURN_REJECTED,
                    "Error committing input audio buffer: buffer too small. Expected at least 100ms of audio, but buffer only has 0.00ms of audio."));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            h.listener.get().onResponseCreated("resp_paired_11");
            assertEquals(0, h.cancelCount.get());
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
            h.listener.get().onResponseDone(AgentUsage.EMPTY);
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void coldStartPreConnectCaptureAndCommitAutoClosesCleanly() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            CountDownLatch closedLatch = new CountDownLatch(1);
            h.onClosedHook.set(closedLatch::countDown);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX,
                            null, RealtimeSessionMode.SINGLE_TURN_QA, null, 16_000),
                    List.of());
            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:9", true));
            assertEquals(TransportState.CONNECTING, h.latestSnapshot.get().transportState());
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());

            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:9", null, true));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            h.listener.get().onOpened(16_000, 24_000, false);
            assertEquals(1, h.commitCount.get());
            assertEquals(1, h.createResponseCount.get());
            h.listener.get().onResponseCreated("resp_cold_9");
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            assertTrue(closedLatch.await(2, TimeUnit.SECONDS));
            assertFalse(h.runner.isRunning());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void pauseWarmWindowSleepsTransportAndResumesWithResumptionHandleAndGoAwayHotSwitches()
            throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.setPauseWarmWindowMsForTest(80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentDuplex.FULL_DUPLEX,
                            null, RealtimeSessionMode.AMBIENT_COMPANION, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);
            h.listener.get().onResumptionHandleUpdated("conv_grok_abc123");
            assertEquals("conv_grok_abc123", h.latestSnapshot.get().resumptionHandle());
            assertEquals(1, h.openCount.get());

            // 1. 短暂停（保温期内）立即 Resume：物理通道未断开，零重建开销
            h.runner.handleSignal(new SessionSignal.SetPaused(true));
            assertEquals(SessionPhase.PAUSED, h.latestSnapshot.get().sessionPhase());
            assertEquals(TransportState.CONNECTED, h.latestSnapshot.get().transportState());
            assertEquals(AudioGateState.MUTED, h.latestSnapshot.get().audioGate());

            // 暂停期间发送音频帧必须被完全拦截（零 Token 消耗）
            int sentBeforePauseAudio = h.sentAudio.size();
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals(sentBeforePauseAudio, h.sentAudio.size());

            h.runner.handleSignal(new SessionSignal.SetPaused(false));
            assertEquals(SessionPhase.RUNNING, h.latestSnapshot.get().sessionPhase());
            assertEquals(TransportState.CONNECTED, h.latestSnapshot.get().transportState());
            assertEquals(1, h.openCount.get());

            // 2. 长暂停（超过 80ms 保温窗口）：物理通道自动休眠断开，但逻辑会话维持 PAUSED + 保留续传句柄
            h.runner.handleSignal(new SessionSignal.SetPaused(true));
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().sessionPhase() == SessionPhase.PAUSED
                    && h.latestSnapshot.get().transportState() == TransportState.DISCONNECTED, 1_500L));
            assertTrue(h.runner.isRunning());
            assertEquals("conv_grok_abc123", h.latestSnapshot.get().resumptionHandle());

            // 3. 长暂停后 Resume：自动热重连并携带 resumptionHandle
            h.runner.handleSignal(new SessionSignal.SetPaused(false));
            assertEquals(2, h.openCount.get());
            assertEquals("conv_grok_abc123", h.lastOpenResumptionHandle.get());
            h.listener.get().onOpened(16_000, 24_000, false);
            assertEquals(SessionPhase.RUNNING, h.latestSnapshot.get().sessionPhase());
            assertEquals(TransportState.CONNECTED, h.latestSnapshot.get().transportState());

            // 4. 活跃期收到服务端 GoAway 预告：自动无感换轨重建连接并携带续传句柄
            h.listener.get().onGoAway(50_000L);
            assertEquals(3, h.openCount.get());
            assertEquals("conv_grok_abc123", h.lastOpenResumptionHandle.get());
        } finally {
            timer.shutdownNow();
        }
    }

    private Harness createHarness(
            ScheduledExecutorService timer,
            boolean supportsManualTurn,
            boolean nativeFullDuplex,
            boolean withProactivity) throws Exception {
        AtomicLong now = new AtomicLong(1_000_000L);
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                tempFolder.newFolder("fsm_" + System.nanoTime()), now::get, AgentLogger.SILENT);
        DefaultMemoryService memory = new DefaultMemoryService(vault, now::get, false);
        ContextAssembler assembler = new ContextAssembler(
                memory, new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                HostPersonaOverride.named("GGEC Bot"));
        ProactivityEngine proactivity = null;
        if (withProactivity) {
            proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
            proactivity.setPolicy(new ProactivityPolicy(true, 60_000L, 5, 8, false, 23, 7));
        }

        ModelRef ref = new ModelRef("voice_preset:test", nativeFullDuplex ? "gpt-live-1.1" : "gpt-realtime");
        ModelDescriptor desc = new ModelDescriptor(
                ref, "TestModel", ref.modelId(),
                ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                supportsManualTurn
                        ? Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.TOOL_CALLING,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE)
                        : Set.of(ModelCapability.AUDIO_BIDI),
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

        Harness h = new Harness(now);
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
                h.openCount.incrementAndGet();
                h.lastOpenResumptionHandle.set(request.resumptionHandle());
                h.listener.set(listener);
                return new RealtimeChannel() {
                    @Override
                    public boolean supportsManualTurnControl() {
                        return supportsManualTurn;
                    }

                    @Override
                    public boolean nativeFullDuplex() {
                        return nativeFullDuplex;
                    }

                    @Override
                    public void sendAudio(@NonNull byte[] pcm16) {
                        h.sentAudio.add(pcm16);
                    }

                    @Override
                    public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                    }

                    @Override
                    public void sendText(@NonNull String role, @NonNull String text) {
                    }

                    @Override
                    public void commitAudio() {
                        h.commitCount.incrementAndGet();
                    }

                    @Override
                    public void clearAudio() {
                    }

                    @Override
                    public void createResponse(@Nullable String instructionsOverride) {
                        h.createResponseCount.incrementAndGet();
                    }

                    @Override
                    public void cancelResponse() {
                        h.cancelCount.incrementAndGet();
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
                        h.lastMutedWire.set(muted);
                    }

                    @Override
                    public void close() {
                    }
                };
            }
        };

        h.runner = new RealtimeRunner(
                new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                pool, gateway, new DefaultToolRegistry(),
                new ToolDispatcher(Runnable::run, timer, now::get, AgentLogger.SILENT),
                new DefaultResourceRegistry(), new MediaPerceptionHub(now::get), assembler, new GuardrailChain(),
                memory, KeepAlivePort.NO_OP, HostPersonaOverride.named("GGEC Bot"),
                proactivity, null, null, new AgentTracer(now::get, AgentLogger.SILENT),
                now::get, AgentLogger.SILENT, Runnable::run, timer,
                new RealtimeRunner.Callback() {
                    @Override
                    public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        h.latestSnapshot.set(snapshot);
                        if (snapshot == null) {
                            Runnable hook = h.onClosedHook.get();
                            if (hook != null) {
                                hook.run();
                            }
                        }
                    }

                    @Override
                    public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                    }
                });
        return h;
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return true;
            }
            Thread.sleep(15L);
        }
        return cond.getAsBoolean();
    }

    private static final class Harness {
        final AtomicLong now;
        final List<byte[]> sentAudio = new ArrayList<>();
        final AtomicInteger openCount = new AtomicInteger();
        final AtomicInteger commitCount = new AtomicInteger();
        final AtomicInteger createResponseCount = new AtomicInteger();
        final AtomicInteger cancelCount = new AtomicInteger();
        final AtomicReference<Boolean> lastMutedWire = new AtomicReference<>();
        final AtomicReference<String> lastOpenResumptionHandle = new AtomicReference<>();
        final AtomicReference<ModelGatewayPort.RealtimeListener> listener = new AtomicReference<>();
        final AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
        final AtomicReference<Runnable> onClosedHook = new AtomicReference<>();
        final TestAudioStream audioStream = new TestAudioStream();
        final TestAudioSink audioSink = new TestAudioSink();
        RealtimeRunner runner;

        Harness(AtomicLong now) {
            this.now = now;
        }
    }

    private static final class TestAudioStream implements AudioInputStream {
        @Nullable
        private volatile AudioFrameConsumer consumer;

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor("test:wearable", 16_000, 1, false);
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

    private static final class TestAudioSink implements AudioOutputSink {
        final AtomicBoolean playing = new AtomicBoolean(false);

        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
        }

        @Override
        public int playedDurationMs() {
            return 200;
        }

        @Override
        public void clearBuffer() {
            playing.set(false);
        }

        @Override
        public boolean isPlaying() {
            return playing.get();
        }

        @Override
        public void stop() {
            playing.set(false);
        }
    }
}
