package com.yovo.biz_ggec_cg.internal.center.port;

/** Minimal scheduling seam so the command queue stays framework-free and unit-testable. */
public interface CgScheduler {

    Cancellable postDelayed(Runnable task, long delayMs);

    interface Cancellable {
        void cancel();
    }
}
