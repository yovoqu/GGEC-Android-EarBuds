package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.session.ExecutionChannel;

import java.util.Objects;

/**
 * 资源通道仲裁器（AUDIO_REALTIME 独占 + 优先级抢占 + 同会话零断连热交接；
 * TEXT_CONCURRENT / BACKGROUND_WORKFLOW 并行互不阻塞）。
 */
public final class ChannelArbiter {

    public sealed interface Decision {
        /** 允许直接启动新会话。 */
        record AllowNew() implements Decision {}

        /** 同通道同范式实时会话：直接复用底层传输与音频管线零断连热交接！ */
        record HotSwapSameSession(@NonNull String activeSessionId) implements Decision {}

        /** 高优先级抢占：挂起旧 Agent（保存现场以便结束后自动恢复），启动新 Agent。 */
        record PreemptAndSuspend(@NonNull String suspendedSessionId) implements Decision {}

        /** 优先级不足以抢占当前独占会话。 */
        record RejectBusy(@NonNull String occupyingAgentId) implements Decision {}
    }

    public record ActiveOccupancy(
            @NonNull String sessionId,
            @NonNull AgentDescriptor agent,
            boolean sameSessionRequested) {
    }

    @NonNull
    public Decision arbitrate(
            @NonNull AgentDescriptor incoming,
            @Nullable ActiveOccupancy current) {
        Objects.requireNonNull(incoming, "incoming");
        if (incoming.channel() != ExecutionChannel.AUDIO_REALTIME) {
            return new Decision.AllowNew();
        }
        if (current == null) {
            return new Decision.AllowNew();
        }
        if (current.agent().id().equals(incoming.id())) {
            return new Decision.HotSwapSameSession(current.sessionId());
        }
        if (current.sameSessionRequested()
                && current.agent().archetype() == AgentArchetype.REALTIME_STREAM
                && incoming.archetype() == AgentArchetype.REALTIME_STREAM) {
            return new Decision.HotSwapSameSession(current.sessionId());
        }
        if (incoming.priority() >= current.agent().priority()) {
            if (current.agent().archetype() == AgentArchetype.REALTIME_STREAM
                    && incoming.archetype() == AgentArchetype.REALTIME_STREAM) {
                return new Decision.HotSwapSameSession(current.sessionId());
            }
            return new Decision.PreemptAndSuspend(current.sessionId());
        }
        return new Decision.RejectBusy(current.agent().id());
    }
}
