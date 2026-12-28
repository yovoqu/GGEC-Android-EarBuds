package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Objects;

/**
 * HTTP / SOCKS 代理配置。
 */
public final class NetworkProxyConfig {

    private final Proxy.Type type;
    private final String host;
    private final int port;
    @Nullable
    private final String username;
    @Nullable
    private final String password;

    public NetworkProxyConfig(
            @NonNull Proxy.Type type,
            @NonNull String host,
            int port,
            @Nullable String username,
            @Nullable String password) {
        this.type = Objects.requireNonNull(type, "type");
        if (host.isBlank()) {
            throw new IllegalArgumentException("proxy host must not be blank");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("proxy port out of range: " + port);
        }
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
    }

    @NonNull
    public Proxy.Type type() {
        return type;
    }

    @NonNull
    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    @Nullable
    public String username() {
        return username;
    }

    @Nullable
    public String password() {
        return password;
    }

    @NonNull
    public Proxy toJavaProxy() {
        if (type == Proxy.Type.DIRECT) {
            return Proxy.NO_PROXY;
        }
        return new Proxy(type, InetSocketAddress.createUnresolved(host, port));
    }
}
