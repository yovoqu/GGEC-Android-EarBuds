package com.yovo.biz_agent.model.context;

/**
 * Prompt 缓存稳定性三分区定义：
 * <ul>
 *   <li>{@link #ZONE_A_STATIC}：绝对冻结前缀（安全护栏 + Persona + 排序后工具目录 + Skill Level 1 索引），跨多轮零变动；</li>
 *   <li>{@link #ZONE_B_SESSION_WARM}：半静态会话前缀（Core Memory Blocks + 按激活顺序追加的 Skill Level 2 正文 + 持久化 CompactionCheckpoint）；</li>
 *   <li>{@link #ZONE_C_DYNAMIC}：每轮动态上下文（当前时间/可用端点摘要/本轮召回记忆/实时 WorkingBelief），绝不污染前置缓存区。</li>
 * </ul>
 */
public enum PromptZone {
    ZONE_A_STATIC,
    ZONE_B_SESSION_WARM,
    ZONE_C_DYNAMIC
}
