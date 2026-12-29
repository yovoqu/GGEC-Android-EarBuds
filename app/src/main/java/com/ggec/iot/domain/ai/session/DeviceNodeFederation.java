package com.ggec.iot.domain.ai.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 多设备节点联邦仲裁器（纯 Java）：
 * <ul>
 *   <li>支持多形态终端同时在线（如蓝牙耳机 + 多模态 AI 吊坠并存），绝不因后连节点覆盖先连节点；</li>
 *   <li>确定性主节点仲裁顺序：{@code 用户显式选择 > 当前主动触发节点 > 蓝牙通信耳机 > 私有流穿戴设备 > 本地手机}；</li>
 *   <li>聚合全部在线节点的工具并集（同名工具按仲裁优先级去重）；</li>
 *   <li>任一节点断连时计算平滑交接结果 {@link NodeHandoff}，供会话编排器执行零泄漏切换。</li>
 * </ul>
 */
public final class DeviceNodeFederation {

    public static final String LOCAL_PHONE_ENDPOINT_ID = "endpoint.local_phone";

    /** 节点断连或仲裁切换时的主节点交接摘要。 */
    public record NodeHandoff(
            @NonNull String changedEndpointId,
            @Nullable AgentEndpointPort previousPrimaryAudio,
            @Nullable AgentEndpointPort nextPrimaryAudio,
            @Nullable AgentEndpointPort previousPrimaryVision,
            @Nullable AgentEndpointPort nextPrimaryVision,
            @Nullable AgentEndpointPort previousPrimaryControl,
            @Nullable AgentEndpointPort nextPrimaryControl) {

        public boolean audioPrimaryChanged() {
            return !sameEndpointId(previousPrimaryAudio, nextPrimaryAudio);
        }

        public boolean visionPrimaryChanged() {
            return !sameEndpointId(previousPrimaryVision, nextPrimaryVision);
        }

        public boolean controlPrimaryChanged() {
            return !sameEndpointId(previousPrimaryControl, nextPrimaryControl);
        }

        private static boolean sameEndpointId(
                @Nullable AgentEndpointPort a,
                @Nullable AgentEndpointPort b) {
            if (a == b) {
                return true;
            }
            if (a == null || b == null) {
                return false;
            }
            return a.endpointId().equals(b.endpointId());
        }
    }

    private final Object lock = new Object();
    private final Map<String, AgentEndpointPort> registered = new LinkedHashMap<>();
    @Nullable
    private String userSelectedNodeId;
    @Nullable
    private String activeTriggerNodeId;
    @Nullable
    private AgentEndpointPort lastPrimaryAudio;
    @Nullable
    private AgentEndpointPort lastPrimaryVision;
    @Nullable
    private AgentEndpointPort lastPrimaryControl;

