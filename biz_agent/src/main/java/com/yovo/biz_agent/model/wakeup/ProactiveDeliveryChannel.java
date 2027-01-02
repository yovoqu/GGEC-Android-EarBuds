package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

import java.util.EnumSet;
import java.util.Set;

/**
 * User-configurable delivery channels for permitted proactive companion assistance.
 */
public enum ProactiveDeliveryChannel {
    /** Soft spoken delivery over the active connected audio endpoint or device speaker. */
    VOICE_WHISPER,
    /** Structured proactive observation card appended to the main chat timeline. */
    CHAT_TIMELINE_CARD,
    /** Non-intrusive floating ambient micro-bubble over other host screens. */
    AMBIENT_MICRO_BUBBLE,
    /** Local system notification when the host app is backgrounded or locked. */
    SYSTEM_NOTIFICATION;

    private static final Set<ProactiveDeliveryChannel> ALL = Set.copyOf(EnumSet.allOf(ProactiveDeliveryChannel.class));

    @NonNull
    public static Set<ProactiveDeliveryChannel> all() {
        return ALL;
    }
}
