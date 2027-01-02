package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.spi.ResourceProvider;

import java.util.Collection;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 媒体感知中枢向实时/对话内核暴露的唯一窄端口（严格隔离底层模态处理器与采样细节）。
 *
 * <p>消费方（如 {@code RealtimeRunner} / {@code RealtimeInboundRouter}）仅通过此端口注入生命周期提示
 * 并订阅标准 {@link PerceivedMediaFrame}，完全不感知图像/视频/文档/传感的具体处理机制。</p>
 */
public interface MediaPerceptionPort extends ResourceProvider {

    void attachSource(
            @NonNull MediaInputSource source,
            @NonNull Consumer<PerceivedMediaFrame> uplinkConsumer);

    void detachSource(@NonNull String sourceId);

    default void detachSources(@NonNull Collection<String> sourceIds) {
        for (String sourceId : sourceIds) {
            if (sourceId != null) {
                detachSource(sourceId);
            }
        }
    }

    void detachAll();

    void updateModelCapabilities(@NonNull Set<ModelCapability> capabilities);

    void onAssistantSpeakingChanged(boolean speaking);

    void onUserCaptureActiveChanged(boolean capturing);

    void onLowPowerChanged(boolean lowPower);

    @NonNull
    MediaPerceptionSnapshot snapshot();

    @Nullable
    PerceivedMediaFrame latest(@NonNull MediaModality modality);
}
