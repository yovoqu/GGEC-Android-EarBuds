package com.yovo.biz_agent.model.wakeup;

/**
 * 正交会话唤醒模式：同一 Personal Agent 内核可按终端能力与用户偏好自由组合启用。
 */
public enum WakeupMode {
    /** 显式会话发起/结束（App 点击、终端按键/指令或蓝牙音频直连发起与结束）。 */
    EXPLICIT_SESSION,
    /** 两级级联 VAD 唤醒（L1 物理/端侧 VAD 门控 -> L2 可插拔 WakeupDetector 唤醒词或模型语义判定）。 */
    HYBRID_VAD_WAKEUP,
    /** 持续感知流主动陪伴（持续音视频流 + ProactivityEngine 策略门限 + 模型静默兜底）。 */
    PROACTIVE_AMBIENT
}
