package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * 可插拔的类型化响应解码器（不绑定特定 JSON / Protobuf 库）。
 */
@FunctionalInterface
public interface NetworkDecoder<T> {

    @NonNull
    T decode(@NonNull NetworkResponse response) throws Exception;
}
