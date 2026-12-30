package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 工具回合的封闭领域呈现契约（由 Provider 边界一次性决策收敛，UI 层只做穷举式声明渲染，严禁重复分支猜测）：
 * <ul>
 *   <li>{@link MediaCapture}：拍照类工具成功回传照片，会话中仅以简洁图片消息呈现，绝不暴露 JSON 参数与结果；</li>
 *   <li>{@link WorkflowStep}：结构化工具执行步骤（查询、控制、记忆、技能、失败或拍照瞬态），按「默认/详细」档位渲染。</li>
 * </ul>
 */
public sealed interface AgentToolPresentation
        permits AgentToolPresentation.MediaCapture, AgentToolPresentation.WorkflowStep {

    /** 拍照类工具成功回传的纯图片消息契约。 */
    record MediaCapture(
            @NonNull byte[] imageBytes,
            @NonNull String mimeType) implements AgentToolPresentation {

        public MediaCapture {
            Objects.requireNonNull(imageBytes, "imageBytes");
            if (imageBytes.length == 0) {
                throw new IllegalArgumentException("imageBytes must not be empty");
            }
            imageBytes = imageBytes.clone();
            mimeType = mimeType == null || mimeType.isBlank() ? "image/jpeg" : mimeType.trim();
        }

        @Override
        public byte[] imageBytes() {
            return imageBytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MediaCapture other)) {
                return false;
            }
            return Arrays.equals(imageBytes, other.imageBytes)
                    && mimeType.equals(other.mimeType);
        }

        @Override
        public int hashCode() {
            int result = mimeType.hashCode();
            result = 31 * result + Arrays.hashCode(imageBytes);
            return result;
        }
    }

    /** 结构化工具过程步骤契约（支持默认紧凑胶囊与详细工作流卡，瞬态拍照可强制锁定紧凑态）。 */
    record WorkflowStep(
            @NonNull AgentToolTraceView trace,
            boolean forceCompact) implements AgentToolPresentation {

        public WorkflowStep {
            Objects.requireNonNull(trace, "trace");
        }

        public WorkflowStep(@NonNull AgentToolTraceView trace) {
            this(trace, false);
        }

        @NonNull
        public String expandKey(@NonNull String fallbackItemId) {
            return trace.callId().isBlank() ? fallbackItemId : trace.callId();
        }
    }

    /** 统一由领域数据构造唯一合法的呈现契约（无有效载荷或缺失图片的历史拍照终态返回 {@code null} 以过滤噪声）。 */
    @Nullable
    static AgentToolPresentation from(@Nullable AgentToolTraceView trace,
                                      @Nullable byte[] imageBytes,
                                      @Nullable String imageMimeType) {
        if (imageBytes != null && imageBytes.length > 0) {
            return new MediaCapture(imageBytes, imageMimeType != null ? imageMimeType : "image/jpeg");
        }
        if (trace == null) {
            return null;
        }
        if (trace.isMediaPerception() && trace.status() == AgentToolTraceView.Status.COMPLETED) {
            return null;
        }
        boolean forceCompact = trace.isMediaPerception() && trace.isActive();
        return new WorkflowStep(trace, forceCompact);
    }
}
