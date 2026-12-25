package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 悬浮球单一不可变渲染状态（支持上下双气泡：用户消息气泡 + 助手回复气泡）。 */
public record OrbUiState(
        @NonNull OrbVisualState visualState,
        boolean hasVideo,
        boolean muted,
        float audioLevel,
        @Nullable String userBubbleText,
        boolean userBubbleVisible,
        @Nullable String assistantBubbleText,
        boolean assistantBubbleVisible) {

    public static final OrbUiState HIDDEN = new OrbUiState(
            OrbVisualState.HIDDEN, false, false, 0f, null, false, null, false);

    public OrbUiState {
        Objects.requireNonNull(visualState, "visualState");
        audioLevel = Math.max(0f, Math.min(1f, audioLevel));
    }

    public boolean isVisible() {
        return visualState != OrbVisualState.HIDDEN;
    }

    public boolean anyBubbleVisible() {
        return userBubbleVisible || assistantBubbleVisible;
    }
}
