package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

/**
 * 语音通话双向音频路由端口：统一持有系统音频模式与通信设备路由。
 *
 * <p>采用标准通信通道模式（Android {@code MODE_IN_COMMUNICATION} +
 * {@code USAGE_VOICE_COMMUNICATION}），通话开始时激活，途中可随时切换蓝牙耳机、
 * 扬声器、听筒或静音，挂断时统一释放并恢复系统默认音频状态。</p>
 */
public interface AiAudioRoutePort {

    /** 返回当前音频路由快照。 */
    @NonNull
    AiAudioRouteSnapshot snapshot();

    /** 激活通信通道音频路由（进入通信模式并锚定当前路由）。幂等。 */
    void activate();

    /** 选择目标音频路由；未激活时仅暂存目标，已激活时立即驱动系统迁移。 */
    void selectRoute(@NonNull AiAudioRoute route);

    /** 释放系统通信模式占用，恢复系统默认音频路由。幂等。 */
    void release();

    /** 订阅路由与蓝牙通话设备可用性变化。 */
    void addObserver(@NonNull Observer observer);

    /** 取消订阅路由变化。 */
    void removeObserver(@NonNull Observer observer);

    @FunctionalInterface
    interface Observer {
        void onRouteChanged(@NonNull AiAudioRouteSnapshot snapshot);
    }
}
