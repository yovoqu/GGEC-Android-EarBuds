package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 单次 Agent Run 实时控制与观测句柄。
 */
public interface RunHandle {

    @NonNull
    String runId();

    @NonNull
    String sessionId();

    @NonNull
    AgentRunState state();

    @NonNull
    AgentSubscription subscribe(@NonNull Consumer<RunEvent> listener);

    void cancel(@Nullable String reason);

    @NonNull
    CompletableFuture<RunResult> awaitCompletion();
}
