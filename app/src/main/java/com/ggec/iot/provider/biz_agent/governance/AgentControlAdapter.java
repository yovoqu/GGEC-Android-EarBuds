package com.ggec.iot.provider.biz_agent.governance;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentApprovalDecision;
import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentMcpServerInfo;
import com.ggec.iot.domain.ai.agent.AgentMemoryEntry;
import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentSkillInfo;
import com.ggec.iot.domain.ai.agent.AgentTraceSpan;
import com.ggec.iot.domain.ai.agent.AiProactiveNotification;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.provider.biz_agent.catalog.AgentValueMapper;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.McpApi;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.api.ModelRoutingApi;
import com.yovo.biz_agent.api.RunApi;
import com.yovo.biz_agent.api.SkillApi;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 平台治理与可观测薄适配器（线程安全）：
 * <ul>
 *   <li>接收 {@link GovernanceApi} 快照同步全局开关与 {@link AgentPendingApproval} 审批队列；</li>
 *   <li>透出 HITL 审批裁决（{@code ALLOW_ONCE / ALLOW_SESSION / DENY_ONCE / DENY_ALWAYS} + 参数修订）；</li>
 *   <li>统一暴露 {@link MemoryApi}、{@link SkillApi}、{@link McpApi} 与追踪 Span 只读/写控制面。</li>
 * </ul>
 */
public final class AgentControlAdapter implements AgentControlPort {

    private final ModelRoutingApi models;
    private final GovernanceApi governance;
    private final RunApi runs;
    private final MemoryApi memory;
    private final SkillApi skills;
    private final McpApi mcp;
    private final String primaryAgentId;
    private final List<AgentEndpointPort> endpoints;

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<Consumer<Boolean>> globalEnableObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> deviceSwitchObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> wearableProfileObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<List<AgentPendingApproval>>> approvalObservers =
            new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<AiProactiveNotification>> proactiveNotificationObservers =
            new CopyOnWriteArrayList<>();

    private volatile boolean lastGlobalEnabled;
    private volatile boolean lastDeviceSwitchAvailable;
    private volatile boolean lastWearableProfileConnected;
    private volatile List<AgentPendingApproval> latestApprovals = List.of();

    public AgentControlAdapter(
            @NonNull ModelRoutingApi models,
            @NonNull GovernanceApi governance,
            @NonNull RunApi runs,
            @NonNull MemoryApi memory,
            @NonNull SkillApi skills,
            @NonNull McpApi mcp,
            @NonNull String primaryAgentId,
            @NonNull List<AgentEndpointPort> endpoints) {
        this.models = Objects.requireNonNull(models, "models");
        this.governance = Objects.requireNonNull(governance, "governance");
        this.runs = Objects.requireNonNull(runs, "runs");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.skills = Objects.requireNonNull(skills, "skills");
        this.mcp = Objects.requireNonNull(mcp, "mcp");
        this.primaryAgentId = Objects.requireNonNull(primaryAgentId, "primaryAgentId");
        this.endpoints = List.copyOf(Objects.requireNonNull(endpoints, "endpoints"));
        this.lastGlobalEnabled = governance.isGlobalEnabled();
        this.lastDeviceSwitchAvailable = computeDeviceSwitchAvailable();
        this.lastWearableProfileConnected = computeWearableCompanionConnected();
    }

    /** 由平台 {@code governance.observe} 回调驱动，线程安全同步全局开关与待审批队列。 */
    public void onRuntimeSnapshot(@NonNull AgentRuntimeSnapshot snapshot) {
        boolean notifyEnable = false;
        boolean nextEnable = snapshot.globalEnabled();
        List<AgentPendingApproval> nextApprovals = AgentValueMapper.mapPendingApprovals(snapshot.pendingApprovals());
        boolean notifyApprovals = false;

        synchronized (stateLock) {
            if (nextEnable != lastGlobalEnabled) {
                lastGlobalEnabled = nextEnable;
                notifyEnable = true;
            }
            if (!Objects.equals(latestApprovals, nextApprovals)) {
                latestApprovals = nextApprovals;
                notifyApprovals = true;
            }
        }
        if (notifyEnable) {
            notifyEnableListeners(nextEnable);
        }
        if (notifyApprovals) {
            for (Consumer<List<AgentPendingApproval>> observer : approvalObservers) {
                observer.accept(nextApprovals);
            }
        }
    }

