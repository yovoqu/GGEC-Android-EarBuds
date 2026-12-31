package com.yovo.biz_agent.model.session;

import com.yovo.biz_agent.model.model.ModelRef;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 运行时热交接选项。 */
public record HandoffOptions(
        boolean preserveMediaStreams,
        @Nullable ModelRef modelOverride,
        @Nullable AgentTurnPolicy turnPolicyOverride,
        @Nullable String handoffNote) {

    public static final HandoffOptions PRESERVE_STREAMS = new HandoffOptions(true, null, null, null);

    @NonNull
    public static HandoffOptions preserveWithTurnPolicy(@NonNull AgentTurnPolicy turnPolicy) {
        return new HandoffOptions(true, null, Objects.requireNonNull(turnPolicy, "turnPolicy"), null);
    }
}
