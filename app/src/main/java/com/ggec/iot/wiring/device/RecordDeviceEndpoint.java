package com.ggec.iot.wiring.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceTransport;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceLinkPort;
import com.ggec.iot.domain.device.port.RecordPort;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.ggec.iot.provider.biz_ggec_record.device.RecordDeviceProviders;

import java.util.Objects;

/**
 * Record（Ambiq 录播）端点：传输 {@link DeviceTransport#BLE_AV}，与 HS 的 {@code BLE} 分离。
 */
public final class RecordDeviceEndpoint implements DeviceEndpoint {

    private final RecordDeviceProviders providers;

    public RecordDeviceEndpoint(@NonNull Context context) {
        this.providers = RecordDeviceProviders.open(Objects.requireNonNull(context, "context"));
    }

    @NonNull
    @Override
    public DeviceTransport transport() {
        return DeviceTransport.BLE_AV;
    }

    @NonNull
    @Override
    public DeviceCapabilityCatalog catalog() {
        return providers.deviceCatalog();
    }

    @NonNull
    @Override
    public DeviceLinkPort link() {
        return providers.deviceLink();
    }

    @NonNull
    @Override
    public RecordPort record() {
        return providers.recordPort();
    }

    @NonNull
    public RecordControlPort recordControlPort() {
        return providers.recordControlPort();
    }

    @NonNull
    public RecordScanPort recordScanPort() {
        return providers.recordScanPort();
    }

    @Override
    public void close() {
        providers.close();
    }
}
