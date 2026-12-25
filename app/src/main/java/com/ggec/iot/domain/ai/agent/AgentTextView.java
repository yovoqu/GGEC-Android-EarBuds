package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiConversation;

import java.util.Objects;

/** 文本对话会话的领域只读快照（直接由 :biz_agent GeneralChatAgent 驱动）。 */
public record AgentTextView(
        boolean loaded,
        @NonNull AiConversation conversation,
        @Nullable AiActiveModel model,
        @NonNull Readiness readiness,
        boolean generating,
        boolean storageFailed,
        boolean voiceReady,
        @NonNull AiChatPreferences preferences,
        int historyRevision) {

    public enum Readiness {
        NO_PLATFORM,
        NO_MODEL,
        READY
    }

    public static final AgentTextView EMPTY = new AgentTextView(
            false, AiConversation.empty("", 0L), null,
            Readiness.NO_PLATFORM, false, false, false, AiChatPreferences.DEFAULT, 0);

    public AgentTextView {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(readiness, "readiness");
        Objects.requireNonNull(preferences, "preferences");
    }

    public boolean ready() {
        return readiness == Readiness.READY;
    }
}
