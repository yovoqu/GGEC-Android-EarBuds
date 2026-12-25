package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.port.Subscription;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.Objects;

/**
 * 文本对话页 ViewModel：仅依赖窄端口 {@link AgentTextChatPort}，对实时语音与外设通道零感知。
 */
public final class AiChatViewModel extends ViewModel {

    private final AgentTextChatPort textChatPort;
    private final AiChatUiMapper mapper;

    private final MutableLiveData<AiChatUiState> uiState = new MutableLiveData<>(AiChatUiState.empty());
    private final OneShotLiveData<AiChatEvent> events = new OneShotLiveData<>();
    private final ReasoningOverrides reasoningOverrides = new ReasoningOverrides();
    private final Subscription subscription;

    private volatile AgentTextView latest;
    private String draft = "";

    public AiChatViewModel(@NonNull AgentTextChatPort textChatPort, @NonNull AiChatUiMapper mapper) {
        this.textChatPort = Objects.requireNonNull(textChatPort, "textChatPort");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.latest = textChatPort.textChatSnapshot().activeText();
        this.subscription = textChatPort.observeTextChat(this::onSnapshot);
        textChatPort.startTextChat();
    }

    @NonNull
    public LiveData<AiChatUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<AiChatEvent> events() {
        return events;
    }

    @NonNull
    public String draft() {
        return draft;
    }

    public void setDraft(@NonNull String draft) {
        this.draft = draft;
    }

    public void send(@NonNull String text) {
        textChatPort.sendTextMessage(text);
    }

    public void stop() {
        textChatPort.stopTextGeneration();
    }

    public void regenerate() {
        textChatPort.regenerateText();
    }

    public void continueGeneration() {
        textChatPort.continueTextGeneration();
    }

    public void editAndResend(@NonNull String messageId, @NonNull String newText) {
        textChatPort.editAndResendText(messageId, newText);
    }

    public void deleteMessage(@NonNull String messageId) {
        textChatPort.deleteTextMessage(messageId);
    }

    public void newConversation() {
        draft = "";
        textChatPort.newTextConversation();
    }

    public void openConversation(@NonNull String conversationId) {
        textChatPort.openTextConversation(conversationId);
    }

    public void toggleReasoning(@NonNull String messageId) {
        AiChatUiState current = uiState.getValue();
        if (current == null) {
            return;
        }
        for (AiMessageUi message : current.messages()) {
            if (message.id().equals(messageId)) {
                reasoningOverrides.toggle(messageId, !message.reasoningExpanded());
                uiState.setValue(mapper.map(latest, reasoningOverrides.values()));
                return;
            }
        }
    }

    private void onSnapshot(@NonNull AgentTextChatSnapshot snapshot) {
        AgentTextView text = snapshot.activeText();
        latest = text;
        AiChatUiState next = mapper.map(text, reasoningOverrides.values());
        if (Objects.equals(uiState.getValue(), next)) {
            return;
        }
        uiState.postValue(next);
    }

    @Override
    protected void onCleared() {
        subscription.cancel();
    }
}
