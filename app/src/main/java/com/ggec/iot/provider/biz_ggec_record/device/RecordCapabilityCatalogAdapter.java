package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.yovo.biz_ggec_record.YoRecordSdk;
import com.yovo.biz_ggec_record.model.RecordProduct;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 把 Record 产品目录投影成 APP 能力目录。录播机型无耳机设置项，能力列表为空。
 */
public final class RecordCapabilityCatalogAdapter implements DeviceCapabilityCatalog {

    private final List<DeviceProfileView> profiles;
    private final Map<String, DeviceProfileView> byModelId;

    public RecordCapabilityCatalogAdapter() {
        List<DeviceCapabilityView> avCapabilities = List.of(
                new DeviceCapabilityView(
                        "RTSP_PREVIEW",
                        "RTSP 测试",
                        DeviceCapabilityGroup.RECORD,
                        DeviceCapabilityKind.GATE,
                        List.of(),
                        Optional.empty()),
                new DeviceCapabilityView(
                        "AV_PROTOCOL_DEBUG",
                        "AV 协议调试",
                        DeviceCapabilityGroup.RECORD,
                        DeviceCapabilityKind.GATE,
                        List.of(),
                        Optional.empty()),
                new DeviceCapabilityView(
                        "WIFI_PROVISION",
                        "WiFi 配网",
                        DeviceCapabilityGroup.RECORD,
                        DeviceCapabilityKind.GATE,
                        List.of(),
                        Optional.empty()),
                new DeviceCapabilityView(
                        "WEAR_DETECT",
                        "Hall 检测",
                        DeviceCapabilityGroup.CONTROL,
                        DeviceCapabilityKind.GATE,
                        List.of(),
                        Optional.empty()),
                new DeviceCapabilityView(
                        "HALL_DETECTION",
                        "Hall 检测",
                        DeviceCapabilityGroup.CONTROL,
                        DeviceCapabilityKind.GATE,
                        List.of(),
                        Optional.empty()),
                new DeviceCapabilityView(
                        "REBOOT",
                        "恢复出厂设置",
                        DeviceCapabilityGroup.ABOUT,
                        DeviceCapabilityKind.ACTION,
                        List.of(),
                        Optional.empty()));
        List<DeviceProfileView> projected = new ArrayList<>();
        for (RecordProduct product : YoRecordSdk.products()) {
            projected.add(new DeviceProfileView(
                    product.modelId(), product.displayName(),
                    DeviceFormFactor.PENDANT, avCapabilities));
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
}
