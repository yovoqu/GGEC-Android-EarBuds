package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.yovo.biz_agent.agents.companion.ProactiveCompanionPlugin;
import com.yovo.biz_agent.agents.voice.VoiceDialogPlugin;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.HandoffOptions;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 包私有实时会话与外设数据源协作者：
 * 实现 {@link AgentRealtimePort} 与 {@link DeviceSignalBridgePort}，负责全屏通话与悬浮球零断连热交接。
 */
final class RealtimeSessionBridge implements AgentRealtimePort, DeviceSignalBridgePort {

    private final RealtimeChannelApi realtimeApi;
    private final GovernanceApi governanceApi;
    private final AgentMediaBridge mediaBridge;
    private final DeviceToolRegistrar toolRegistrar;
    private final AgentControlBridge controlBridge;
    private final List<DeviceAiPort> devicePorts;

    private final CopyOnWriteArrayList<Consumer<AgentRealtimeSnapshot>> observers = new CopyOnWriteArrayList<>();
    private volatile AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    @Nullable
    private volatile DeviceAiPort activeAmbientDevice;
    private volatile boolean ambientStreamActive;
    private volatile boolean fullScreenVoiceAttached;
    private volatile AiAudioInputSource selectedInputSource = AiAudioInputSource.BLUETOOTH_DEVICE;

    RealtimeSessionBridge(
            @NonNull RealtimeChannelApi realtimeApi,
            @NonNull GovernanceApi governanceApi,
            @NonNull AgentMediaBridge mediaBridge,
            @NonNull DeviceToolRegistrar toolRegistrar,
            @NonNull AgentControlBridge controlBridge,
            @NonNull List<DeviceAiPort> devicePorts) {
        this.realtimeApi = Objects.requireNonNull(realtimeApi, "realtimeApi");
        this.governanceApi = Objects.requireNonNull(governanceApi, "governanceApi");
        this.mediaBridge = Objects.requireNonNull(mediaBridge, "mediaBridge");
        this.toolRegistrar = Objects.requireNonNull(toolRegistrar, "toolRegistrar");
        this.controlBridge = Objects.requireNonNull(controlBridge, "controlBridge");
        this.devicePorts = List.copyOf(Objects.requireNonNull(devicePorts, "devicePorts"));
    }

