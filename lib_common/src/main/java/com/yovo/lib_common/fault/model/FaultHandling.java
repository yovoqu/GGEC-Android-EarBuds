package com.yovo.lib_common.fault.model;

/**
 * 统一异常处理路由策略：区分仅诊断落盘、静默重试、用户可见提示与致命崩溃。
 */
public enum FaultHandling {
    DIAGNOSTIC_ONLY,
    SILENT_RETRY,
    USER_NOTIFY,
    FATAL_CRASH
}
