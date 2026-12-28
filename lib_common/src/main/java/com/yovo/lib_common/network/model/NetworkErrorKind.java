package com.yovo.lib_common.network.model;

/**
 * 网络错误分类枚举。
 */
public enum NetworkErrorKind {
    CANCELLED,
    TIMEOUT,
    DNS,
    CONNECT,
    SSL,
    IO,
    HTTP,
    PROTOCOL,
    PARSE,
    UNKNOWN
}
