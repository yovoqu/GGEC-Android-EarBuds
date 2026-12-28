package com.yovo.biz_agent.model.media;

/**
 * 模态级媒体感知节流、背压与省电策略（不可变配置值对象）。
 */
public record MediaPerceptionPolicy(
        int warmupFrameCount,
        long warmupIntervalMs,
        long steadyIntervalMs,
        long lowPowerIntervalMs,
        boolean pauseDuringAssistantSpeech,
        boolean pauseDuringUserCapture) {

    /** 图像流默认自适应策略：前 15 帧 3s 热身 -> 稳态 8s -> 省电 15s，播报/提问期 O(1) 暂存退避。 */
    public static final MediaPerceptionPolicy DEFAULT_IMAGE =
            new MediaPerceptionPolicy(15, 3_000L, 8_000L, 15_000L, true, true);

    /** 视频关键帧/片段默认策略：前 5 帧 5s -> 稳态 12s -> 省电 20s。 */
    public static final MediaPerceptionPolicy DEFAULT_VIDEO =
            new MediaPerceptionPolicy(5, 5_000L, 12_000L, 20_000L, true, true);

    /** 立即透传策略（适合文档页、离散传感遥测）。 */
    public static final MediaPerceptionPolicy IMMEDIATE =
            new MediaPerceptionPolicy(0, 0L, 0L, 0L, false, false);

    public MediaPerceptionPolicy {
        warmupFrameCount = Math.max(0, warmupFrameCount);
        warmupIntervalMs = Math.max(0L, warmupIntervalMs);
        steadyIntervalMs = Math.max(0L, steadyIntervalMs);
        lowPowerIntervalMs = Math.max(0L, lowPowerIntervalMs);
    }
}