    public void clear() {
        globalEnableObservers.clear();
        deviceSwitchObservers.clear();
        wearableProfileObservers.clear();
        approvalObservers.clear();
        proactiveNotificationObservers.clear();
    }

    /** 接收平台主动陪伴触达事件并翻译为领域 {@link AiProactiveNotification} 广播给观察者。 */
    public void onProactiveDeliveryEvent(@NonNull ProactiveDeliveryEvent event) {
        Objects.requireNonNull(event, "event");
        AiCompanionPreferences.HelpDomain domain = mapHelpDomain(event.domain());
        if (domain == null) {
            return;
        }
        EnumSet<AiCompanionPreferences.DeliveryChannel> channels =
                EnumSet.noneOf(AiCompanionPreferences.DeliveryChannel.class);
        for (ProactiveDeliveryChannel ch : event.targetChannels()) {
            channels.add(mapDeliveryChannel(ch));
        }
        AiProactiveNotification notification = new AiProactiveNotification(
                event.eventId(),
                domain,
                event.urgency(),
                event.sceneSummary(),
                event.helpIntent(),
                event.composedMessage(),
                channels,
                event.triggerImageBytes(),
                event.triggerImageMimeType(),
                event.createdAtMs());
        for (Consumer<AiProactiveNotification> observer : proactiveNotificationObservers) {
            observer.accept(notification);
        }
    }

    @NonNull
    @Override
    public Subscription observeProactiveNotifications(
            @NonNull Consumer<AiProactiveNotification> listener) {
        Objects.requireNonNull(listener, "listener");
        proactiveNotificationObservers.addIfAbsent(listener);
        return () -> proactiveNotificationObservers.remove(listener);
    }

    @Nullable
    private static AiCompanionPreferences.HelpDomain mapHelpDomain(@NonNull ProactiveHelpDomain domain) {
        return switch (domain) {
            case SAFETY_ERROR -> AiCompanionPreferences.HelpDomain.SAFETY_ERROR;
            case ENVIRONMENT_OBJECT -> AiCompanionPreferences.HelpDomain.ENVIRONMENT_OBJECT;
            case LIFE_EFFICIENCY -> AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY;
            case EMOTIONAL_COMPANION -> AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION;
            case NONE -> null;
        };
    }

    @NonNull
    private static AiCompanionPreferences.DeliveryChannel mapDeliveryChannel(
            @NonNull ProactiveDeliveryChannel channel) {
        return switch (channel) {
            case VOICE_WHISPER -> AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER;
            case CHAT_TIMELINE_CARD -> AiCompanionPreferences.DeliveryChannel.CHAT_TIMELINE_CARD;
            case AMBIENT_MICRO_BUBBLE -> AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE;
            case SYSTEM_NOTIFICATION -> AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION;
        };
    }

    @NonNull
    @Override
    public List<AgentModelOption> compatibleVoiceModels() {
        List<ModelCandidate> candidates = models.compatibleModelsFor(primaryAgentId);
        List<AgentModelOption> out = new ArrayList<>(candidates.size());
        for (ModelCandidate c : candidates) {
            out.add(AgentValueMapper.mapModelOption(c));
        }
        return List.copyOf(out);
    }

    @Override
    public boolean isGlobalEnabled() {
        return governance.isGlobalEnabled();
    }

    @Override
    public void setGlobalEnabled(boolean enabled) {
        governance.setGlobalEnabled(enabled);
        for (AgentEndpointPort endpoint : endpoints) {
            endpoint.syncHostAiEnable(enabled);
        }
        updateAndNotifyGlobalEnabled(enabled);
    }

    public void syncGlobalEnabledFromEndpoint(boolean enabled) {
        boolean changed;
        synchronized (stateLock) {
            changed = (enabled != lastGlobalEnabled);
            if (changed) {
                lastGlobalEnabled = enabled;
            }
        }
        if (!changed) {
            return;
        }
        governance.setGlobalEnabled(enabled);
        notifyEnableListeners(enabled);
    }