    public DeviceNodeFederation(@NonNull List<AgentEndpointPort> endpoints) {
        Objects.requireNonNull(endpoints, "endpoints");
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint != null) {
                registered.put(endpoint.endpointId(), endpoint);
            }
        }
        captureCurrentPrimariesLocked();
    }

    public void registerEndpoint(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        synchronized (lock) {
            registered.put(endpoint.endpointId(), endpoint);
            captureCurrentPrimariesLocked();
        }
    }

    @Nullable
    public AgentEndpointPort findById(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        synchronized (lock) {
            return registered.get(endpointId);
        }
    }

    @NonNull
    public List<AgentEndpointPort> allRegistered() {
        synchronized (lock) {
            return List.copyOf(registered.values());
        }
    }

    @NonNull
    public List<AgentEndpointPort> connectedNodes() {
        synchronized (lock) {
            List<AgentEndpointPort> connected = new ArrayList<>();
            for (AgentEndpointPort ep : registered.values()) {
                if (ep.isConnected()) {
                    connected.add(ep);
                }
            }
            connected.sort(priorityComparatorLocked());
            return List.copyOf(connected);
        }
    }

    @NonNull
    public NodeHandoff selectUserNode(@Nullable String endpointId) {
        synchronized (lock) {
            AgentEndpointPort prevAudio = lastPrimaryAudio;
            AgentEndpointPort prevVision = lastPrimaryVision;
            AgentEndpointPort prevControl = lastPrimaryControl;
            this.userSelectedNodeId = endpointId;
            return buildHandoffAndRecordLocked(
                    endpointId != null ? endpointId : LOCAL_PHONE_ENDPOINT_ID,
                    prevAudio, prevVision, prevControl);
        }
    }

    @NonNull
    public NodeHandoff markActiveTrigger(@Nullable String endpointId) {
        synchronized (lock) {
            AgentEndpointPort prevAudio = lastPrimaryAudio;
            AgentEndpointPort prevVision = lastPrimaryVision;
            AgentEndpointPort prevControl = lastPrimaryControl;
            this.activeTriggerNodeId = endpointId;
            return buildHandoffAndRecordLocked(
                    endpointId != null ? endpointId : LOCAL_PHONE_ENDPOINT_ID,
                    prevAudio, prevVision, prevControl);
        }
    }

    @NonNull
    public NodeHandoff onNodeConnected(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        synchronized (lock) {
            AgentEndpointPort prevAudio = lastPrimaryAudio;
            AgentEndpointPort prevVision = lastPrimaryVision;
            AgentEndpointPort prevControl = lastPrimaryControl;
            registered.put(endpoint.endpointId(), endpoint);
            return buildHandoffAndRecordLocked(
                    endpoint.endpointId(), prevAudio, prevVision, prevControl);
        }
    }

    @NonNull
    public NodeHandoff onNodeDisconnected(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        synchronized (lock) {
            AgentEndpointPort prevAudio = lastPrimaryAudio;
            AgentEndpointPort prevVision = lastPrimaryVision;
            AgentEndpointPort prevControl = lastPrimaryControl;
            if (endpointId.equals(activeTriggerNodeId)) {
                activeTriggerNodeId = null;
            }
            if (endpointId.equals(userSelectedNodeId)) {
                userSelectedNodeId = null;
            }
            return buildHandoffAndRecordLocked(
                    endpointId, prevAudio, prevVision, prevControl);
        }
    }

    private void captureCurrentPrimariesLocked() {
        lastPrimaryAudio = primaryAudioNodeLocked();
        lastPrimaryVision = primaryVisionNodeLocked();
        lastPrimaryControl = primaryControlNodeLocked();
    }

    @NonNull
    private NodeHandoff buildHandoffAndRecordLocked(
            @NonNull String changedEndpointId,
            @Nullable AgentEndpointPort prevAudio,
            @Nullable AgentEndpointPort prevVision,
            @Nullable AgentEndpointPort prevControl) {
        AgentEndpointPort nextAudio = primaryAudioNodeLocked();
        AgentEndpointPort nextVision = primaryVisionNodeLocked();
        AgentEndpointPort nextControl = primaryControlNodeLocked();
        lastPrimaryAudio = nextAudio;
        lastPrimaryVision = nextVision;
        lastPrimaryControl = nextControl;
        return new NodeHandoff(
                changedEndpointId,
                prevAudio, nextAudio,
                prevVision, nextVision,
                prevControl, nextControl);
    }

    @Nullable
    public AgentEndpointPort primaryAudioNode() {
        synchronized (lock) {
            return primaryAudioNodeLocked();
        }
    }

    @Nullable
    public AgentEndpointPort primaryVisionNode() {
        synchronized (lock) {
            return primaryVisionNodeLocked();
        }
    }

    @Nullable
    public AgentEndpointPort primaryControlNode() {
        synchronized (lock) {
            return primaryControlNodeLocked();
        }
    }

    @Nullable
    public AgentEndpointPort findConnectedPrivateStreamNode() {
        synchronized (lock) {
            List<AgentEndpointPort> connected = new ArrayList<>();
            for (AgentEndpointPort ep : registered.values()) {
                if (ep.isConnected()
                        && ep.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
                    connected.add(ep);
                }
            }
            if (connected.isEmpty()) {
                return null;
            }
            connected.sort(priorityComparatorLocked());
            return connected.get(0);
        }
    }

    /** 聚合全部已连接节点的工具并集（同名工具保留高优先级节点版本）。 */
    @NonNull
    public List<AiToolSpec> connectedToolUnion() {
        synchronized (lock) {
            Map<String, AiToolSpec> merged = new LinkedHashMap<>();
            List<AgentEndpointPort> ordered = new ArrayList<>();
            for (AgentEndpointPort ep : registered.values()) {
                if (ep.isConnected()) {
                    ordered.add(ep);
                }
            }
            ordered.sort(priorityComparatorLocked());
            for (AgentEndpointPort ep : ordered) {
                for (AiToolSpec tool : ep.tools()) {
                    merged.putIfAbsent(tool.name(), tool);
                }
            }
            return List.copyOf(merged.values());
        }
    }

    @Nullable
    public AgentEndpointPort primaryAmbientCapableNode() {
        synchronized (lock) {
            List<AgentEndpointPort> candidates = new ArrayList<>();
            for (AgentEndpointPort ep : registered.values()) {
                if (ep.isConnected() && ep.dispatchProfile().retainAmbientOnUiRelease()) {
                    candidates.add(ep);
                }
            }
            if (candidates.isEmpty()) {
                return null;
            }
            candidates.sort(priorityComparatorLocked());
            return candidates.get(0);
        }
    }

    @Nullable
    private AgentEndpointPort primaryAudioNodeLocked() {
        AgentEndpointPort best = null;
        int bestScore = Integer.MAX_VALUE;
        for (AgentEndpointPort ep : registered.values()) {
            if (!ep.isConnected()) {
                continue;
            }
            int score = scoreForPriorityLocked(ep);
            if (score < bestScore) {
                bestScore = score;
                best = ep;
            }
        }
        return best;
    }

    @Nullable
    private AgentEndpointPort primaryVisionNodeLocked() {
        AgentEndpointPort best = null;
        int bestScore = Integer.MAX_VALUE;
        for (AgentEndpointPort ep : registered.values()) {
            if (!ep.isConnected() || !ep.supportsVision()) {
                continue;
            }
            // 正在推送视觉帧的节点优先于仅声明视觉能力的节点。
            int base = ep.isVisualStreamActive() ? 0 : 100;
            int score = base + scoreForPriorityLocked(ep);
            if (score < bestScore) {
                bestScore = score;
                best = ep;
            }
        }
        return best;
    }

    @Nullable
    private AgentEndpointPort primaryControlNodeLocked() {
        AgentEndpointPort best = null;
        int bestScore = Integer.MAX_VALUE;
        for (AgentEndpointPort ep : registered.values()) {
            if (!ep.isConnected()) {
                continue;
            }
            if (!ep.supportsDeviceAiSwitch() && ep.tools().isEmpty()) {
                continue;
            }
            int base = ep.supportsDeviceAiSwitch() ? 0 : 100;
            int score = base + scoreForPriorityLocked(ep);
            if (score < bestScore) {
                bestScore = score;
                best = ep;
            }
        }
        return best;
    }

    private Comparator<AgentEndpointPort> priorityComparatorLocked() {
        return Comparator.comparingInt(this::scoreForPriorityLocked)
                .thenComparing(AgentEndpointPort::endpointId);
    }

    /**
     * 仲裁分值（越小优先级越高）：
     * 10 用户显式选择 &lt; 20 当前主动触发 &lt; 30 蓝牙通信耳机 &lt; 40 私有流穿戴 &lt; 50 本地手机 &lt; 60 其它。
     */
    private int scoreForPriorityLocked(@NonNull AgentEndpointPort ep) {
        String id = ep.endpointId();
        if (id.equals(userSelectedNodeId)) {
            return 10;
        }
        if (id.equals(activeTriggerNodeId)) {
            return 20;
        }
        if (ep.kind() == AgentEndpointPort.EndpointKind.AUDIO_EARBUDS
                || ep.audioTransportMode() == AiAudioTransportMode.SYSTEM_COMMUNICATION) {
            return 30;
        }
        if (ep.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM
                || ep.kind() == AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE) {
            return 40;
        }
        if (ep.kind() == AgentEndpointPort.EndpointKind.LOCAL_PHONE
                || LOCAL_PHONE_ENDPOINT_ID.equals(id)) {
            return 50;
        }
        return 60;
    }
}
