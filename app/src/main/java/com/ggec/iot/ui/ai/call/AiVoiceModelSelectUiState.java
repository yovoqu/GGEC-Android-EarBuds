package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import java.util.List;
import java.util.Objects;

/**
 * AI 对话页的响应声明式界面状态快照：纯数据记录，不包含领域枚举或视图引用。
 *
 * <p>各分区严格按声明式切片投影：例如 {@link #deviceControl} 仅在当前已连接终端具备设备端 AI 开关
 * 能力（如 AI 吊坠）时非空，为 {@code null} 时视图不渲染「设备控制」分区。</p>
 */
public record AiVoiceModelSelectUiState(
        boolean loaded,
        @Nullable DeviceControl deviceControl,
        boolean showUserBubbleWithReply,
        @NonNull String activeModelId,
        @NonNull String activeModelName,
        @DrawableRes int activeProviderIconRes,
        @NonNull List<VoiceOption> voiceOptions,
        @NonNull String messageTimingId,
        @StringRes int messageTimingDescRes,
        @NonNull List<TimingOption> messageTimingOptions,
        @NonNull String defaultDuplexId,
        @NonNull List<DuplexOption> duplexOptions,
        @NonNull String processDisplayId,
        @StringRes int processDisplayDescRes,
        @NonNull List<ProcessDisplayOption> processDisplayOptions) {

    public AiVoiceModelSelectUiState {
        Objects.requireNonNull(activeModelId, "activeModelId");
        Objects.requireNonNull(activeModelName, "activeModelName");
        voiceOptions = List.copyOf(Objects.requireNonNull(voiceOptions, "voiceOptions"));
        Objects.requireNonNull(messageTimingId, "messageTimingId");
        messageTimingOptions = List.copyOf(Objects.requireNonNull(messageTimingOptions, "messageTimingOptions"));
        Objects.requireNonNull(defaultDuplexId, "defaultDuplexId");
        duplexOptions = List.copyOf(Objects.requireNonNull(duplexOptions, "duplexOptions"));
        Objects.requireNonNull(processDisplayId, "processDisplayId");
        processDisplayOptions = List.copyOf(Objects.requireNonNull(processDisplayOptions, "processDisplayOptions"));
    }

    /** 设备控制分区声明式切片：仅当已连接设备声明支持设备端 AI 开关时存在。 */
    public record DeviceControl(boolean aiEnabled) {
    }

    /** GGEC Bot 卡片内模型切换下拉项。 */
    public record VoiceOption(@NonNull String id, @NonNull String name, boolean current,
                              @DrawableRes int iconRes) {
        public VoiceOption {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
        }
    }

    /** AI 消息时机分段项（触摸时 / 主动陪伴 / 实时对话）。 */
    public record TimingOption(@NonNull String id, @StringRes int labelRes, boolean current) {
        public TimingOption {
            Objects.requireNonNull(id, "id");
        }
    }

    /** 通话交流模式分段项：纯展示数据，View 不接触领域枚举。 */
    public record DuplexOption(@NonNull String id, @StringRes int labelRes, boolean current) {
        public DuplexOption {
            Objects.requireNonNull(id, "id");
        }
    }

    /** 工具调用过程展示档位分段项（默认 / 详细）。 */
    public record ProcessDisplayOption(@NonNull String id, @StringRes int labelRes, boolean current) {
        public ProcessDisplayOption {
            Objects.requireNonNull(id, "id");
        }
    }

    @NonNull
    public static AiVoiceModelSelectUiState empty() {
        return new AiVoiceModelSelectUiState(
                false, null, true, "", "", 0, List.of(), "", 0, List.of(), "", List.of(),
                "", 0, List.of());
    }
}
