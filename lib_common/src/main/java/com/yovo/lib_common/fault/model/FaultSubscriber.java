package com.yovo.lib_common.fault.model;

import androidx.annotation.NonNull;

/**
 * 异常总线订阅者契约。实现异常由总线隔离，不得影响其余订阅者或业务主流程。
 */
public interface FaultSubscriber {
    void onFault(@NonNull FaultEvent event);
}
