package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

import java.util.function.Consumer;

/**
 * 进程级单所有权音频焦点端口：统一由宿主音频路由器持有 {@code AudioFocusRequest}，
 * 避免框架层与平台层各自申请导致焦点抢占互踢。
 */
public interface AiAudioFocusPort {

    boolean requestFocus();

    void abandonFocus();

    @NonNull
    Subscription observeFocusChanges(@NonNull Consumer<Boolean> listener);
}
