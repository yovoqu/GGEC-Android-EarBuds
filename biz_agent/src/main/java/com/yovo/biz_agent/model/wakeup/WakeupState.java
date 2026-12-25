package com.yovo.biz_agent.model.wakeup;

/** 平台级统一唤醒引擎状态机。 */
public enum WakeupState {
    /** 休眠：无活跃终端或全局关闭。 */
    DORMANT,
    /** 低功耗唤醒监听态：本地门控开启、保留 Pre-roll 环形缓冲、零云端连接。 */
    ARMED_STANDBY,
    /** 二级唤醒确认中：L1 VAD 放行后正在由 WakeupDetector SPI 判定。 */
    VERIFYING_WAKEUP,
    /** 主动陪伴观察态：持续流运行中，由 ProactivityEngine 决策是否开口。 */
    OBSERVING,
    /** 正式双向对话态（Fast Realtime Loop 活跃）。 */
    ACTIVE_DIALOG
}
