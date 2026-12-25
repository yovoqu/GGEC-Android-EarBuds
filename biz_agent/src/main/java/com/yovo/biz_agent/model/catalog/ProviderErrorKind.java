package com.yovo.biz_agent.model.catalog;

/** 服务商操作错误分类（覆盖认证、配额、限流、网络、协议等全量错误态）。 */
public enum ProviderErrorKind {
    AUTHENTICATION,
    PERMISSION,
    QUOTA,
    RATE_LIMITED,
    NOT_FOUND,
    BAD_REQUEST,
    CONTENT_FILTERED,
    CONTEXT_LENGTH,
    UNSUPPORTED_PARAM,
    OVERLOADED,
    SERVER,
    NETWORK,
    TIMEOUT,
    CANCELLED,
    UNSUPPORTED_CAPABILITY,
    PROTOCOL,
    UNKNOWN
}
