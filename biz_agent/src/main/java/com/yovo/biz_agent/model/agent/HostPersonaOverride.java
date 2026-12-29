package com.yovo.biz_agent.model.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 宿主应用级分层品牌人格覆写配置：
 * <ul>
 *   <li>SDK 内置垂直 Agent 插件保留其自身默认身份；</li>
 *   <li>宿主应用可按通用品牌层（{@code displayName} / {@code brandIdentity} / {@code coreStyle}）
 *       与通道层（{@code voiceChannelStyle} / {@code textChannelStyle}）精细覆写；</li>
 *   <li>结构化后台任务（{@code BACKGROUND_STRUCTURED}）自动屏蔽全部人格指令。</li>
 * </ul>
 */
public record HostPersonaOverride(
        @Nullable String displayName,
        @Nullable String brandIdentity,
        @Nullable String coreStyle,
        @Nullable String voiceChannelStyle,
        @Nullable String textChannelStyle) {

    public static final HostPersonaOverride NONE =
            new HostPersonaOverride(null, null, null, null, null);

    @NonNull
    public static HostPersonaOverride named(@NonNull String displayName) {
        return new HostPersonaOverride(displayName, null, null, null, null);
    }

    public boolean hasDisplayName() {
        return displayName != null && !displayName.isBlank();
    }

    public boolean hasBrandIdentity() {
        return brandIdentity != null && !brandIdentity.isBlank();
    }

    public boolean hasCoreStyle() {
        return coreStyle != null && !coreStyle.isBlank();
    }

    public boolean hasVoiceChannelStyle() {
        return voiceChannelStyle != null && !voiceChannelStyle.isBlank();
    }

    public boolean hasTextChannelStyle() {
        return textChannelStyle != null && !textChannelStyle.isBlank();
    }

    public boolean hasAny() {
        return hasDisplayName()
                || hasBrandIdentity()
                || hasCoreStyle()
                || hasVoiceChannelStyle()
                || hasTextChannelStyle();
    }
}
