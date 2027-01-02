package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AiProactiveNotification;

/**
 * 主动陪伴系统级后台通知端口（纯 Java 领域接口，隔离 Android Notification 平台实现）。
 */
public interface ProactiveNotificationPort {

    void showProactiveNotification(@NonNull AiProactiveNotification notification);
}
