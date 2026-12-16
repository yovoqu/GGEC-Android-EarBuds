package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * 设备同步策略注册表：根据 {@code modelId} 匹配专属策略，未命中时回落 {@link DefaultDeviceSyncStrategy}。
 */
public final class DeviceSyncStrategyRegistry {

    private final List<DeviceSyncStrategy> strategies;
    private final DeviceSyncStrategy fallback;

    public DeviceSyncStrategyRegistry(@NonNull List<DeviceSyncStrategy> strategies,
                                      @NonNull DeviceSyncStrategy fallback) {
        this.strategies = List.copyOf(Objects.requireNonNull(strategies, "strategies"));
        this.fallback = Objects.requireNonNull(fallback, "fallback");
    }

    @NonNull
    public static DeviceSyncStrategyRegistry createDefault() {
        return new DeviceSyncStrategyRegistry(
                List.of(
                        new HsDeviceSyncStrategy(),
                        new WyDeviceSyncStrategy(),
                        new RecordDeviceSyncStrategy()),
                new DefaultDeviceSyncStrategy());
    }

    @NonNull
    public DeviceSyncStrategy resolve(@NonNull String modelId) {
        Objects.requireNonNull(modelId, "modelId");
        for (DeviceSyncStrategy strategy : strategies) {
            if (strategy.supports(modelId)) {
                return strategy;
            }
        }
        return fallback;
    }
}
