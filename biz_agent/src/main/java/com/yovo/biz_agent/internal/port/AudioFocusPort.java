package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

import java.util.function.Consumer;

/**
 * 音频焦点单一所有权端口：
 * 宿主音频路由器可作为全进程唯一 {@code AudioFocusRequest} 持有者实现此端口，
 * 避免多处重复申请焦点互相抢占。
 */
public interface AudioFocusPort {

    AudioFocusPort NO_OP = new AudioFocusPort() {
        @Override
        public boolean requestFocus() {
            return true;
        }

        @Override
        public void abandonFocus() {
        }

        @Override
        public void observeFocusChanges(@NonNull Consumer<Boolean> listener) {
        }
    };

    /** 申请音频焦点，返回是否成功获得焦点。 */
    boolean requestFocus();

    /** 放弃当前持有的音频焦点。 */
    void abandonFocus();

    /** 订阅音频焦点变更（{@code true} 表示获得/恢复焦点，{@code false} 表示丢失焦点）。 */
    void observeFocusChanges(@NonNull Consumer<Boolean> listener);
}
