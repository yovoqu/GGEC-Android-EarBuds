package com.yovo.biz_agent.model.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 宿主应用级品牌身份覆写配置：
 * <ul>
 *   <li>SDK 内置垂直 Agent 插件（例如 Personal Agent）保留其自身默认身份；</li>
 *   <li>宿主应用可通过该配置统一覆写对外展示名称（如「GGEC Bot」）与可选品牌人格引导。</li>
 * </ul>
 */
public record HostPersonaOverride(
        @Nullable String displayName,
        @Nullable String personaDirective) {

    public static final HostPersonaOverride NONE = new HostPersonaOverride(null, null);

    @NonNull
    public static HostPersonaOverride named(@NonNull String displayName) {
        return new HostPersonaOverride(displayName, null);
    }

    public boolean hasDisplayName() {
        return displayName != null && !displayName.isBlank();
    }

    public boolean hasPersonaDirective() {
        return personaDirective != null && !personaDirective.isBlank();
    }
}
