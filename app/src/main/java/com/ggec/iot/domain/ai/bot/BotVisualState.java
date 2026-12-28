package com.ggec.iot.domain.ai.bot;

/**
 * GGEC Bot 产品前端表现状态（严格归属 :app 产品层，与 :biz_agent 内核完全解耦）：
 * 对标 ChatGPT Voice / Gemini Live / Meta Ray-Ban Live AI，面向人类直觉与前端动效设计：
 * <ul>
 *   <li>{@link #SLEEPING}：静谧待命（无云端连接与功耗）；</li>
 *   <li>{@link #CONNECTING}：建连或弱网重连脉冲；</li>
 *   <li>{@link #OBSERVING}：主动陪伴静默感知（可叠加视觉/环境微标）；</li>
 *   <li>{@link #LISTENING}：正在聆听用户说话（自由对话 / 按住直问 / 物理键统一归口）；</li>
 *   <li>{@link #THINKING}：深度思考 / 工具执行（可附带 activeToolName 轻胶囊）；</li>
 *   <li>{@link #SPEAKING}：语音播报（声波律动 + 实时字幕）；</li>
 *   <li>{@link #PAUSED}：用户主动暂停陪伴或静默闭麦；</li>
 *   <li>{@link #ERROR}：真实错误态（展示可恢复提示）。</li>
 * </ul>
 */
public enum BotVisualState {
    SLEEPING,
    CONNECTING,
    OBSERVING,
    LISTENING,
    THINKING,
    SPEAKING,
    PAUSED,
    ERROR
}
