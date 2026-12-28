package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;

import java.util.function.Consumer;

/**
 * 可插拔模态感知处理器 SPI（Pipecat FrameProcessor 理念的纯 Java 21 映射）。
 * 每个模态独立维护自己的节流节奏、背压暂存（O(1) 内存）与特征转换逻辑。
 */
public interface MediaProcessor {

    @NonNull
    MediaModality modality();

    void onFrame(
            @NonNull MediaFrame frame,
            boolean modelSupported,
            boolean assistantSpeaking,
            boolean userCapturing,
            boolean lowPower,
            long nowMs,
            @NonNull Consumer<PerceivedMediaFrame> emitter);

    void onBackpressureReleased(
            boolean modelSupported,
            boolean lowPower,
            long nowMs,
            @NonNull Consumer<PerceivedMediaFrame> emitter);

    @Nullable
    PerceivedMediaFrame latest();

    void reset();
}
