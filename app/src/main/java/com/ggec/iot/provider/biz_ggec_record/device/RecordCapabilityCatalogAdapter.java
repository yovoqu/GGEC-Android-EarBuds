package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.api.RecordProductCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 把 {@code biz_ggec_record} 的产品与能力目录真源投影为 APP 领域目录。
 * 彻底消除 Provider 中硬编码能力表与界面中文文案。
 */
public final class RecordCapabilityCatalogAdapter implements DeviceCapabilityCatalog {

    private final List<DeviceProfileView> profiles;
    private final Map<String, DeviceProfileView> byModelId;

    public RecordCapabilityCatalogAdapter() {
        List<DeviceProfileView> projected = new ArrayList<>();
        for (RecordDevice.Product product : RecordProductCatalog.deviceProducts()) {
            List<DeviceCapabilityView> capabilities = new ArrayList<>(product.features().size());
            for (RecordDevice.Feature feature : product.features()) {
                capabilities.add(new DeviceCapabilityView(
                        feature.capability().name(),
                        feature.capability().name(),
                        toGroup(feature.group()),
                        toKind(feature.form()),
                        List.of(),
                        Optional.empty()));
            }
            projected.add(new DeviceProfileView(
                    product.modelId(),
                    product.displayName(),
                    DeviceFormFactor.PENDANT,
                    capabilities));
        }
        this.profiles = List.copyOf(projected);
        Map<String, DeviceProfileView> index = new LinkedHashMap<>();
        for (DeviceProfileView profile : profiles) {
            index.put(profile.modelId(), profile);
        }
        this.byModelId = Map.copyOf(index);
    }

    @NonNull
    @Override
    public List<DeviceProfileView> models() {
        return profiles;
    }

    @NonNull
    @Override
    public Optional<DeviceProfileView> model(String modelId) {
        if (modelId == null) {
            throw new IllegalArgumentException("modelId must not be null");
        }
        return Optional.ofNullable(byModelId.get(modelId));
    }

    private static DeviceCapabilityGroup toGroup(RecordDevice.Group group) {
        return switch (group) {
            case AI -> DeviceCapabilityGroup.AI;
            case RECORD -> DeviceCapabilityGroup.RECORD;
            case CONTROL -> DeviceCapabilityGroup.CONTROL;
            case WEAR -> DeviceCapabilityGroup.WEAR;
            case ABOUT -> DeviceCapabilityGroup.ABOUT;
        };
    }

    private static DeviceCapabilityKind toKind(RecordDevice.Form form) {
        return switch (form) {
            case TOGGLE -> DeviceCapabilityKind.TOGGLE;
            case ACTION -> DeviceCapabilityKind.ACTION;
            case GATE -> DeviceCapabilityKind.GATE;
        };
    }
}