    void onRuntimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        AgentRealtimeSnapshot mapped = AgentValueMapper.mapRealtimeSnapshot(raw);
        latestSnapshot = mapped;
        for (Consumer<AgentRealtimeSnapshot> obs : observers) {
            obs.accept(mapped);
        }
    }

    void clear() {
        observers.clear();
        toolRegistrar.clear();
    }

    @Override
    public void openOrAttachVoiceCall(@NonNull VoiceDuplex duplex) {
        fullScreenVoiceAttached = true;
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            realtimeApi.handoff(
                    raw.activeRealtimeSession().sessionId(),
                    VoiceDialogPlugin.AGENT_ID,
                    HandoffOptions.preserveWithDuplex(AgentValueMapper.toSdkDuplex(duplex)));
            return;
        }
        DeviceAiPort privatePort = findConnectedPrivateStreamPort();
        boolean useDeviceStream = privatePort != null && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE;
        AudioInputStream audioIn = useDeviceStream
                ? mediaBridge.wrapDeviceAudioStream(privatePort)
                : mediaBridge.wrapPhoneMicStream();
        VisualInputStream visualIn = (privatePort != null && privatePort.isAvVideoEnabled())
                ? mediaBridge.wrapDeviceVisualStream(privatePort) : null;
        if (privatePort != null) {
            toolRegistrar.bindToolsFor(privatePort);
            if (useDeviceStream && !privatePort.isAvStreamActive()) {
                privatePort.startAppStream();
            }
        }
        AudioOutputProfile profile = useDeviceStream
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        AudioOutputSink sink = mediaBridge.wrapAudioPlayback(useDeviceStream);
        realtimeApi.open(new RealtimeSessionRequest(
                VoiceDialogPlugin.AGENT_ID,
                null,
                audioIn,
                visualIn,
                sink,
                profile,
                AgentValueMapper.toSdkDuplex(duplex),
                null,
                false,
                false));
    }

    @Override
    public void releaseVoiceCallUi() {
        fullScreenVoiceAttached = false;
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() == null || !raw.activeRealtimeSession().isRunning()) {
            return;
        }
        if (ambientStreamActive && activeAmbientDevice != null && activeAmbientDevice.isConnected()) {
            realtimeApi.handoff(
                    raw.activeRealtimeSession().sessionId(),
                    ProactiveCompanionPlugin.AGENT_ID,
                    HandoffOptions.PRESERVE_STREAMS);
        } else {
            hangUpVoiceCall();
        }
    }

    @Override
    public void hangUpVoiceCall() {
        fullScreenVoiceAttached = false;
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null) {
            realtimeApi.close(raw.activeRealtimeSession().sessionId());
        }
        DeviceAiPort privatePort = findConnectedPrivateStreamPort();
        if (privatePort != null && !ambientStreamActive) {
            privatePort.stopAppStream();
        }
    }

    @Override
    public void setVoiceMuted(boolean muted) {
        sendSignal(new SessionSignal.SetMuted(muted));
    }

    @Override
    public void setVoiceDuplex(@NonNull VoiceDuplex duplex) {
        sendSignal(new SessionSignal.SetDuplex(AgentValueMapper.toSdkDuplex(duplex)));
    }

    @Override
    public void interruptVoice() {
        sendSignal(new SessionSignal.Interrupt());
    }

    @Override
    public void commitVoiceTurn() {
        sendSignal(new SessionSignal.CommitTurn(null));
    }

    @Override
    public void sendVoiceText(@NonNull String text) {
        sendSignal(new SessionSignal.SubmitText(text));
    }

    @Override
    public void setAudioInputSource(@NonNull AiAudioInputSource source) {
        selectedInputSource = source;
        if (source == AiAudioInputSource.MUTED) {
            setVoiceMuted(true);
            return;
        }
        setVoiceMuted(false);
        DeviceAiPort privatePort = findConnectedPrivateStreamPort();
        AudioInputStream next = (source == AiAudioInputSource.BLUETOOTH_DEVICE && privatePort != null)
                ? mediaBridge.wrapDeviceAudioStream(privatePort)
                : mediaBridge.wrapPhoneMicStream();
        sendSignal(new SessionSignal.AttachAudioStream(next));
    }

    @Override
    public boolean canUseExternalDeviceAudio() {
        return findConnectedPrivateStreamPort() != null;
    }

    @NonNull
    @Override
    public AgentRealtimeSnapshot realtimeSnapshot() {
        return latestSnapshot;
    }

    @NonNull
    @Override
    public Subscription observeRealtime(@NonNull Consumer<AgentRealtimeSnapshot> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        observer.accept(latestSnapshot);
        return () -> observers.remove(observer);
    }

    // ---- DeviceSignalBridgePort ----

    @Override
    public void onDeviceAmbientStreamChanged(@NonNull DeviceAiPort port, boolean active, boolean hasVideo) {
        if (active) {
            activeAmbientDevice = port;
            ambientStreamActive = true;
            toolRegistrar.bindToolsFor(port);
            if (!governanceApi.isGlobalEnabled()) {
                return;
            }
            AgentRuntimeSnapshot raw = governanceApi.snapshot();
            if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
                if (hasVideo) {
                    sendSignal(new SessionSignal.AttachVisualStream(mediaBridge.wrapDeviceVisualStream(port)));
                } else {
                    sendSignal(new SessionSignal.DetachVisualStream("device_visual"));
                }
                return;
            }
            realtimeApi.open(new RealtimeSessionRequest(
                    ProactiveCompanionPlugin.AGENT_ID,
                    null,
                    mediaBridge.wrapDeviceAudioStream(port),
                    hasVideo ? mediaBridge.wrapDeviceVisualStream(port) : null,
                    mediaBridge.wrapAudioPlayback(true),
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentDuplex.HALF_DUPLEX,
                    null,
                    false,
                    true));
        } else {
            ambientStreamActive = false;
            if (!fullScreenVoiceAttached) {
                AgentRuntimeSnapshot raw = governanceApi.snapshot();
                if (raw.activeRealtimeSession() != null) {
                    realtimeApi.close(raw.activeRealtimeSession().sessionId());
                }
            } else {
                sendSignal(new SessionSignal.DetachVisualStream("device_visual"));
            }
        }
    }

    @Override
    public void onDeviceDirectTurnStarted(@NonNull DeviceAiPort port) {
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        toolRegistrar.bindToolsFor(port);
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            sendSignal(new SessionSignal.BeginExplicitTurn());
            return;
        }
        realtimeApi.open(new RealtimeSessionRequest(
                VoiceDialogPlugin.AGENT_ID,
                null,
                mediaBridge.wrapDeviceAudioStream(port),
                null,
                mediaBridge.wrapAudioPlayback(true),
                AudioOutputProfile.MEDIA_STREAM,
                AgentDuplex.HALF_DUPLEX,
                null,
                true,
                false));
    }

    @Override
    public void onDeviceDirectTurnEnded(@NonNull DeviceAiPort port) {
        boolean shouldAutoClose = !ambientStreamActive && !fullScreenVoiceAttached;
        sendSignal(new SessionSignal.EndExplicitTurn(shouldAutoClose));
    }

    @Override
    public void onDeviceDisconnected(@NonNull DeviceAiPort port) {
        if (activeAmbientDevice == port) {
            activeAmbientDevice = null;
        }
        ambientStreamActive = false;
        toolRegistrar.clear();
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && !fullScreenVoiceAttached) {
            realtimeApi.close(raw.activeRealtimeSession().sessionId());
        }
    }

    @Override
    public void syncGlobalEnabledFromDevice(boolean enabled) {
        controlBridge.syncGlobalEnabledFromDevice(enabled);
    }

    private void sendSignal(@NonNull SessionSignal signal) {
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null) {
            realtimeApi.sendSignal(raw.activeRealtimeSession().sessionId(), signal);
        }
    }

    @Nullable
    private DeviceAiPort findConnectedPrivateStreamPort() {
        for (DeviceAiPort port : devicePorts) {
            if (port.isConnected() && port.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
                return port;
            }
        }
        return null;
    }
}
