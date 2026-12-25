package com.ggec.iot.ui.ai.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.Subscription;
import com.yovo.lib_common.event.OneShotLiveData;

import java.time.ZoneId;
import java.util.Objects;

/**
 * 历史面板 ViewModel：仅依赖窄端口 {@link AgentTextChatPort}。
 */
public final class AiHistoryViewModel extends ViewModel {

    private final AgentTextChatPort textChatPort;
    private final AiClock clock;
    private final AiHistoryUiMapper mapper;
    private final ZoneId zone;

    private final MutableLiveData<AiHistoryUiState> uiState =
            new MutableLiveData<>(AiHistoryUiState.initial());
    private final OneShotLiveData<AiHistoryEvent> events = new OneShotLiveData<>();
    private final Subscription subscription;

    private volatile boolean started;
    private volatile boolean closed;

    public AiHistoryViewModel(@NonNull AgentTextChatPort textChatPort,
                              @NonNull AiClock clock,
                              @NonNull AiHistoryUiMapper mapper) {
        this(textChatPort, clock, mapper, ZoneId.systemDefault());
    }

    AiHistoryViewModel(@NonNull AgentTextChatPort textChatPort,
                       @NonNull AiClock clock,
                       @NonNull AiHistoryUiMapper mapper,
                       @NonNull ZoneId zone) {
        this.textChatPort = Objects.requireNonNull(textChatPort, "textChatPort");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.zone = Objects.requireNonNull(zone, "zone");
        this.subscription = textChatPort.observeTextChat(this::onSnapshot);
    }

    @NonNull
    public LiveData<AiHistoryUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<AiHistoryEvent> events() {
        return events;
    }

    public void start() {
        if (started || closed) {
            return;
        }
        started = true;
        refresh();
    }

    public void refresh() {
        if (closed) {
            return;
        }
        textChatPort.refreshHistory();
        publishFrom(textChatPort.textChatSnapshot());
    }

    public void newChat() {
        if (closed) {
            return;
        }
        textChatPort.newTextConversation();
    }

    public void open(@NonNull String conversationId) {
        if (closed) {
            return;
        }
        textChatPort.openTextConversation(conversationId);
    }

    public void rename(@NonNull String conversationId, @Nullable String title) {
        if (closed) {
            return;
        }
        String next = title == null ? "" : title.strip();
        if (next.isEmpty()) {
            events.postValue(AiHistoryEvent.toast(R.string.ai_history_rename_empty));
            return;
        }
        textChatPort.renameTextConversation(conversationId, next);
    }

    public void delete(@NonNull String conversationId) {
        if (closed) {
            return;
        }
        textChatPort.deleteTextConversation(conversationId);
    }

    public void clearAll() {
        if (closed) {
            return;
        }
        textChatPort.clearAllTextConversations();
    }

    @Override
    protected void onCleared() {
        release();
    }

    public void close() {
        release();
    }

    private void onSnapshot(@NonNull AgentTextChatSnapshot snapshot) {
        if (closed || !started) {
            return;
        }
        publishFrom(snapshot);
    }

    private void publishFrom(@NonNull AgentTextChatSnapshot snapshot) {
        String currentId = snapshot.activeText().conversation().id();
        AiHistoryUiState next = AiHistoryUiState.of(
                mapper.map(snapshot.history(), currentId, clock.now(), zone), false);
        if (!Objects.equals(uiState.getValue(), next)) {
            uiState.postValue(next);
        }
    }

    private void release() {
        if (closed) {
            return;
        }
        closed = true;
        subscription.cancel();
    }
}
