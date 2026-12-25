package com.yovo.biz_agent.model.wakeup;

/**
 * 终端侧「App ↔ 云端 AI 流」的启停绑定策略（彻底解耦硬件生命周期与 Agent 内核）：
 * <ul>
 *   <li>{@link #MANUAL_UI}：由用户显式进入/挂断或终端显式指令启停云端流。</li>
 *   <li>{@link #FOLLOW_MEDIA_STREAM}：云端流启停默认跟随终端持续媒体流（开启媒体流即启动云端流，关闭即停流）。</li>
 *   <li>{@link #ON_DEMAND_EPHEMERAL}：平时不常驻云端流，仅在收到物理/混合 VAD 触发即时消息时临时拉起，答完排空后自动停流。</li>
 * </ul>
 */
public enum CloudStreamBinding {
    MANUAL_UI,
    FOLLOW_MEDIA_STREAM,
    ON_DEMAND_EPHEMERAL
}
