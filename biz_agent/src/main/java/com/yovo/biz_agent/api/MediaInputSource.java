package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.session.AgentError;

import java.util.function.Consumer;

/**
 * 平台统一媒体输入源抽象（承载图像、视频、文档、遥测等任意感知源，严格解耦底层硬件与协议）。
 */
public interface MediaInputSource {

    @NonNull
    MediaSourceDescriptor descriptor();

    @NonNull
    AgentSubscription open(
            @NonNull Consumer<MediaFrame> onFrame,
            @NonNull Consumer<AgentError> onError);
}
