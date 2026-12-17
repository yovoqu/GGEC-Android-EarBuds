package com.ggec.iot.data.ai.store;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 带一次性内置默认密钥的 {@link SecretStore} 装饰器。
 *
 * <p>首次读取或写入某个内置别名时，若尚未种入过且密文库中没有现存值，则写入内置默认值并记录
 * {@code seeded.<alias>} 标记。用户后续通过设置页修改或清除密钥时，写入/删除直接透传到底层
 * {@link SecretStore}，重启后不会重新覆盖用户的修改或清除结果。</p>
 *
 * <p>懒初始化：不在构造期触碰磁盘与 Keystore，首次访问才在调用方后台线程上落盘。</p>
 */
public final class SeededSecretStore implements SecretStore {

    private static final String SEEDED_PREFIX = "seeded.";
    private static final String SEEDED_VALUE = "1";

    private final SecretStore delegate;
    private final Map<String, String> defaults;
    private final Object seedLock = new Object();
    private volatile boolean seeded;

    public SeededSecretStore(@NonNull SecretStore delegate, @NonNull Map<String, String> defaults) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(defaults, "defaults");
        Map<String, String> copy = new HashMap<>();
        for (Map.Entry<String, String> entry : defaults.entrySet()) {
            String alias = entry.getKey();
            String value = entry.getValue();
            if (alias != null && !alias.isBlank() && value != null && !value.isBlank()) {
                copy.put(alias.strip(), value.strip());
            }
        }
        this.defaults = Collections.unmodifiableMap(copy);
    }

    @Nullable
    @Override
    public String get(@NonNull String alias) {
        ensureSeeded();
        return delegate.get(alias);
    }

    @Override
    public void put(@NonNull String alias, @NonNull String value) {
        ensureSeeded();
        delegate.put(alias, value);
    }

    @Override
    public void remove(@NonNull String alias) {
        ensureSeeded();
        delegate.remove(alias);
    }

    private void ensureSeeded() {
        if (seeded || defaults.isEmpty()) {
            return;
        }
        synchronized (seedLock) {
            if (seeded) {
                return;
            }
            for (Map.Entry<String, String> entry : defaults.entrySet()) {
                String alias = entry.getKey();
                String marker = SEEDED_PREFIX + alias;
                if (delegate.get(marker) == null) {
                    String existing = delegate.get(alias);
                    if (existing == null || existing.isBlank()) {
                        delegate.put(alias, entry.getValue());
                    }
                    delegate.put(marker, SEEDED_VALUE);
                }
            }
            seeded = true;
        }
    }
}
