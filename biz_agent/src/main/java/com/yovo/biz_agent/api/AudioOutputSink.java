package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.media.AudioOutputProfile;

/** 纯抽象音频播报消费端（隔离 AudioTrack / 蓝牙路由 / 测试桩）。 */
public interface AudioOutputSink {

    void start(int sampleRateHz, @NonNull AudioOutputProfile profile);

    void writePcm16(@NonNull byte[] pcm16);

    /** 带 itemId/contentIndex 锚点的写音频接口，便于精准计算打断截断时长。 */
    default void writePcm16(@NonNull byte[] pcm16, @NonNull String itemId, int contentIndex) {
        writePcm16(pcm16);
    }

    /** 返回当前响应已被硬件真实播出的毫秒数，用于打断时精确截断上下文。 */
    int playedDurationMs();

    /** 立即清空未播缓冲并重置本轮播放计时。 */
    void clearBuffer();

    /** 当前是否仍在播放缓冲中的音频。 */
    boolean isPlaying();

    void stop();
}
