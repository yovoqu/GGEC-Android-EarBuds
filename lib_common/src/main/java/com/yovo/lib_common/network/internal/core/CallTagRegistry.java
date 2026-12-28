package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkWebSocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.Call;

/**
 * 线程安全的活跃调用与 WebSocket 注册表，支持按 tag 精准取消、全局取消与活跃计数。
 */
public final class CallTagRegistry {

    private final Set<Call> allCalls = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ConcurrentHashMap<Object, Set<Call>> taggedCalls = new ConcurrentHashMap<>();
    private final Set<NetworkWebSocket> allSockets = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ConcurrentHashMap<Object, Set<NetworkWebSocket>> taggedSockets = new ConcurrentHashMap<>();

    public void register(@NonNull Call call, @Nullable Object tag) {
        synchronized (allCalls) {
            allCalls.add(call);
        }
        if (tag != null) {
            addTagged(taggedCalls, tag, call);
        }
    }

    public void unregister(@NonNull Call call, @Nullable Object tag) {
        synchronized (allCalls) {
            allCalls.remove(call);
        }
        if (tag != null) {
            removeTagged(taggedCalls, tag, call);
        }
    }

    public void registerWebSocket(@NonNull NetworkWebSocket socket, @Nullable Object tag) {
        synchronized (allSockets) {
            allSockets.add(socket);
        }
        if (tag != null) {
            addTagged(taggedSockets, tag, socket);
        }
    }

    public void unregisterWebSocket(@NonNull NetworkWebSocket socket, @Nullable Object tag) {
        synchronized (allSockets) {
            allSockets.remove(socket);
        }
        if (tag != null) {
            removeTagged(taggedSockets, tag, socket);
        }
    }

    public int activeCount() {
        int calls;
        int sockets;
        synchronized (allCalls) {
            calls = allCalls.size();
        }
        synchronized (allSockets) {
            sockets = allSockets.size();
        }
        return calls + sockets;
    }

    public void cancelByTag(@NonNull Object tag) {
        for (Call call : drainTagged(taggedCalls, tag)) {
            call.cancel();
        }
        for (NetworkWebSocket socket : drainTagged(taggedSockets, tag)) {
            socket.cancel();
        }
    }

    public void cancelAll() {
        List<Call> calls;
        synchronized (allCalls) {
            calls = new ArrayList<>(allCalls);
            allCalls.clear();
        }
        taggedCalls.clear();
        for (Call call : calls) {
            call.cancel();
        }

        List<NetworkWebSocket> sockets;
        synchronized (allSockets) {
            sockets = new ArrayList<>(allSockets);
            allSockets.clear();
        }
        taggedSockets.clear();
        for (NetworkWebSocket socket : sockets) {
            socket.cancel();
        }
    }

    private static <T> void addTagged(
            @NonNull ConcurrentHashMap<Object, Set<T>> map,
            @NonNull Object tag,
            @NonNull T item) {
        map.compute(tag, (k, set) -> {
            Set<T> target = set != null ? set : Collections.newSetFromMap(new IdentityHashMap<>());
            synchronized (target) {
                target.add(item);
            }
            return target;
        });
    }

    private static <T> void removeTagged(
            @NonNull ConcurrentHashMap<Object, Set<T>> map,
            @NonNull Object tag,
            @NonNull T item) {
        Set<T> set = map.get(tag);
        if (set == null) {
            return;
        }
        boolean empty;
        synchronized (set) {
            set.remove(item);
            empty = set.isEmpty();
        }
        if (empty) {
            map.remove(tag, set);
        }
    }

    @NonNull
    private static <T> List<T> drainTagged(
            @NonNull ConcurrentHashMap<Object, Set<T>> map,
            @NonNull Object tag) {
        Set<T> set = map.remove(tag);
        if (set == null) {
            return List.of();
        }
        synchronized (set) {
            List<T> snapshot = new ArrayList<>(set);
            set.clear();
            return snapshot;
        }
    }
}
