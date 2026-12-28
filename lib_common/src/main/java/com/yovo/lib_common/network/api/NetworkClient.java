package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkWebSocketRequest;

import java.io.File;

/**
 * 统一网络客户端契约：覆盖同步/异步 HTTP、类型化解码、文件流式下载、SSE 流式、
 * 异步/阻塞 WebSocket、动态多域名路由、派生共享连接池子客户端、按 Tag 取消、缓存与 Cookie 管理。
 */
public interface NetworkClient extends AutoCloseable {

    @NonNull
    NetworkResponse execute(@NonNull NetworkRequest request);

    @NonNull
    <T> T execute(@NonNull NetworkRequest request, @NonNull NetworkDecoder<T> decoder);

    @NonNull
    NetworkCall enqueue(@NonNull NetworkRequest request, @NonNull NetworkCallback callback);

    @NonNull
    <T> NetworkCall enqueue(
            @NonNull NetworkRequest request,
            @NonNull NetworkDecoder<T> decoder,
            @NonNull NetworkTypedCallback<T> callback);

    /** 流式下载至目标文件（先写临时文件再原子替换），支持下载进度回调。 */
    @NonNull
    File downloadToFile(@NonNull NetworkRequest request, @NonNull File destination);

    /** 阻塞式读取 SSE 流，协作取消通过 {@link NetworkRequest#cancelToken()}。 */
    void executeSse(@NonNull NetworkRequest request, @NonNull NetworkSseListener listener);

    /** 异步读取 SSE 流，返回可取消句柄。 */
    @NonNull
    NetworkCall streamSse(@NonNull NetworkRequest request, @NonNull NetworkSseListener listener);

    /** 异步打开 WebSocket 连接。 */
    @NonNull
    NetworkWebSocket openWebSocket(
            @NonNull NetworkWebSocketRequest request,
            @NonNull NetworkWebSocketListener listener);

    /** 阻塞等待 WebSocket 握手完成并缓存握手前发送帧。 */
    @NonNull
    NetworkWebSocket connectWebSocket(
            @NonNull NetworkWebSocketRequest request,
            @NonNull NetworkWebSocketListener listener,
            long connectTimeoutMillis);

    /**
     * 派生共享底层连接池、Dispatcher 与异步线程池的子客户端。
     * 调用派生客户端的 {@link #close()} 不会关闭父客户端的连接池和线程池。
     */
    @NonNull
    NetworkClient derive(@NonNull NetworkClientConfig overrides);

    void putDomain(@NonNull String domainName, @NonNull String baseUrl);

    void removeDomain(@NonNull String domainName);

    void cancelByTag(@NonNull Object tag);

    void cancelAll();

    int activeCallCount();

    boolean isClosed();

    @NonNull
    NetworkClientConfig config();

    void clearCache();

    void clearCookies();

    @Override
    void close();
}
