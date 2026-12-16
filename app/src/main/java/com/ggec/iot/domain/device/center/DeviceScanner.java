package com.ggec.iot.domain.device.center;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.port.DeviceDriverPort;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 纯 Java 多驱动扫描聚合器（取代原 {@code wiring/device/DeviceGateway} 中的扫描逻辑）。
 *
 * <p>修复旧实现缺陷：按 {@link DeviceId}（modelId + address）去重而非仅按地址去重；
 * 切换型号过滤时引入扫描代际（scanGeneration），防止旧驱动迟到的 {@code onFinished} 提前结束新批次。</p>
 */
public final class DeviceScanner {

    private final DeviceDriverRegistry registry;
    private final Object scanLock = new Object();

    private Set<String> modelFilter = Set.of();
    private boolean scanning;
    private int scanGeneration;
    private final Set<String> activeDriverIds = new HashSet<>();
    private final Set<String> finishedDriverIds = new HashSet<>();
    private final Map<String, List<ScanResult>> latestBatches = new HashMap<>();

    private Consumer<List<ScanResult>> batchResults;
    private Consumer<DeviceFailure> batchFailed;
    private Runnable batchFinished;
    private Consumer<ScanResult> batchRemoved;

    public DeviceScanner(@NonNull DeviceDriverRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    public void filterModels(@NonNull Set<String> modelIds) {
        Objects.requireNonNull(modelIds, "modelIds");
        Set<String> normalized = Set.copyOf(modelIds);
        boolean restart;
        Consumer<List<ScanResult>> results;
        Consumer<DeviceFailure> failed;
        Runnable finished;
        Consumer<ScanResult> removed;
        synchronized (scanLock) {
            modelFilter = normalized;
            restart = scanning;
            results = batchResults;
            failed = batchFailed;
            finished = batchFinished;
            removed = batchRemoved;
        }
        if (restart && results != null && failed != null && finished != null && removed != null) {
            startScanBatch(results, failed, finished, removed);
        }
    }

    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        Objects.requireNonNull(onResults, "onResults");
        Objects.requireNonNull(onFailed, "onFailed");
        Objects.requireNonNull(onFinished, "onFinished");
        Objects.requireNonNull(onRemoved, "onRemoved");

        List<DeviceDriverPort> all = registry.allDrivers();
        int generation;
        List<DeviceDriverPort> matched = new ArrayList<>();
        Map<DeviceDriverPort, Set<String>> subsets = new LinkedHashMap<>();
        synchronized (scanLock) {
            // 先递增代际并清空旧活跃集合，再在锁外停止旧扫描，避免同步 onFinished 误杀新批次。
            generation = ++scanGeneration;
            scanning = true;
            batchResults = onResults;
            batchFailed = onFailed;
            batchFinished = onFinished;
            batchRemoved = onRemoved;
            activeDriverIds.clear();
            finishedDriverIds.clear();
            latestBatches.clear();

            for (DeviceDriverPort driver : all) {
                Set<String> subset = matchedModelsFor(driver, modelFilter);
                if (!modelFilter.isEmpty() && subset.isEmpty()) {
                    continue;
                }
                activeDriverIds.add(driver.driverId());
                matched.add(driver);
                subsets.put(driver, subset);
            }
        }

        for (DeviceDriverPort driver : all) {
            driver.stopScan();
        }
        for (Map.Entry<DeviceDriverPort, Set<String>> entry : subsets.entrySet()) {
            entry.getKey().filterModels(entry.getValue());
        }

        if (matched.isEmpty()) {
            synchronized (scanLock) {
                if (generation == scanGeneration) {
                    scanning = false;
                }
            }
            onFinished.run();
            return;
        }

        for (DeviceDriverPort driver : matched) {
            String driverId = driver.driverId();
            driver.startScanBatch(
                    items -> onDriverResults(generation, driverId, items),
                    failure -> onDriverFailed(generation, driverId, failure),
                    () -> onDriverFinished(generation, driverId),
                    removedItem -> onDriverRemoved(generation, driverId, removedItem));
        }
    }

    public void stopScan() {
        synchronized (scanLock) {
            scanGeneration++;
            scanning = false;
            activeDriverIds.clear();
            finishedDriverIds.clear();
            latestBatches.clear();
        }
        for (DeviceDriverPort driver : registry.allDrivers()) {
            driver.stopScan();
        }
    }

    public boolean isScanning() {
        synchronized (scanLock) {
            return scanning;
        }
    }

    private void onDriverResults(int generation, String driverId, List<ScanResult> items) {
        Consumer<List<ScanResult>> callback;
        List<ScanResult> merged;
        synchronized (scanLock) {
            if (generation != scanGeneration || !scanning || !activeDriverIds.contains(driverId)) {
                return;
            }
            latestBatches.put(driverId, List.copyOf(items));
            merged = mergeBatchesLocked();
            callback = batchResults;
        }
        if (callback != null) {
            callback.accept(merged);
        }
    }

    private void onDriverFailed(int generation, String driverId, DeviceFailure failure) {
        Consumer<DeviceFailure> callback;
        synchronized (scanLock) {
            if (generation != scanGeneration || !scanning || !activeDriverIds.contains(driverId)) {
                return;
            }
            callback = batchFailed;
        }
        if (callback != null) {
            callback.accept(failure);
        }
    }

    private void onDriverFinished(int generation, String driverId) {
        Runnable callback = null;
        synchronized (scanLock) {
            if (generation != scanGeneration || !scanning || !activeDriverIds.contains(driverId)) {
                return;
            }
            finishedDriverIds.add(driverId);
            if (finishedDriverIds.containsAll(activeDriverIds)) {
                scanning = false;
                callback = batchFinished;
            }
        }
        if (callback != null) {
            callback.run();
        }
    }

    private void onDriverRemoved(int generation, String driverId, ScanResult removed) {
        Consumer<ScanResult> callback;
        synchronized (scanLock) {
            if (generation != scanGeneration || !scanning || !activeDriverIds.contains(driverId)) {
                return;
            }
            List<ScanResult> prev = latestBatches.get(driverId);
            if (prev != null) {
                List<ScanResult> next = new ArrayList<>(prev.size());
                for (ScanResult item : prev) {
                    if (!item.sameDevice(removed)) {
                        next.add(item);
                    }
                }
                latestBatches.put(driverId, next);
            }
            callback = batchRemoved;
        }
        if (callback != null) {
            callback.accept(removed);
        }
    }

    private List<ScanResult> mergeBatchesLocked() {
        Map<DeviceId, ScanResult> deduped = new LinkedHashMap<>();
        for (DeviceDriverPort driver : registry.allDrivers()) {
            List<ScanResult> batch = latestBatches.get(driver.driverId());
            if (batch == null) {
                continue;
            }
            for (ScanResult item : batch) {
                deduped.putIfAbsent(item.deviceId(), item);
            }
        }
        return List.copyOf(deduped.values());
    }

    private static Set<String> matchedModelsFor(DeviceDriverPort driver, Set<String> filter) {
        if (filter.isEmpty()) {
            return Set.of();
        }
        Set<String> matched = new HashSet<>();
        for (var profile : driver.catalog().models()) {
            if (filter.contains(profile.modelId())) {
                matched.add(profile.modelId());
            }
        }
        return matched;
    }
}
