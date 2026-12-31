package com.ggec.iot.testing.ai;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** 纯内存 ISP Agent 端口测试替身（分别实现 Realtime / TextChat / Control 三个窄端口）。 */
public final class FakeAgentPorts implements AgentRealtimePort, AgentTextChatPort, AgentControlPort {

    public final List<String> log = new ArrayList<>();
    private final CopyOnWriteArrayList<Consumer<AgentRealtimeSnapshot>> rtObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<AgentTextChatSnapshot>> textObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> globalEnableObservers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> deviceSwitchObservers = new CopyOnWriteArrayList<>();
    private boolean deviceAiSwitchAvailable;

    private AgentRealtimeSnapshot realtimeSnapshot = AgentRealtimeSnapshot.INITIAL;
    private AgentTextChatSnapshot textSnapshot = AgentTextChatSnapshot.INITIAL;
    private List<AgentModelOption> voiceModels = List.of();
    private boolean globalEnabled = true;
    private boolean externalAudioAvailable;

    public void setRealtimeSnapshot(@NonNull AgentRealtimeSnapshot next) {
        this.realtimeSnapshot = next;
        for (Consumer<AgentRealtimeSnapshot> obs : rtObservers) {
            obs.accept(next);
        }
    }

    public void setTextChatSnapshot(@NonNull AgentTextChatSnapshot next) {
        this.textSnapshot = next;
        for (Consumer<AgentTextChatSnapshot> obs : textObservers) {
            obs.accept(next);
        }
    }

    public void setCompatibleVoiceModels(@NonNull List<AgentModelOption> models) {
        this.voiceModels = List.copyOf(models);
    }

    public void setExternalAudioAvailable(boolean available) {
        this.externalAudioAvailable = available;
    }

    @Override
    public void openOrAttachVoiceCall(@NonNull VoiceTurnPolicy turnPolicy) {
        log.add("openOrAttachVoiceCall:" + turnPolicy.name());
    }

    @Override
    public void releaseVoiceCallUi() {
        log.add("releaseVoiceCallUi");
    }

    @Override
    public void hangUpVoiceCall() {
        log.add("hangUpVoiceCall");
    }

    @Override
    public void setVoiceMuted(boolean muted) {
        log.add("setVoiceMuted:" + muted);
    }

    @Override
    public void setVoiceTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
        log.add("setVoiceTurnPolicy:" + turnPolicy.name());
    }

    @Override
    public void interruptVoice() {
        log.add("interruptVoice");
    }

    @Override
    public void commitVoiceTurn() {
        log.add("commitVoiceTurn");
    }

    @Override
    public void beginInstantMessage() {
        log.add("beginInstantMessage");
    }

    @Override
    public void commitInstantMessage() {
        log.add("commitInstantMessage");
    }

    @Override
    public void cancelInstantMessage() {
        log.add("cancelInstantMessage");
    }

    @Override
    public void sendVoiceText(@NonNull String text) {
        log.add("sendVoiceText:" + text);
    }

    @Override
    public void setAudioInputSource(@NonNull AiAudioInputSource source) {
        log.add("setAudioInputSource:" + source.name());
    }

    @Override
    public boolean canUseExternalDeviceAudio() {
        return externalAudioAvailable;
    }

    @NonNull
    @Override
    public AgentRealtimeSnapshot realtimeSnapshot() {
        return realtimeSnapshot;
    }

    @NonNull
    @Override
    public Subscription observeRealtime(@NonNull Consumer<AgentRealtimeSnapshot> observer) {
        rtObservers.add(observer);
        observer.accept(realtimeSnapshot);
        return () -> rtObservers.remove(observer);
    }

    @Override
    public void startTextChat() {
        log.add("startTextChat");
    }

    @Override
    public void sendTextMessage(@NonNull String text) {
        log.add("sendText:" + text);
    }

    @Override
    public void stopTextGeneration() {
        log.add("stopText");
    }

    @Override
    public void regenerateText() {
        log.add("regenerateText");
    }

    @Override
    public void continueTextGeneration() {
        log.add("continueText");
    }

    @Override
    public void editAndResendText(@NonNull String messageId, @NonNull String newText) {
        log.add("editText:" + messageId + ":" + newText);
    }

    @Override
    public void deleteTextMessage(@NonNull String messageId) {
        log.add("deleteMessage:" + messageId);
    }

    @Override
    public void newTextConversation() {
        log.add("newTextConversation");
    }

    @Override
    public void openTextConversation(@NonNull String conversationId) {
        log.add("openTextConversation:" + conversationId);
    }

    @Override
    public void renameTextConversation(@NonNull String conversationId, @NonNull String title) {
        log.add("renameTextConversation:" + conversationId + ":" + title);
    }

    @Override
    public void deleteTextConversation(@NonNull String conversationId) {
        log.add("deleteTextConversation:" + conversationId);
    }

    @Override
    public void clearAllTextConversations() {
        log.add("clearAllTextConversations");
    }

    @Override
    public void refreshHistory() {
        log.add("refreshHistory");
    }

    @NonNull
    @Override
    public AgentTextChatSnapshot textChatSnapshot() {
        return textSnapshot;
    }

    @NonNull
    @Override
    public Subscription observeTextChat(@NonNull Consumer<AgentTextChatSnapshot> observer) {
        textObservers.add(observer);
        observer.accept(textSnapshot);
        return () -> textObservers.remove(observer);
    }

    @NonNull
    @Override
    public List<AgentModelOption> compatibleVoiceModels() {
        return voiceModels;
    }

    @Override
    public boolean isGlobalEnabled() {
        return globalEnabled;
    }

    @Override
    public void setGlobalEnabled(boolean enabled) {
        this.globalEnabled = enabled;
        log.add("setGlobalEnabled:" + enabled);
        for (Consumer<Boolean> obs : globalEnableObservers) {
            obs.accept(enabled);
        }
    }

    @Override
    public void refreshGlobalEnable() {
        log.add("refreshGlobalEnable");
    }

    @Override
    public boolean supportsDeviceAiSwitch() {
        return deviceAiSwitchAvailable;
    }

    public void setDeviceAiSwitchAvailable(boolean available) {
        this.deviceAiSwitchAvailable = available;
        for (Consumer<Boolean> obs : deviceSwitchObservers) {
            obs.accept(available);
        }
    }

    @NonNull
    @Override
    public Subscription observeDeviceAiSwitchAvailable(@NonNull Consumer<Boolean> listener) {
        deviceSwitchObservers.add(listener);
        listener.accept(deviceAiSwitchAvailable);
        return () -> deviceSwitchObservers.remove(listener);
    }

    @Override
    public void setNetworkAvailable(boolean online) {
        log.add("setNetworkAvailable:" + online);
    }

    @NonNull
    @Override
    public Subscription observeGlobalEnable(@NonNull Consumer<Boolean> listener) {
        globalEnableObservers.add(listener);
        listener.accept(globalEnabled);
        return () -> globalEnableObservers.remove(listener);
    }
}
