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
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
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
 * 2) 一问一答直接对话：自由开口、播报期 GATED 闭麦、播空自动恢复 OPEN；
 * 3) Commit Watchdog 超时自愈（绝不卡死在 THINKING）；
 * 4) 播报排空受保护，绝不被 SetMuted / SetTurnPolicy 覆盖；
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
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

            h.listener.get().onAudioDelta(null, "live", 0, audiblePcm16(1_280));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_500L));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void openAiLive_continuousSilenceFrames_doNotLockSpeakingOrGateUplink() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, false, true, false);
            h.runner.setWatchdogTimeoutsForTest(200L, 400L, 80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, true);

            // /v1/live/sessions 空闲期持续下发数字静音帧，不得锁死 SPEAKING 或关闭音频上行闸门
            for (int i = 0; i < 5; i++) {
                h.listener.get().onAudioDelta(null, "live", 0, new byte[1_280]);
            }
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, h.latestSnapshot.get().audioGate());
            assertEquals(0, h.audioSink.writeCount.get());

            int beforeSpeech = h.sentAudio.size();
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Uplink audio must remain open during continuous Live silence",
                    beforeSpeech + 1, h.sentAudio.size());

            // 收到真实有声语音帧进入 SPEAKING，随后恢复静音帧应在 liveAudioIdleMs 后自动回落 IDLE
            h.listener.get().onAudioDelta(null, "live", 0, audiblePcm16(1_280));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());
            h.listener.get().onAudioDelta(null, "live", 0, new byte[1_280]);

            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_500L));
            assertEquals(AudioGateState.OPEN, h.latestSnapshot.get().audioGate());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void openAiLive_bargeInDuringSpeaking_preservesSuppressionWindowAndAllowsCommit() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, false, true, false);
            h.runner.setWatchdogTimeoutsForTest(200L, 400L, 120L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, true);

            // Live 正在说话
            h.listener.get().onAudioDelta(null, "live", 0, audiblePcm16(1_280));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            // 用户长按硬打断：ActivityStart 必须保留 liveInterruptSuppression 围栏
            h.runner.handleSignal(new SessionSignal.ActivityStart("endpoint.record_wearable", "pendant:20", true));
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());

            // 45ms 后在途旧 Live 音频到达，必须被丢弃，不得劫持回 SPEAKING
            h.now.addAndGet(45L);
            h.listener.get().onAudioDelta(null, "live", 0, audiblePcm16(1_280));
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());

            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("endpoint.record_wearable", "pendant:20", null, false));
            assertEquals("Barge-in turn on Live must commit to THINKING instead of already_responding",
                    AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void bargeIn_lateCancelledResponseDone_doesNotHijackActiveExplicitHold() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.TOUCH_TO_TALK, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, false);

            // 回合 1：正常播报中
            h.runner.handleSignal(new SessionSignal.ActivityStart("endpoint.record_wearable", "pendant:17", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("endpoint.record_wearable", "pendant:17", null, false));
            h.audioSink.playing.set(true);
            h.listener.get().onResponseCreated("resp_17");
            h.listener.get().onAudioDelta("resp_17", "item_17", 0, audiblePcm16(640));
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            // 回合 2：播报中途用户长按打断
            h.runner.handleSignal(new SessionSignal.ActivityStart("endpoint.record_wearable", "pendant:18", true));
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());

            // 模拟硬件 AudioTrack.isPlaying() 尚未归零时，旧回合 response.done(cancelled) 延迟 560ms 到达
            h.audioSink.playing.set(true);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            assertEquals("Late response.done from cancelled turn must NOT hijack active hold into SPEAKING",
                    AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.HOLDING, h.latestSnapshot.get().audioGate());

            // 松手提交回合 2，必须正常触发 commit + response.create 进入 THINKING
            int commitsBefore = h.commitCount.get();
            int createsBefore = h.createResponseCount.get();
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("endpoint.record_wearable", "pendant:18", null, false));
            assertEquals(commitsBefore + 1, h.commitCount.get());
            assertEquals(createsBefore + 1, h.createResponseCount.get());
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
        } finally {
            timer.shutdownNow();
        }
    }

    @NonNull
    private static byte[] audiblePcm16(int byteLength) {
        byte[] pcm = new byte[byteLength];
        for (int i = 0; i + 1 < byteLength; i += 2) {
            short sample = (short) (((i / 2) % 8 < 4) ? 2400 : -2400);
            pcm[i] = (byte) (sample & 0xFF);
            pcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return pcm;
    }

    @Test
    public void turnByTurnInteractiveCall_allowsFreeSpeechAndGatesUplinkDuringPlaybackOnly() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.VOICE_COMMUNICATION, AgentTurnPolicy.TURN_BY_TURN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.OPEN, h.latestSnapshot.get().audioGate());
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Turn-by-turn listening must accept speech without hold", 1, h.sentAudio.size());

            h.audioSink.playing.set(true);
            h.listener.get().onResponseCreated("resp_hd_1");
            h.listener.get().onAudioDelta("resp_hd_1", "item_hd_1", 0, new byte[640]);
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());
            assertEquals(AudioGateState.GATED, h.latestSnapshot.get().audioGate());
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Turn-by-turn must gate uplink while assistant is speaking", 1, h.sentAudio.size());

            h.listener.get().onResponseDone(AgentUsage.EMPTY);
            h.audioSink.playing.set(false);
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE
                    && h.latestSnapshot.get().audioGate() == AudioGateState.OPEN, 1_500L));
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Turn-by-turn must re-open uplink after playback drains", 2, h.sentAudio.size());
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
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
    public void drainingPlaybackIsProtectedFromConcurrentTurnPolicyAndMuteSignals() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            h.audioSink.playing.set(true);
            h.listener.get().onResponseCreated("resp_drain");
            h.listener.get().onAudioDelta("resp_drain", "item_1", 0, new byte[640]);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            // 排空期切轮次策略或静音/取消静音绝不干扰 SPEAKING 回合态
            h.runner.handleSignal(new SessionSignal.SetTurnPolicy(AgentTurnPolicy.BARGE_IN));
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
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
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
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

    @Test
    public void atomicInterruptEpochDiscardsLateAudioTranscriptAndToolOutcome() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            // 开启响应并进入 SPEAKING
            h.listener.get().onResponseCreated("resp_old");
            h.listener.get().onAudioDelta("resp_old", "item_1", 0, new byte[640]);
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());

            // 原子打断：activeTurnEpoch 递增并取消 pending
            h.runner.handleSignal(new SessionSignal.Interrupt());
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            int audioWritesAfterInterrupt = h.audioSink.writeCount.get();

            // 迟到的音频帧与文本增量必须全部被丢弃
            h.listener.get().onAudioDelta("resp_old", "item_1", 0, new byte[640]);
            h.listener.get().onAssistantTranscriptDelta("resp_old", "late stale text");
            assertEquals(audioWritesAfterInterrupt, h.audioSink.writeCount.get());
            assertEquals(null, h.latestSnapshot.get().liveAssistantText());
            assertTrue(h.toolPort.cancelledSessions().contains(h.runner.activeSessionId()));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void goAwayMidTurnDrainsBeforeHandoffAndResetsTurnStateOnReconnect() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);
            assertEquals(1, h.openCount.get());

            // 回合进行中收到充裕 timeLeftMs 的 GoAway -> 进入 draining 模式，不立即断连
            h.listener.get().onResponseCreated("resp_mid");
            h.listener.get().onAudioDelta("resp_mid", "item_mid", 0, new byte[640]);
            assertEquals(AgentTurnState.SPEAKING, h.latestSnapshot.get().turnState());
            h.listener.get().onGoAway(15_000L);
            assertEquals(1, h.openCount.get());

            // 当前回合结束后立即完成换轨重连并复位 TurnEngine 为 IDLE
            h.listener.get().onResponseDone(AgentUsage.EMPTY);
            assertEquals(2, h.openCount.get());
            h.listener.get().onOpened(16_000, 24_000, false);
            assertEquals(AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void sendContentQueuedDuringPausedReconnectAndNetworkCheckOnResume() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.setPauseWarmWindowMsForTest(60L);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            // 长暂停导致物理通道休眠断开
            h.runner.handleSignal(new SessionSignal.SetPaused(true));
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().transportState() == TransportState.DISCONNECTED, 1_500L));

            // 离线状态下 Resume 不应立即发起建连
            h.runner.onNetworkChanged(false);
            h.runner.handleSignal(new SessionSignal.SetPaused(false));
            assertEquals(1, h.openCount.get());

            // 排队 SendContent -> 恢复联网后重连并按序刷出
            h.runner.handleSignal(new SessionSignal.SendContent("ui", "first queued"));
            h.runner.handleSignal(new SessionSignal.SendContent("ui", "second queued"));
            assertTrue(h.sentTexts.isEmpty());

            h.runner.onNetworkChanged(true);
            assertEquals(2, h.openCount.get());
            h.listener.get().onOpened(16_000, 24_000, false);
            assertEquals(List.of("first queued", "second queued"), h.sentTexts);
            assertEquals(1, h.createResponseCount.get());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void failSessionReleasesKeepAliveAndUsesIsLocalMicrophoneFlag() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.audioStream.localMic = true;
            h.audioStream.vadEmbedded = false;
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            assertTrue(Boolean.TRUE.equals(h.keepAliveAcquiredMic.get()));
            assertTrue(h.runner.runtimeStateView().running());

            h.listener.get().onError(AgentError.of(AgentError.Kind.AUTH_INVALID, "fatal"));
            assertEquals(1, h.keepAliveReleaseCount.get());
            assertFalse(h.runner.runtimeStateView().running());
            assertFalse(h.audioStream.isAttached());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void touchToTalk_gatesStandbyImagesAndAttachesFreshFrameBeforeCommit() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            TestImageSource imageSource = new TestImageSource("cam:pendant");
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(imageSource), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
                            null, RealtimeSessionMode.TOUCH_TO_TALK, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            assertEquals(AudioGateState.GATED, h.latestSnapshot.get().audioGate());

            // Standby gated: perceived image MUST be cached locally and MUST NOT be pushed to cloud
            imageSource.emit(new byte[]{1, 2, 3}, "image/jpeg", h.now.get());
            assertEquals("Gated standby must not send raw images", 0, h.sentImages.size());

            // Spoken turn: fresh cached image MUST be sent right BEFORE commitAudio()
            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:vis1", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.channelEvents.clear();
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:vis1", null, false));
            assertEquals(1, h.sentImages.size());
            int imgIdx = h.channelEvents.indexOf("image");
            int commitIdx = h.channelEvents.indexOf("commit");
            assertTrue("Expected image before commit, got " + h.channelEvents,
                    imgIdx >= 0 && commitIdx > imgIdx);
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void pausedSession_suppressesPerceivedImagesAndAudio() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            TestImageSource imageSource = new TestImageSource("cam:pendant");
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(imageSource), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            h.runner.handleSignal(new SessionSignal.SetPaused(true));
            int audioBefore = h.sentAudio.size();
            imageSource.emit(new byte[]{9, 8, 7}, "image/jpeg", h.now.get());
            h.audioStream.emit(new byte[3_200], 16_000, h.now.get());
            assertEquals("Paused session must not send images", 0, h.sentImages.size());
            assertEquals("Paused session must not send audio", audioBefore, h.sentAudio.size());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void audioStreamError_failsSessionAndTearsDownResources() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN,
                            null, RealtimeSessionMode.INTERACTIVE_CALL, null, 16_000),
                    List.of());
            h.listener.get().onOpened(16_000, 24_000, false);

            h.audioStream.emitError(AgentError.of(AgentError.Kind.AUDIO_FOCUS_LOST, "mic died"));
            AgentSessionSnapshot snap = h.latestSnapshot.get();
            assertNotNull(snap);
            assertEquals(SessionPhase.STANDBY, snap.sessionPhase());
            assertEquals(TransportState.DISCONNECTED, snap.transportState());
            assertNotNull(snap.error());
            assertEquals(AgentError.Kind.AUDIO_FOCUS_LOST, snap.error().kind());
            assertEquals(1, h.closeCount.get());
            assertEquals(1, h.keepAliveReleaseCount.get());
            assertFalse(h.audioStream.isAttached());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void commitWatchdogTimeout_cancelsAndDiscardsOrphanedLateResponse() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.setWatchdogTimeoutsForTest(80L, 400L, 80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
                            null, RealtimeSessionMode.TOUCH_TO_TALK, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, false);

            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:late", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:late", null, false));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            // Wait for commit watchdog timeout -> must cancel & return IDLE
            assertTrue(waitUntil(() -> h.latestSnapshot.get() != null
                    && h.latestSnapshot.get().turnState() == AgentTurnState.IDLE, 1_000L));
            assertEquals(1, h.cancelCount.get());

            // Simulate late orphaned server response arriving long after timeout
            h.listener.get().onInputCommitted("item_late");
            h.listener.get().onResponseCreated("resp_late");
            h.listener.get().onAudioDelta("resp_late", "item_late_out", 0, new byte[1_280]);
            h.listener.get().onResponseDone(AgentUsage.EMPTY);

            assertEquals("Orphaned late response must not resurrect TurnEngine",
                    AgentTurnState.IDLE, h.latestSnapshot.get().turnState());
            assertEquals("Orphaned late response must not play audio", 0, h.audioSink.writeCount.get());
            assertEquals("Late orphaned response must be cancelled on arrival", 2, h.cancelCount.get());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void serverInputCommitted_promotesCommitWatchdogToGenerationWatchdog() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            Harness h = createHarness(timer, true, false, false);
            h.runner.setWatchdogTimeoutsForTest(80L, 500L, 80L);

            h.runner.open(
                    new YoBotAgentPlugin(),
                    new RealtimeSessionRequest(
                            YoBotAgentPlugin.AGENT_ID, null,
                            h.audioStream, List.of(), h.audioSink,
                            AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN,
                            null, RealtimeSessionMode.TOUCH_TO_TALK, null, 16_000),
                    List.of());
            h.listener.get().onOpened(24_000, 24_000, false);

            h.runner.handleSignal(new SessionSignal.ActivityStart("wearable", "tok:handoff", true));
            h.audioStream.emit(new byte[6_400], 16_000, h.now.get());
            h.runner.handleSignal(new SessionSignal.ActivityEnd("wearable", "tok:handoff", null, false));
            assertEquals(AgentTurnState.THINKING, h.latestSnapshot.get().turnState());

            // Server acknowledges commit before 80ms commit watchdog fires -> promotes to 500ms generation watchdog
            Thread.sleep(30L);
            h.listener.get().onInputCommitted("item_ok");

            Thread.sleep(150L);
            assertEquals("Generation watchdog must keep THINKING past the 80ms commit watchdog",
                    AgentTurnState.THINKING, h.latestSnapshot.get().turnState());
            assertEquals(0, h.cancelCount.get());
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
        ContextAssembler assembler = ContextAssembler.builder(memory, new DefaultResourceRegistry())
                .hostPersona(HostPersonaOverride.named("Assistant"))
                .build();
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
                        ? Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE)
                        : Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE),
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
                        h.channelEvents.add("audio");
                    }

                    @Override
                    public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                        h.sentImages.add(data);
                        h.channelEvents.add("image");
                    }

                    @Override
                    public void sendText(@NonNull String role, @NonNull String text) {
                        if ("user".equals(role)) {
                            h.sentTexts.add(text);
                        }
                    }

                    @Override
                    public void commitAudio() {
                        h.commitCount.incrementAndGet();
                        h.channelEvents.add("commit");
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
                        h.closeCount.incrementAndGet();
                    }
                };
            }
        };

        h.toolPort = new TestToolPort(new DefaultToolRegistry());
        KeepAlivePort trackingKeepAlive = new KeepAlivePort() {
            @Override
            public void acquire(@NonNull String leaseId, @NonNull String statusSummary, boolean usesLocalMicrophone) {
                h.keepAliveAcquiredMic.set(usesLocalMicrophone);
            }

            @Override
            public void update(@NonNull String leaseId, @NonNull String statusSummary) {
            }

            @Override
            public void release(@NonNull String leaseId) {
                h.keepAliveReleaseCount.incrementAndGet();
            }
        };
        h.runner = new RealtimeRunner(
                new ModelRouter(pool, new EndpointCircuitBreaker(now::get)),
                gateway, h.toolPort,
                new DefaultResourceRegistry(), new MediaPerceptionHub(now::get), assembler, new GuardrailChain(),
                memory, trackingKeepAlive, HostPersonaOverride.named("GGEC Bot"),
                AmbientPolicySpi.DEFAULT,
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
        final List<byte[]> sentImages = new ArrayList<>();
        final List<String> channelEvents = new ArrayList<>();
        final List<String> sentTexts = new ArrayList<>();
        final AtomicInteger openCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();
        final AtomicInteger commitCount = new AtomicInteger();
        final AtomicInteger createResponseCount = new AtomicInteger();
        final AtomicInteger cancelCount = new AtomicInteger();
        final AtomicInteger keepAliveReleaseCount = new AtomicInteger();
        final AtomicReference<Boolean> keepAliveAcquiredMic = new AtomicReference<>();
        final AtomicReference<Boolean> lastMutedWire = new AtomicReference<>();
        final AtomicReference<String> lastOpenResumptionHandle = new AtomicReference<>();
        final AtomicReference<ModelGatewayPort.RealtimeListener> listener = new AtomicReference<>();
        final AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
        final AtomicReference<Runnable> onClosedHook = new AtomicReference<>();
        final TestAudioStream audioStream = new TestAudioStream();
        final TestAudioSink audioSink = new TestAudioSink();
        TestToolPort toolPort;
        RealtimeRunner runner;

        Harness(AtomicLong now) {
            this.now = now;
        }
    }

    private static final class TestAudioStream implements AudioInputStream {
        @Nullable
        private volatile AudioFrameConsumer consumer;
        boolean localMic;
        boolean vadEmbedded;

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor("test:wearable", 16_000, 1, localMic, vadEmbedded, false, false);
        }

        boolean isAttached() {
            return consumer != null;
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

        void emitError(@NonNull AgentError error) {
            AudioFrameConsumer c = consumer;
            assertNotNull(c);
            c.onError(error);
        }
    }

    private static final class TestImageSource implements MediaInputSource {
        private final String sourceId;
        @Nullable
        private volatile java.util.function.Consumer<MediaFrame> onFrame;

        TestImageSource(String sourceId) {
            this.sourceId = sourceId;
        }

        @NonNull
        @Override
        public MediaSourceDescriptor descriptor() {
            return new MediaSourceDescriptor(sourceId, MediaModality.IMAGE, true, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(
                @NonNull java.util.function.Consumer<MediaFrame> onFrame,
                @NonNull java.util.function.Consumer<AgentError> onError) {
            this.onFrame = onFrame;
            return () -> this.onFrame = null;
        }

        void emit(@NonNull byte[] bytes, @NonNull String mime, long ts) {
            java.util.function.Consumer<MediaFrame> c = onFrame;
            assertNotNull(c);
            c.accept(MediaFrame.image(sourceId, bytes, mime, ts));
        }
    }

    private static final class TestAudioSink implements AudioOutputSink {
        final AtomicBoolean playing = new AtomicBoolean(false);
        final AtomicInteger writeCount = new AtomicInteger();

        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
            writeCount.incrementAndGet();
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
