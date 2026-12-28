package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.ModelRoutingApi;
import com.yovo.biz_agent.model.model.ModelCandidate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 包私有平台控制协作者：实现 {@link AgentControlPort}（动态模型查询、全局 AI 开关与网络态同步）。
 */
final class AgentControlBridge implements AgentControlPort {

    private final ModelRoutingApi models;
    private final GovernanceApi governance;
    private final List<AgentEndpointPort> endpoints;
    private final CopyOnWriteArrayList<Consumer<Boolean>> globalEnableObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> deviceSwitchObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> wearableProfileObservers = new CopyOnWriteArrayList<>();
    private volatile boolean lastDeviceSwitchAvailable;
    private volatile boolean lastWearableProfileConnected;

    AgentControlBridge(
            @NonNull ModelRoutingApi models,
            @NonNull GovernanceApi governance,
            @NonNull List<AgentEndpointPort> endpoints) {
        this.models = Objects.requireNonNull(models, "models");
        this.governance = Objects.requireNonNull(governance, "governance");
        this.endpoints = List.copyOf(Objects.requireNonNull(endpoints, "endpoints"));
    }

    void clear() {
        globalEnableObservers.clear();
        deviceSwitchObservers.clear();
        wearableProfileObservers.clear();
    }

    @NonNull
    @Override
    public List<AgentModelOption> compatibleVoiceModels() {
        List<ModelCandidate> candidates = models.compatibleModelsFor(YoBotAgentPlugin.AGENT_ID);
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
        notifyEnableListeners(enabled);
    }

    void syncGlobalEnabledFromEndpoint(boolean enabled) {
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
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected() && endpoint.supportsDeviceAiSwitch()) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    @Override
    public Subscription observeDeviceAiSwitchAvailable(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        deviceSwitchObservers.addIfAbsent(listener);
        boolean available = supportsDeviceAiSwitch();
        lastDeviceSwitchAvailable = available;
        listener.accept(available);
        return () -> deviceSwitchObservers.remove(listener);
    }

    @Override
    public boolean isWearableCompanionConnected() {
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected() && endpoint.dispatchProfile().retainAmbientOnUiRelease()) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    @Override
    public Subscription observeWearableProfileConnected(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        wearableProfileObservers.addIfAbsent(listener);
        boolean connected = isWearableCompanionConnected();
        lastWearableProfileConnected = connected;
        listener.accept(connected);
        return () -> wearableProfileObservers.remove(listener);
    }

    void notifyDeviceSwitchAvailabilityChanged() {
        boolean available = supportsDeviceAiSwitch();
        if (available != lastDeviceSwitchAvailable) {
            lastDeviceSwitchAvailable = available;
            for (Consumer<Boolean> listener : deviceSwitchObservers) {
                listener.accept(available);
            }
        }
        boolean wearableConnected = isWearableCompanionConnected();
        if (wearableConnected != lastWearableProfileConnected) {
            lastWearableProfileConnected = wearableConnected;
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

    private void notifyEnableListeners(boolean enabled) {
        for (Consumer<Boolean> listener : globalEnableObservers) {
            listener.accept(enabled);
        }
    }
}
