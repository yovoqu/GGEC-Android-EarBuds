package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import java.util.function.Consumer;

/**
 * 宿主音频焦点单一所有权 SPI：
 * 宿主音频路由器作为全进程唯一 {@code AudioFocusRequest} 持有者实现此契约，
 * 通过 {@code YoAgentPlatform.Builder.audioFocusProvider(...)} 注入，杜绝平台与宿主双重申请焦点互相抢占。
 */
public interface AudioFocusProvider {

    /** 申请音频焦点，返回是否成功获取。 */
    boolean requestFocus();

    /** 放弃当前持有的音频焦点。 */
    void abandonFocus();

    /** 订阅音频焦点状态变更（{@code true} 表示获得/恢复焦点，{@code false} 表示丢失焦点）。 */
    void observeFocusChanges(@NonNull Consumer<Boolean> listener);
}
