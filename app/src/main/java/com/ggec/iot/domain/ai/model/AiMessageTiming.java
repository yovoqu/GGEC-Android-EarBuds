package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;

import java.util.Optional;

/**
 * GGEC Bot AI 消息触发时机设置：
 * <ul>
 *   <li>{@link #ON_TOUCH}：触摸时（AI 吊坠默认）——平时静默闭麦，仅触摸物理按键或按住 App 光球期间说话并回复；</li>
 *   <li>{@link #PROACTIVE_COMPANION}：主动陪伴——后台静默感知，经双层核心语义门控仲裁后仅在核心场景主动回复；</li>
 *   <li>{@link #REALTIME_CONVERSATION}：实时对话（AI 耳机 / 手机默认）——持续自由多轮实时语音对话。</li>
 * </ul>
 */
public enum AiMessageTiming {
    ON_TOUCH("on_touch"),
    PROACTIVE_COMPANION("proactive_companion"),
    REALTIME_CONVERSATION("realtime_conversation");

    @NonNull
    private final String id;

    AiMessageTiming(@NonNull String id) {
        this.id = id;
    }

    @NonNull
    public String id() {
        return id;
    }

    @NonNull
    public static AiMessageTiming defaultForWearable() {
        return ON_TOUCH;
    }

    @NonNull
    public static AiMessageTiming defaultForAudioDevice() {
        return REALTIME_CONVERSATION;
    }

    @NonNull
    public AgentRealtimeMode toRealtimeMode() {
        return switch (this) {
            case ON_TOUCH -> AgentRealtimeMode.TOUCH_TO_TALK;
            case PROACTIVE_COMPANION -> AgentRealtimeMode.AMBIENT_COMPANION;
            case REALTIME_CONVERSATION -> AgentRealtimeMode.INTERACTIVE_CALL;
        };
    }

    @NonNull
    public static Optional<AiMessageTiming> fromId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String normalized = id.trim();
        for (AiMessageTiming value : values()) {
            if (value.id.equals(normalized) || value.name().equalsIgnoreCase(normalized)) {
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }
}
