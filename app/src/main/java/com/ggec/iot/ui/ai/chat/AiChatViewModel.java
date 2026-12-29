package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.ai.agent.AgentApprovalDecision;
import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.port.Subscription;

import java.util.List;
import java.util.Objects;

/**
 * 文本对话页 ViewModel：
 * <ul>
 *   <li>草稿 {@code draft} 收口至不可变 {@link AiChatUiState} 单一真源；</li>
 *   <li>透出 HITL 待审批队列与裁决回调（支持 {@link AgentApprovalDecision} 及参数修订）；</li>
 *   <li>移除无消费方的死 {@code events} 字段。</li>
 * </ul>
 */
public final class AiChatViewModel extends ViewModel {

    private final AgentTextChatPort textChatPort;
    private final AgentControlPort controlPort;
    private final AiChatUiMapper mapper;

    private final MutableLiveData<AiChatUiState> uiState = new MutableLiveData<>(AiChatUiState.empty());
    private final ReasoningOverrides reasoningOverrides = new ReasoningOverrides();
    private final Subscription textSubscription;
    private final Subscription approvalSubscription;

    private volatile AgentTextView latest;
    private volatile List<AgentPendingApproval> latestApprovals = List.of();
    private volatile String currentDraft = "";

    public AiChatViewModel(
            @NonNull AgentTextChatPort textChatPort,
            @NonNull AgentControlPort controlPort,
            @NonNull AiChatUiMapper mapper) {
        this.textChatPort = Objects.requireNonNull(textChatPort, "textChatPort");
        this.controlPort = Objects.requireNonNull(controlPort, "controlPort");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        AgentTextChatSnapshot initial = textChatPort.textChatSnapshot();
        this.latest = initial.activeText();
        this.latestApprovals = initial.pendingApprovals();
        this.textSubscription = textChatPort.observeTextChat(this::onSnapshot);
        this.approvalSubscription = controlPort.observePendingApprovals(this::onPendingApprovals);
        textChatPort.startTextChat();
    }

    @NonNull
    public LiveData<AiChatUiState> uiState() {
        return uiState;
    }

    @NonNull
    public String draft() {
        return currentDraft;
    }

    public void setDraft(@NonNull String draft) {
        String safe = Objects.requireNonNull(draft, "draft");
        if (safe.equals(currentDraft)) {
            return;
        }
        currentDraft = safe;
        AiChatUiState current = uiState.getValue();
        if (current != null) {
            uiState.setValue(current.withDraft(safe));
        }
    }

    public void send(@NonNull String text) {
        currentDraft = "";
        AiChatUiState current = uiState.getValue();
        if (current != null && !current.draft().isEmpty()) {
            uiState.setValue(current.withDraft(""));
        }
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
        currentDraft = "";
        AiChatUiState current = uiState.getValue();
        if (current != null && !current.draft().isEmpty()) {
            uiState.setValue(current.withDraft(""));
        }
        textChatPort.newTextConversation();
    }

    public void openConversation(@NonNull String conversationId) {
        textChatPort.openTextConversation(conversationId);
    }

    public boolean resolveApproval(
            @NonNull String runId,
            @NonNull String approvalId,
            @NonNull AgentApprovalDecision decision,
            @Nullable String editedArgumentsJson,
            @Nullable String reason) {
        return controlPort.resolveApproval(runId, approvalId, decision, editedArgumentsJson, reason);
    }

    public void toggleReasoning(@NonNull String messageId) {
        AiChatUiState current = uiState.getValue();
        if (current == null) {
            return;
        }
        for (AiMessageUi message : current.messages()) {
            if (message.id().equals(messageId)) {
                reasoningOverrides.toggle(messageId, !message.reasoningExpanded());
                uiState.setValue(mapper.map(latest, reasoningOverrides.values(), currentDraft, latestApprovals));
                return;
            }
        }
    }

    private void onSnapshot(@NonNull AgentTextChatSnapshot snapshot) {
        AgentTextView text = snapshot.activeText();
        latest = text;
        if (!snapshot.pendingApprovals().isEmpty() || !latestApprovals.isEmpty()) {
            latestApprovals = snapshot.pendingApprovals();
        }
        AiChatUiState next = mapper.map(text, reasoningOverrides.values(), currentDraft, latestApprovals);
        if (Objects.equals(uiState.getValue(), next)) {
            return;
        }
        uiState.postValue(next);
    }

    private void onPendingApprovals(@NonNull List<AgentPendingApproval> approvals) {
        if (Objects.equals(latestApprovals, approvals)) {
            return;
        }
        latestApprovals = approvals;
        AiChatUiState next = mapper.map(latest, reasoningOverrides.values(), currentDraft, latestApprovals);
        uiState.postValue(next);
    }

    @Override
    protected void onCleared() {
        textSubscription.cancel();
        approvalSubscription.cancel();
    }
}
