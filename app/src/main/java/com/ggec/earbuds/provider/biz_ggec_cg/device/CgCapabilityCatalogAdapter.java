package com.ggec.earbuds.provider.biz_ggec_cg.device;

import androidx.annotation.NonNull;

import com.ggec.earbuds.domain.device.model.DeviceCapabilityView;
import com.ggec.earbuds.domain.device.model.DeviceProfileView;
import com.ggec.earbuds.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.earbuds.provider.biz_ggec_cg.value.CgValueMapper;
import com.yovo.biz_ggec_cg.CgSdk;
import com.yovo.biz_ggec_cg.api.CgDevice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Projects the CG01 biz product table into the APP capability catalog. */
public final class CgCapabilityCatalogAdapter implements DeviceCapabilityCatalog {

    private final List<DeviceProfileView> profiles;
    private final Map<String, DeviceProfileView> profilesByModelId;

    public CgCapabilityCatalogAdapter(@NonNull CgSdk sdk) {
        Objects.requireNonNull(sdk, "sdk");
        this.profiles = project(sdk);
        Map<String, DeviceProfileView> index = new LinkedHashMap<>();
        for (DeviceProfileView profile : profiles) {
            index.put(profile.modelId(), profile);
        }
        this.profilesByModelId = Map.copyOf(index);
    }

    @NonNull
    @Override
    public List<DeviceProfileView> models() {
        return profiles;
    }

    @NonNull
    @Override
    public Optional<DeviceProfileView> model(@NonNull String modelId) {
        Objects.requireNonNull(modelId, "modelId");
        return Optional.ofNullable(profilesByModelId.get(modelId));
    }

    @NonNull
    private static List<DeviceProfileView> project(@NonNull CgSdk sdk) {
        List<DeviceProfileView> projected = new ArrayList<>();
        for (CgDevice.Product product : sdk.products()) {
            List<DeviceCapabilityView> capabilities = new ArrayList<>();
            for (CgDevice.Capability capability : product.capabilities()) {
                capabilities.add(CgValueMapper.toCapabilityView(
                        sdk.feature(product.modelId(), capability)));
            }
            projected.add(new DeviceProfileView(
                    product.modelId(), product.displayName(), List.copyOf(capabilities)));
        }
        return List.copyOf(projected);
    }
}
