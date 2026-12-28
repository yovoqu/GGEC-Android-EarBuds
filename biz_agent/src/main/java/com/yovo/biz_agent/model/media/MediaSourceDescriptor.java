package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 统一媒体感知数据源描述（零设备/协议耦合）。
 *
 * @param sourceId         数据源唯一标识
 * @param modality         感知模态
 * @param continuousStream 是否为连续媒体流（true=连续流如相机帧/视频流，false=离散事件采集）
 * @param hardwareGated    硬件端是否已内置本地门控/VAD
 */
public record MediaSourceDescriptor(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        boolean continuousStream,
        boolean hardwareGated) {

    public MediaSourceDescriptor {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(modality, "modality");
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
    }
}
