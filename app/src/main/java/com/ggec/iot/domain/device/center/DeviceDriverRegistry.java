package com.ggec.iot.domain.device.center;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceDriverPort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 纯 Java 设备驱动注册表与聚合产品能力目录。
 *
 * <p>按 {@code driverId} 与 {@code modelId} 建立唯一索引，取代原 {@code wiring/device/DeviceEndpoints}
 * 与 {@code DeviceCatalog}，不再借用 {@code DeviceTransport} 枚举区分驱动。</p>
 */
public final class DeviceDriverRegistry implements DeviceCapabilityCatalog {

    private final List<DeviceDriverPort> drivers;
    private final Map<String, DeviceDriverPort> byDriverId;
    private final Map<String, DeviceDriverPort> byModelId;
    private final List<DeviceProfileView> allModels;
    private final Map<String, DeviceProfileView> profileByModelId;

    public DeviceDriverRegistry(@NonNull List<DeviceDriverPort> drivers) {
        Objects.requireNonNull(drivers, "drivers");
        if (drivers.isEmpty()) {
            throw new IllegalArgumentException("At least one DeviceDriverPort is required");
        }
        Map<String, DeviceDriverPort> idIndex = new LinkedHashMap<>();
        Map<String, DeviceDriverPort> modelIndex = new LinkedHashMap<>();
        List<DeviceProfileView> profiles = new ArrayList<>();
        Map<String, DeviceProfileView> profileIndex = new LinkedHashMap<>();

        for (DeviceDriverPort driver : drivers) {
            Objects.requireNonNull(driver, "driver");
            String id = driver.driverId();
            if (idIndex.put(id, driver) != null) {
                throw new IllegalArgumentException("Duplicate driverId: " + id);
            }
            for (DeviceProfileView profile : driver.catalog().models()) {
                if (modelIndex.put(profile.modelId(), driver) != null) {
                    throw new IllegalArgumentException("Duplicate modelId across drivers: " + profile.modelId());
                }
                profiles.add(profile);
                profileIndex.put(profile.modelId(), profile);
            }
        }
        this.drivers = List.copyOf(drivers);
        this.byDriverId = Map.copyOf(idIndex);
        this.byModelId = Map.copyOf(modelIndex);
        this.allModels = List.copyOf(profiles);
        this.profileByModelId = Map.copyOf(profileIndex);
    }

    @NonNull
    public List<DeviceDriverPort> allDrivers() {
        return drivers;
    }

    @NonNull
    public Optional<DeviceDriverPort> driverForModel(@NonNull String modelId) {
        Objects.requireNonNull(modelId, "modelId");
        return Optional.ofNullable(byModelId.get(modelId));
    }

    @NonNull
    public Optional<DeviceDriverPort> driverById(@NonNull String driverId) {
        Objects.requireNonNull(driverId, "driverId");
        return Optional.ofNullable(byDriverId.get(driverId));
    }

    @NonNull
    @Override
    public List<DeviceProfileView> models() {
        return allModels;
    }

    @NonNull
    @Override
    public Optional<DeviceProfileView> model(String modelId) {
        if (modelId == null) {
            throw new IllegalArgumentException("modelId must not be null");
        }
        return Optional.ofNullable(profileByModelId.get(modelId));
    }

    public void closeAll() {
        for (DeviceDriverPort driver : drivers) {
            driver.close();
        }
    }
}
