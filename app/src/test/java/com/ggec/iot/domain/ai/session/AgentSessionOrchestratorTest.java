package com.ggec.iot.domain.ai.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public final class AgentSessionOrchestratorTest {

    @Test
    public void resetsAmbientOwnershipOnFailureStopsStreamOnPhoneMicAndPreservesOriginEndpointId() {
        List<String> log = new ArrayList<>();
        RecordingNode pendant = new RecordingNode("ep.pendant", log);
        DeviceNodeFederation federation = new DeviceNodeFederation(List.of(pendant));
        RecordingGateway gateway = new RecordingGateway(log);
        AgentSessionOrchestrator orchestrator = new AgentSessionOrchestrator(
                federation,
                gateway,
                () -> AiSettings.EMPTY,
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override
                    public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
                        log.add("persistTurnPolicy:" + turnPolicy.name());
                    }

                    @NonNull
                    @Override
                    public String onPersistVoiceModel(@NonNull AiVoiceModel model) {
                        log.add("persistModel:" + model.id());
                        return "resolved-model";
                    }

                    @Override
                    public void onDeviceAvailabilityChanged() {
                    }

                    @Override
                    public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {
                    }
                });

        // 1. Ambient 会话失败必须重置 ownership 为 NONE 并停止私有媒体流
        orchestrator.onEndpointEvent(pendant, new AgentEndpointPort.EndpointEvent.AmbientStreamChanged(true, false));
        assertEquals(AgentSessionOrchestrator.SessionOwnership.DEVICE_AMBIENT, orchestrator.ownership());

        AgentRealtimeView failed = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.ERROR, BotVisualState.ERROR,
                false, false, false, null, null, VoiceTurnPolicy.BARGE_IN,
                false, false, false, true, 0f, null, null, List.of(),
                AiFailureKind.NETWORK, null, 100L, null);
        orchestrator.onRuntimeSnapshot(new AgentRealtimeSnapshot(true, false, failed, 1L));
        assertEquals(AgentSessionOrchestrator.SessionOwnership.NONE, orchestrator.ownership());
        assertTrue(log.contains("stopMediaStream:ep.pendant"));

        // 2. 切换输入源回 PHONE_MIC 必须停止原外设私有媒体流
        log.clear();
        orchestrator.setAudioInputSource(AiAudioInputSource.BLUETOOTH_DEVICE);
        assertTrue(log.contains("startMediaStream:ep.pendant"));
        orchestrator.setAudioInputSource(AiAudioInputSource.PHONE_MIC);
        assertTrue(log.contains("stopMediaStream:ep.pendant"));

        // 3. 显式结束会话时 ActivityEnd 必须透传发起端 endpointId
        log.clear();
        orchestrator.onEndpointEvent(pendant, new AgentEndpointPort.EndpointEvent.SessionStartRequested(true));
        orchestrator.onEndpointEvent(pendant, new AgentEndpointPort.EndpointEvent.SessionStopRequested());
        assertTrue(log.contains("activityEnd:ep.pendant"));

        // 4. 持久化回调向外发出而非 Provider 写盘
        orchestrator.setVoiceTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN);
        assertTrue(log.contains("persistTurnPolicy:TURN_BY_TURN"));

        // 5. 设置仓库切换实时子模型（如 AI 模型配置页切换 gpt-realtime-2.1 -> gpt-live-1.2）必须热切在途会话
        log.clear();
        AiSettings base = AiSettingsChanges.voiceModel(AiVoiceModel.CHATGPT).apply(AiSettings.EMPTY);
        base = base.withVoice(base.voice().withRealtimeModelsFor(
                AiVoiceModel.CHATGPT,
                List.of(
                        new AiModel("gpt-realtime-2.1", "gpt-realtime-2.1", null, null, Set.of(), false, AiModelCategory.REALTIME),
                        new AiModel("gpt-live-1.2", "gpt-live-1.2", null, null, Set.of(), false, AiModelCategory.LIVE))));
        AiSettings prev = AiSettingsChanges.voiceRealtimeModel(AiVoiceModel.CHATGPT, "gpt-realtime-2.1").apply(base);
        AiSettings next = AiSettingsChanges.voiceRealtimeModel(AiVoiceModel.CHATGPT, "gpt-live-1.2").apply(prev);
        orchestrator.onVoiceSettingsChanged(prev, next);
        assertTrue(log.contains("switchModel:rt-1:chatgpt:gpt-live-1.2"));

        // 相同模型重复通知不得重复热切
        int countBefore = log.size();
        orchestrator.onVoiceSettingsChanged(prev, next);
        assertEquals(countBefore, log.size());

        // 6. 设置仓库修改默认交流模式必须热同步至活跃实时会话，且重复通知去重（步骤 4 已下发 TURN_BY_TURN，此处切换至 BARGE_IN）
        log.clear();
        AiSettings turnByTurnSettings = AiSettingsChanges.voiceTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN).apply(next);
        AiSettings bargeInSettings = AiSettingsChanges.voiceTurnPolicy(VoiceTurnPolicy.BARGE_IN).apply(turnByTurnSettings);
        orchestrator.onVoiceSettingsChanged(turnByTurnSettings, bargeInSettings);
        assertTrue(log.contains("setTurnPolicy:rt-1:BARGE_IN"));
        int afterPolicyCount = log.size();
        orchestrator.onVoiceSettingsChanged(turnByTurnSettings, bargeInSettings);
        assertEquals(afterPolicyCount, log.size());
    }

    @Test
    public void muteInputSourceDoesNotClobberBluetoothAndHangUpDoesNotBlindStopUnownedStream() {
        List<String> log = new ArrayList<>();
        RecordingNode pendant = new RecordingNode("ep.pendant", log);
        DeviceNodeFederation federation = new DeviceNodeFederation(List.of(pendant));
        RecordingGateway gateway = new RecordingGateway(log);
        AgentSessionOrchestrator orchestrator = new AgentSessionOrchestrator(
                federation,
                gateway,
                () -> AiSettings.EMPTY,
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override
                    public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
                    }

                    @NonNull
                    @Override
                    public String onPersistVoiceModel(@NonNull AiVoiceModel model) {
                        return "resolved-model";
                    }

                    @Override
                    public void onDeviceAvailabilityChanged() {
                    }

                    @Override
                    public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {
                    }
                });

        // 1. 闭麦与输入源严格正交：setAudioInputSource(MUTED) 不得覆盖 BLUETOOTH_DEVICE
        assertEquals(AiAudioInputSource.BLUETOOTH_DEVICE, orchestrator.selectedInputSource());
        orchestrator.setAudioInputSource(AiAudioInputSource.MUTED);
        assertEquals(AiAudioInputSource.BLUETOOTH_DEVICE, orchestrator.selectedInputSource());
        assertTrue(log.contains("setMuted:rt-1:true"));
        assertFalse(log.contains("stopMediaStream:ep.pendant"));

        // 2. 切到 PHONE_MIC 后挂断：orchestrator 未持有 pendant 私有流，hangUpVoiceCall 不得盲停外设流
        log.clear();
        orchestrator.setAudioInputSource(AiAudioInputSource.PHONE_MIC);
        log.clear();
        orchestrator.hangUpVoiceCall();
        assertTrue(log.contains("close:rt-1"));
        assertFalse("未持有外设流时挂断不得盲停 pendant 媒体流", log.contains("stopMediaStream:ep.pendant"));
    }

    @Test
    public void threeModesStayOrthogonalToFullscreenUiReleaseAndHotSyncViaSettings() {
        List<String> log = new ArrayList<>();
        RecordingNode pendant = new RecordingNode("ep.pendant", log);
        DeviceNodeFederation federation = new DeviceNodeFederation(List.of(pendant));
        RecordingGateway gateway = new RecordingGateway(log);
        gateway.runningSid = null;

        java.util.concurrent.atomic.AtomicReference<AiSettings> settingsRef = new java.util.concurrent.atomic.AtomicReference<>(
                AiSettingsChanges.voiceMessageTiming(true, AiMessageTiming.REALTIME_CONVERSATION).apply(AiSettings.EMPTY));
        AgentSessionOrchestrator orchestrator = new AgentSessionOrchestrator(
                federation,
                gateway,
                settingsRef::get,
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {}
                    @NonNull @Override public String onPersistVoiceModel(@NonNull AiVoiceModel model) { return "resolved"; }
                    @Override public void onDeviceAvailabilityChanged() {}
                    @Override public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {}
                });

        // 1. 实时对话模式启动全屏通话页 -> 初始打开 INTERACTIVE_CALL
        orchestrator.openOrAttachVoiceCall(VoiceTurnPolicy.BARGE_IN);
        assertTrue(log.contains("open:INTERACTIVE_CALL"));
        gateway.runningSid = "rt-1";

        // 2. 返回上一级页面（releaseVoiceCallUi）-> 必须保持 INTERACTIVE_CALL 在悬浮球持续监听，严禁降级为 TOUCH_TO_TALK 或挂断
        log.clear();
        orchestrator.releaseVoiceCallUi();
        assertFalse("实时对话模式返回上一级页面严禁降级为 TOUCH_TO_TALK",
                log.contains("switchMode:rt-1:TOUCH_TO_TALK"));
        assertFalse("返回上一级页面严禁挂断会话", log.contains("close:rt-1"));
        assertEquals(AgentSessionOrchestrator.SessionOwnership.DEVICE_AMBIENT, orchestrator.ownership());

        // 3. 再次进入全屏页（同模式同轮次策略）-> 幂等零抖动，不重复发送 SwitchMode
        log.clear();
        orchestrator.openOrAttachVoiceCall(VoiceTurnPolicy.BARGE_IN);
        assertTrue("同模式同轮次策略重附着不应产生冗余 SwitchMode",
                log.stream().noneMatch(e -> e.startsWith("switchMode:")));

        // 4. 在设置页热切换为「主动陪伴」-> 立即同步 AMBIENT_COMPANION，重复通知去重
        log.clear();
        AiSettings prev = settingsRef.get();
        AiSettings nextCompanion = AiSettingsChanges.voiceMessageTiming(true, AiMessageTiming.PROACTIVE_COMPANION).apply(prev);
        settingsRef.set(nextCompanion);
        orchestrator.onVoiceSettingsChanged(prev, nextCompanion);
        assertTrue(log.contains("switchMode:rt-1:AMBIENT_COMPANION"));
        int afterCompanion = log.size();
        orchestrator.onVoiceSettingsChanged(prev, nextCompanion);
        assertEquals(afterCompanion, log.size());

        // 5. 热切换为「触摸时」-> 立即同步 TOUCH_TO_TALK，返回上一级仍保持 TOUCH_TO_TALK 不重复下发
        log.clear();
        AiSettings nextTouch = AiSettingsChanges.voiceMessageTiming(true, AiMessageTiming.ON_TOUCH).apply(nextCompanion);
        settingsRef.set(nextTouch);
        orchestrator.onVoiceSettingsChanged(nextCompanion, nextTouch);
        assertTrue(log.contains("switchMode:rt-1:TOUCH_TO_TALK"));
        log.clear();
        orchestrator.releaseVoiceCallUi();
        assertTrue(log.stream().noneMatch(e -> e.startsWith("switchMode:")));

        // 6. 手机无穿戴设备模式下的 HOST_CALL 返回上一级同样由悬浮球承接，仅显式 hangUpVoiceCall 结束
        List<String> hostLog = new ArrayList<>();
        RecordingGateway hostGateway = new RecordingGateway(hostLog);
        hostGateway.runningSid = null;
        AgentSessionOrchestrator hostOrchestrator = new AgentSessionOrchestrator(
                new DeviceNodeFederation(List.of()),
                hostGateway,
                () -> AiSettingsChanges.voiceMessageTiming(false, AiMessageTiming.REALTIME_CONVERSATION).apply(AiSettings.EMPTY),
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {}
                    @NonNull @Override public String onPersistVoiceModel(@NonNull AiVoiceModel model) { return "resolved"; }
                    @Override public void onDeviceAvailabilityChanged() {}
                    @Override public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {}
                });
        hostOrchestrator.openOrAttachVoiceCall(VoiceTurnPolicy.BARGE_IN);
        assertTrue(hostLog.contains("open:INTERACTIVE_CALL"));
        hostGateway.runningSid = "rt-1";
        hostLog.clear();
        hostOrchestrator.releaseVoiceCallUi();
        assertFalse("手机端实时对话返回上一级应交由悬浮球而非挂断", hostLog.contains("close:rt-1"));
        assertEquals(AgentSessionOrchestrator.SessionOwnership.HOST_CALL, hostOrchestrator.ownership());
        hostOrchestrator.hangUpVoiceCall();
        assertTrue(hostLog.contains("close:rt-1"));
        assertEquals(AgentSessionOrchestrator.SessionOwnership.NONE, hostOrchestrator.ownership());
    }

    @Test
    public void onVoiceSettingsChangedFollowedByDirectCallDispatchesOnlyOnce() {
        List<String> log = new ArrayList<>();
        RecordingNode pendant = new RecordingNode("ep.pendant", log);
        DeviceNodeFederation federation = new DeviceNodeFederation(List.of(pendant));
        RecordingGateway gateway = new RecordingGateway(log);
        gateway.runningSid = null;

        AiSettings initialSettings = AiSettingsChanges
                .voiceMessageTiming(true, AiMessageTiming.REALTIME_CONVERSATION)
                .apply(AiSettingsChanges.voiceTurnPolicy(VoiceTurnPolicy.BARGE_IN).apply(AiSettings.EMPTY));
        AgentSessionOrchestrator orchestrator = new AgentSessionOrchestrator(
                federation,
                gateway,
                () -> initialSettings,
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
                        log.add("persistTurnPolicy:" + turnPolicy.name());
                    }
                    @NonNull @Override public String onPersistVoiceModel(@NonNull AiVoiceModel model) { return "resolved"; }
                    @Override public void onDeviceAvailabilityChanged() {}
                    @Override public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {}
                });

        orchestrator.openOrAttachVoiceCall(VoiceTurnPolicy.BARGE_IN);
        gateway.runningSid = "rt-1";
        // Simulate live snapshot still reporting BARGE_IN & INTERACTIVE_CALL before async SDK echo arrives
        AgentRealtimeView staleRunning = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "Qwen", null, VoiceTurnPolicy.BARGE_IN,
                false, false, false, false, 0f, null, null, List.of(),
                null, null, 100L, null);
        orchestrator.onRuntimeSnapshot(new AgentRealtimeSnapshot(true, true, staleRunning, 1L));

        log.clear();
        AiSettings turnByTurnSettings = AiSettingsChanges.voiceTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN)
                .apply(initialSettings);
        orchestrator.onVoiceSettingsChanged(initialSettings, turnByTurnSettings);
        orchestrator.setVoiceTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN);
        long turnPolicyDispatches = log.stream()
                .filter("setTurnPolicy:rt-1:TURN_BY_TURN"::equals)
                .count();
        assertEquals("onVoiceSettingsChanged + setVoiceTurnPolicy must dispatch SetTurnPolicy only once",
                1L, turnPolicyDispatches);

        log.clear();
        AiSettings companionSettings = AiSettingsChanges
                .voiceMessageTiming(true, AiMessageTiming.PROACTIVE_COMPANION)
                .apply(turnByTurnSettings);
        orchestrator.onVoiceSettingsChanged(turnByTurnSettings, companionSettings);
        orchestrator.setMessageTiming(AiMessageTiming.PROACTIVE_COMPANION);
        long switchModeDispatches = log.stream()
                .filter("switchMode:rt-1:AMBIENT_COMPANION"::equals)
                .count();
        assertEquals("onVoiceSettingsChanged + setMessageTiming must dispatch SwitchMode only once",
                1L, switchModeDispatches);
    }

    private static final class RecordingNode implements AgentEndpointPort {
        final String id;
        final List<String> log;

        RecordingNode(String id, List<String> log) {
            this.id = id;
            this.log = log;
        }

        @NonNull
        @Override
        public String endpointId() {
            return id;
        }

        @NonNull
        @Override
        public EndpointKind kind() {
            return EndpointKind.MULTIMODAL_WEARABLE;
        }

        @NonNull
        @Override
        public DispatchProfile dispatchProfile() {
            return DispatchProfile.AMBIENT_WEARABLE;
        }

        @NonNull
        @Override
        public AiAudioTransportMode audioTransportMode() {
            return AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public void startMediaStream() {
            log.add("startMediaStream:" + id);
        }

        @Override
        public void stopMediaStream() {
            log.add("stopMediaStream:" + id);
        }

        @NonNull
        @Override
        public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
            return () -> {
            };
        }
    }

    private static final class RecordingGateway implements AgentSessionOrchestrator.SessionGateway {
        final List<String> log;
        @Nullable
        String runningSid = "rt-1";

        RecordingGateway(List<String> log) {
            this.log = log;
        }

        @NonNull
        @Override
        public String openSession(@NonNull AgentSessionOrchestrator.OpenCommand command) {
            log.add("open");
            log.add("open:" + command.mode().name());
            runningSid = "rt-1";
            return "rt-1";
        }

        @Override
        public void closeSession(@NonNull String sessionId) {
            log.add("close:" + sessionId);
            runningSid = null;
        }

        @Nullable
        @Override
        public String activeRunningSessionId() {
            return runningSid;
        }

        @Nullable
        @Override
        public String activeOrLastSessionId() {
            return runningSid != null ? runningSid : "rt-1";
        }

        @Override
        public boolean isGlobalEnabled() {
            return true;
        }

        @Override
        public void sendSwitchMode(@NonNull String sessionId, @NonNull AgentRealtimeMode mode,
                                   @Nullable VoiceTurnPolicy turnPolicy) {
            log.add("switchMode:" + sessionId + ":" + mode.name());
        }

        @Override
        public void sendSetMuted(@NonNull String sessionId, boolean muted) {
            log.add("setMuted:" + sessionId + ":" + muted);
        }

        @Override
        public void sendSetPaused(@NonNull String sessionId, boolean paused) {
        }

        @Override
        public void sendSetTurnPolicy(@NonNull String sessionId, @NonNull VoiceTurnPolicy turnPolicy) {
            log.add("setTurnPolicy:" + sessionId + ":" + turnPolicy.name());
        }

        @Override
        public void sendInterrupt(@NonNull String sessionId) {
        }

        @Override
        public void sendActivityStart(@NonNull String sessionId, @NonNull String endpointId,
                                      @Nullable String turnToken, boolean forceInterrupt) {
        }

        @Override
        public void sendActivityEnd(@NonNull String sessionId, @NonNull String endpointId,
                                    @Nullable String turnToken, boolean autoCloseOnIdle) {
            log.add("activityEnd:" + endpointId);
        }

        @Override
        public void sendActivityCancel(@NonNull String sessionId, @NonNull String endpointId,
                                       @Nullable String turnToken) {
        }

        @Override
        public void sendTextContent(@NonNull String sessionId, @NonNull String endpointId, @NonNull String text) {
        }

        @Override
        public void sendSwitchAudioRoute(@NonNull String sessionId, @Nullable AgentEndpointPort endpoint,
                                         boolean usePrivateStream) {
        }

        @Override
        public void sendAttachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint) {
        }

        @Override
        public void sendDetachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint) {
        }

        @Override
        public void sendSwitchModel(@NonNull String sessionId, @NonNull AiVoiceModel model,
                                    @NonNull String resolvedModelId) {
            log.add("switchModel:" + sessionId + ":" + model.id() + ":" + resolvedModelId);
        }

        @Override
        public void dispatchSessionStartTrigger(@NonNull String endpointId, boolean singleTurn,
                                                boolean hostInitiated) {
        }

        @Override
        public void dispatchSessionStopTrigger(@NonNull String endpointId,
                                               @NonNull AgentSessionOrchestrator.StopReason reason) {
        }

        @Override
        public void dispatchAmbientStreamTrigger(@NonNull String endpointId, boolean audioActive,
                                                 boolean visualActive) {
        }

        @Override
        public void dispatchPhysicalVadTrigger(@NonNull String endpointId, boolean speaking, float confidence,
                                               boolean standaloneAudio, @Nullable String turnToken) {
        }

        @Override
        public void dispatchEndpointDisconnectedTrigger(@NonNull String endpointId) {
        }

        @Override
        public boolean usesHybridCascadeWakeup(@NonNull String endpointId) {
            return false;
        }

        @Override
        public boolean supportsProactiveAmbientWakeup(@NonNull String endpointId) {
            return true;
        }

        @Override
        public void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16, int sampleRateHz) {
        }
    }
}
