package com.yovo.lib_common.network.internal.lifecycle;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import com.yovo.lib_common.network.api.NetworkCall;

/**
 * 生命周期绑定取消器（参考 EasyHttp HttpLifecycleManager）。
 */
public final class LifecycleCallBinder {

    private LifecycleCallBinder() {
    }

    public static void bind(@NonNull LifecycleOwner owner, @NonNull NetworkCall call) {
        Lifecycle lifecycle = owner.getLifecycle();
        if (lifecycle.getCurrentState() == Lifecycle.State.DESTROYED) {
            call.cancel();
            return;
        }
        lifecycle.addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onDestroy(@NonNull LifecycleOwner lifecycleOwner) {
                lifecycleOwner.getLifecycle().removeObserver(this);
                call.cancel();
            }
        });
    }
}