    @Override
    public void refreshGlobalEnable() {
        notifyDeviceSwitchAvailabilityChanged();
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected()) {
                endpoint.refreshEndpointAiEnable();
            }
        }
    }

    @Override
    public boolean supportsDeviceAiSwitch() {
        return computeDeviceSwitchAvailable();
    }

    @NonNull
    @Override
    public Subscription observeDeviceAiSwitchAvailable(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        deviceSwitchObservers.addIfAbsent(listener);
        boolean available = computeDeviceSwitchAvailable();
        synchronized (stateLock) {
            lastDeviceSwitchAvailable = available;
        }
        listener.accept(available);
        return () -> deviceSwitchObservers.remove(listener);
    }

    @Override
    public boolean isWearableCompanionConnected() {
        return computeWearableCompanionConnected();
    }

    @NonNull
    @Override
    public Subscription observeWearableProfileConnected(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        wearableProfileObservers.addIfAbsent(listener);
        boolean connected = computeWearableCompanionConnected();
        synchronized (stateLock) {
            lastWearableProfileConnected = connected;
        }
        listener.accept(connected);
        return () -> wearableProfileObservers.remove(listener);
    }

    public void notifyDeviceSwitchAvailabilityChanged() {
        boolean available = computeDeviceSwitchAvailable();
        boolean wearableConnected = computeWearableCompanionConnected();
        boolean notifySwitch;
        boolean notifyWearable;
        synchronized (stateLock) {
            notifySwitch = available != lastDeviceSwitchAvailable;
            if (notifySwitch) {
                lastDeviceSwitchAvailable = available;
            }
            notifyWearable = wearableConnected != lastWearableProfileConnected;
            if (notifyWearable) {
                lastWearableProfileConnected = wearableConnected;
            }
        }
        if (notifySwitch) {
            for (Consumer<Boolean> listener : deviceSwitchObservers) {
                listener.accept(available);
            }
        }
        if (notifyWearable) {
            for (Consumer<Boolean> listener : wearableProfileObservers) {
                listener.accept(wearableConnected);
            }
        }
    }

    @Override
    public void setNetworkAvailable(boolean online) {
        governance.setNetworkAvailable(online);
        for (AgentEndpointPort endpoint : endpoints) {
            endpoint.syncHostNetworkState(online);
        }
    }

    @NonNull
    @Override
    public Subscription observeGlobalEnable(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        globalEnableObservers.addIfAbsent(listener);
        listener.accept(isGlobalEnabled());
        return () -> globalEnableObservers.remove(listener);
    }

    // ---- HITL 人工审批 ----

    @NonNull
    @Override
    public List<AgentPendingApproval> pendingApprovals() {
        return latestApprovals;
    }

    @NonNull
    @Override
    public Subscription observePendingApprovals(@NonNull Consumer<List<AgentPendingApproval>> listener) {
        Objects.requireNonNull(listener, "listener");
        approvalObservers.addIfAbsent(listener);
        listener.accept(latestApprovals);
        return () -> approvalObservers.remove(listener);
    }

    @Override
    public boolean resolveApproval(
            @NonNull String runId,
            @NonNull String approvalId,
            @NonNull AgentApprovalDecision decision,
            @Nullable String editedArgumentsJson,
            @Nullable String reason) {
        ApprovalDecisionKind kind = switch (decision) {
            case ALLOW_ONCE -> ApprovalDecisionKind.ALLOW_ONCE;
            case ALLOW_SESSION -> ApprovalDecisionKind.ALLOW_SESSION;
            case DENY_ONCE -> ApprovalDecisionKind.DENY_ONCE;
            case DENY_ALWAYS -> ApprovalDecisionKind.DENY_ALWAYS;
        };
        ApprovalResolution resolution;
        if (kind.isApproved() && editedArgumentsJson != null && !editedArgumentsJson.isBlank()) {
            resolution = ApprovalResolution.allowWithEditedArguments(approvalId, kind, editedArgumentsJson);
        } else {
            resolution = new ApprovalResolution(approvalId, kind, null, reason);
        }
        return runs.resolveApproval(runId, resolution);
    }

    // ---- MemoryApi 适配 ----

    @Override
    public boolean isMemoryEnabled() {
        return memory.isEnabled();
    }

    @Override
    public void setMemoryEnabled(boolean enabled) {
        memory.setEnabled(enabled);
    }

    @NonNull
    @Override
    public List<AgentMemoryEntry> searchMemory(@NonNull String query, int limit) {
        int safeLimit = Math.max(1, limit);
        List<MemoryHit> hits = memory.search(
                new MemoryQuery(query, null, Set.of(MemoryScope.GLOBAL), safeLimit, true));
        List<AgentMemoryEntry> out = new ArrayList<>(hits.size());
        for (MemoryHit hit : hits) {
            out.add(new AgentMemoryEntry(
                    hit.fact().id(),
                    hit.fact().content(),
                    hit.score(),
                    hit.fact().updatedAtMs()));
        }
        return List.copyOf(out);
    }

    @Override
    public int forgetMemoryByTopic(@NonNull String topic) {
        return memory.forgetByTopic(topic);
    }

    @Override
    public void compactMemory() {
        memory.compact();
    }

    @NonNull
    @Override
    public String exportMemoryReport() {
        return memory.exportMarkdownReport();
    }

    // ---- SkillApi 适配 ----

    @NonNull
    @Override
    public List<AgentSkillInfo> listSkills() {
        List<SkillInspectionRecord> records = skills.listAllInspections();
        List<AgentSkillInfo> out = new ArrayList<>(records.size());
        for (SkillInspectionRecord rec : records) {
            String description = rec.manifest() != null ? rec.manifest().description() : "";
            out.add(new AgentSkillInfo(
                    rec.skillName(),
                    description,
                    rec.sourceId(),
                    rec.state().name(),
                    rec.state().isDiscoverable()));
        }
        return List.copyOf(out);
    }

    @Override
    public void reloadSkills() {
        skills.reloadAll();
    }

    @Override
    public void setSkillEnabled(@NonNull String skillName, boolean enabled) {
        if (enabled) {
            skills.enableSkill(skillName);
        } else {
            skills.disableSkill(skillName);
        }
    }

    // ---- McpApi 适配 ----

    @NonNull
    @Override
    public List<AgentMcpServerInfo> listMcpServers() {
        List<McpServerSnapshot> snapshots = mcp.listServerSnapshots();
        List<AgentMcpServerInfo> out = new ArrayList<>(snapshots.size());
        for (McpServerSnapshot s : snapshots) {
            out.add(new AgentMcpServerInfo(
                    s.serverId(),
                    s.serverId(),
                    s.state().name(),
                    s.toolCount(),
                    s.resourceCount(),
                    s.lastError()));
        }
        return List.copyOf(out);
    }

    @Override
    public void connectMcpServer(@NonNull String serverId) {
        mcp.connect(serverId);
    }

    @Override
    public void disconnectMcpServer(@NonNull String serverId) {
        mcp.disconnect(serverId);
    }

    // ---- Activity View 追踪 ----

    @NonNull
    @Override
    public List<AgentTraceSpan> recentTraces() {
        List<AgentSpan> spans = governance.recentTraces();
        List<AgentTraceSpan> out = new ArrayList<>(spans.size());
        for (AgentSpan s : spans) {
            out.add(new AgentTraceSpan(
                    s.traceId(),
                    s.spanId(),
                    s.parentSpanId(),
                    s.name(),
                    s.startedAtMs(),
                    s.endedAtMs(),
                    s.durationMs(),
                    s.attributes(),
                    s.errorKind()));
        }
        return List.copyOf(out);
    }

    private boolean computeDeviceSwitchAvailable() {
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected() && endpoint.supportsDeviceAiSwitch()) {
                return true;
            }
        }
        return false;
    }

    private boolean computeWearableCompanionConnected() {
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected() && endpoint.dispatchProfile().retainAmbientOnUiRelease()) {
                return true;
            }
        }
        return false;
    }

    private void updateAndNotifyGlobalEnabled(boolean enabled) {
        boolean changed;
        synchronized (stateLock) {
            changed = (enabled != lastGlobalEnabled);
            lastGlobalEnabled = enabled;
        }
        if (changed) {
            notifyEnableListeners(enabled);
        }
    }

    private void notifyEnableListeners(boolean enabled) {
        for (Consumer<Boolean> listener : globalEnableObservers) {
            listener.accept(enabled);
        }
    }
}
