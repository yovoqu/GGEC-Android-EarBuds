package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaModality;

import java.util.Objects;

/**
 * 媒体与文件准备/压缩/上行传输的结构化状态（供实时视觉帧、附件上传与文档解析统一投影）。
 */
public record MediaTransferState(
        @NonNull Phase phase,
        @Nullable MediaModality modality,
        @Nullable String label,
        int payloadBytes,
        long updatedAtMs) {

    public enum Phase {
        IDLE,
        CAPTURING,
        COMPRESSING,
        UPLOADING,
        ATTACHED,
        FAILED
    }

    public static final MediaTransferState IDLE =
            new MediaTransferState(Phase.IDLE, null, null, 0, 0L);

    public MediaTransferState {
        Objects.requireNonNull(phase, "phase");
        payloadBytes = Math.max(0, payloadBytes);
    }

    public boolean isActive() {
        return phase == Phase.CAPTURING || phase == Phase.COMPRESSING || phase == Phase.UPLOADING;
    }
}
