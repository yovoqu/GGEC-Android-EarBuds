package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * 自定义 DNS 解析端口（便于 HTTPDNS 或测试桩接入）。
 */
public interface NetworkDns {

    @NonNull
    List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException;
}
