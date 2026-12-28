package com.yovo.lib_common.network.model;

/**
 * 响应缓存策略模式（参考 OkGo / EasyHttp）。
 */
public enum NetworkCacheMode {
    /** 不读取也不写入缓存。 */
    NO_CACHE,
    /** 遵循 HTTP 标准缓存语义（由底层 OkHttp Cache 处理）。 */
    HTTP_STANDARD,
    /** 优先读取未过期的应用层缓存，未命中或已过期再请求网络并写入缓存。 */
    CACHE_FIRST_ELSE_NETWORK,
    /** 优先请求网络并刷新缓存，网络失败时回退到缓存（允许返回已过期缓存）。 */
    NETWORK_ELSE_CACHE,
    /** 仅读取应用层缓存，未命中直接失败。 */
    CACHE_ONLY
}
