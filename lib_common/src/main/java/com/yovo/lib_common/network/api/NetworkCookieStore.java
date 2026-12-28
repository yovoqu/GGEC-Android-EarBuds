package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkCookie;

import java.util.List;

/**
 * Cookie 存储端口。
 */
public interface NetworkCookieStore {

    void saveFromResponse(@NonNull String url, @NonNull List<NetworkCookie> cookies);

    @NonNull
    List<NetworkCookie> loadForRequest(@NonNull String url);

    void clearSession();

    void clearAll();
}
