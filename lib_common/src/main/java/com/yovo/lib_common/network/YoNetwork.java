package com.yovo.lib_common.network;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;

import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.api.NetworkCall;
import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkConnectivity;
import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.internal.cache.DiskNetworkCacheStore;
import com.yovo.lib_common.network.internal.cache.MemoryNetworkCacheStore;
import com.yovo.lib_common.network.internal.connectivity.AndroidNetworkConnectivity;
import com.yovo.lib_common.network.internal.cookie.MemoryCookieStore;
import com.yovo.lib_common.network.internal.cookie.SharedPrefsCookieStore;
import com.yovo.lib_common.network.internal.core.NetworkInstallation;
import com.yovo.lib_common.network.internal.core.OkHttpNetworkClient;
import com.yovo.lib_common.network.internal.lifecycle.LifecycleCallBinder;
import com.yovo.lib_common.network.model.NetworkClientConfig;

import java.io.File;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * 网络域唯一对外静态门面。
 *
 * <p>公开面仅暴露 {@code api/} 与 {@code model/} 契约，不泄漏 OkHttp / Okio 或 internal 类型。
 * {@link #newClient(NetworkClientConfig)} 等工厂方法纯 JVM 可用（不触碰 android.*），
 * 供 lib_ai 等纯 JVM 单测环境直接复用。</p>
 */
public final class YoNetwork {

    private static final NetworkInstallation INSTALLATION = new NetworkInstallation();

    private YoNetwork() {
    }

    /** 安装（或替换）全局默认网络客户端；旧实例会自动关停。 */
    public static void init(@NonNull Context context, @Nullable NetworkClientConfig config) {
        Objects.requireNonNull(context, "context");
        NetworkClientConfig effective = config != null ? config : defaultAndroidConfig(context);
        INSTALLATION.install(effective);
    }

    /** 仅在尚未初始化时安装全局默认网络客户端。 */
    public static boolean initIfNeeded(@NonNull Context context, @Nullable NetworkClientConfig config) {
        Objects.requireNonNull(context, "context");
        NetworkClientConfig effective = config != null ? config : defaultAndroidConfig(context);
        return INSTALLATION.installIfNeeded(effective);
    }

    public static boolean isInitialized() {
        return INSTALLATION.isInitialized();
    }

    public static void shutdown() {
        INSTALLATION.shutdown();
    }

    @NonNull
    public static NetworkClient defaultClient() {
        return INSTALLATION.require().client();
    }

    @NonNull
    public static NetworkClient newClient() {
        return newClient(NetworkClientConfig.defaults());
    }

    /** 创建独立 {@link NetworkClient} 实例（纯 JVM 兼容）。 */
    @NonNull
    public static NetworkClient newClient(@NonNull NetworkClientConfig config) {
        Objects.requireNonNull(config, "config");
        return new OkHttpNetworkClient(config);
    }

    @NonNull
    public static NetworkConnectivity connectivity(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return new AndroidNetworkConnectivity(context);
    }

    /** 返回 Android 主线程回调执行器（纯 JVM 单测请勿调用）。 */
    @NonNull
    public static Executor mainThreadExecutor() {
        Handler mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler::post;
    }

    @NonNull
    public static NetworkCookieStore memoryCookieStore() {
        return new MemoryCookieStore();
    }

    @NonNull
    public static NetworkCookieStore persistentCookieStore(
            @NonNull Context context,
            @Nullable String storeName) {
        Objects.requireNonNull(context, "context");
        return new SharedPrefsCookieStore(context, storeName);
    }

    @NonNull
    public static NetworkCacheStore memoryCacheStore(int maxEntries, long maxBytes) {
        return new MemoryNetworkCacheStore(maxEntries, maxBytes);
    }

    @NonNull
    public static NetworkCacheStore diskCacheStore(@NonNull File directory, long maxBytes) {
        Objects.requireNonNull(directory, "directory");
        return new DiskNetworkCacheStore(directory, maxBytes);
    }

    public static void bindLifecycle(@NonNull LifecycleOwner owner, @NonNull NetworkCall call) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(call, "call");
        LifecycleCallBinder.bind(owner, call);
    }

    public static void cancelByTag(@NonNull Object tag) {
        Objects.requireNonNull(tag, "tag");
        INSTALLATION.require().client().cancelByTag(tag);
    }

    @NonNull
    private static NetworkClientConfig defaultAndroidConfig(@NonNull Context context) {
        File cacheDir = new File(context.getApplicationContext().getCacheDir(), "yo_http_cache");
        return NetworkClientConfig.builder()
                .httpCache(cacheDir, 10L * 1024L * 1024L)
                .build();
    }
}
