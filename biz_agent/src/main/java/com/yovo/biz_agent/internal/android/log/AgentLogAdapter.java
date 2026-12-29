package com.yovo.biz_agent.internal.android.log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.android.log.AgentFaultAdapter;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.lib_common.log.YoLog;

/** `:biz_agent` 唯一允许引用 `com.yovo.lib_common.log.YoLog` 的日志接缝。 */
public final class AgentLogAdapter implements AgentLogger {

    private static final String PREFIX = "YoAgent/";
    private final AgentFaultPort faultPort = AgentFaultAdapter.INSTANCE;

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
        YoLog.d(PREFIX + tag, message);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
        YoLog.i(PREFIX + tag, message);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message) {
        YoLog.w(PREFIX + tag, message);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable error) {
        faultPort.report(
                AgentFaultPort.Severity.ERROR,
                AgentFaultPort.Domain.AGENT,
                "AGENT_ERROR",
                tag,
                message,
                false,
                null,
                null,
                error);
    }
}
