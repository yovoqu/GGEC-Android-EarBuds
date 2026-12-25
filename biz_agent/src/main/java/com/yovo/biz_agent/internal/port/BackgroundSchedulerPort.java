package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

/** 闲时后台调度端口（隔离 Android WorkManager 或线程定时器）。 */
public interface BackgroundSchedulerPort {

    BackgroundSchedulerPort NO_OP = new BackgroundSchedulerPort() {
        @Override
        public void scheduleIdleTask(@NonNull String taskId, long minDelayMs, boolean requireCharging, @NonNull Runnable work) {
        }

        @Override
        public void cancelTask(@NonNull String taskId) {
        }
    };

    void scheduleIdleTask(@NonNull String taskId, long minDelayMs, boolean requireCharging, @NonNull Runnable work);

    void cancelTask(@NonNull String taskId);
}
