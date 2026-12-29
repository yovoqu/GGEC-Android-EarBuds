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

    /** 请求在下一个安全边界暂停任务并持久化检查点。 */
    default boolean pause(@Nullable String reason) {
        return false;
    }

    /** 恢复处于暂停状态的任务，并可选注入一条恢复上下文备注。 */
    default boolean resume(@Nullable String resumeNote) {
        return false;
    }

    /** 向在途任务投递运行期纠偏指令（将在下一推理步前注入动态上下文）。 */
    default boolean steer(@NonNull String instruction) {
        return false;
    }

    @NonNull
    CompletableFuture<RunResult> awaitCompletion();
}
