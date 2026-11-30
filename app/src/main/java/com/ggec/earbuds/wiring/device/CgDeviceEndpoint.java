package com.ggec.earbuds.wiring.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.earbuds.domain.device.model.DeviceTransport;
import com.ggec.earbuds.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.earbuds.domain.device.port.DeviceLinkPort;
import com.ggec.earbuds.domain.device.port.RecordPort;
import com.ggec.earbuds.provider.biz_ggec_cg.device.CgDeviceProviders;

import java.util.Objects;

/**
 * CG01 眼镜端点：一个 {@code CgSdk} 实例，走 BLE 自定义通道（{@link DeviceTransport#BLE_CG}）。
 * 机型不在本类列出——目录来自 SDK 自身产品表，端点只负责生命周期与端口暴露。
 */
public final class CgDeviceEndpoint implements DeviceEndpoint {

    private final CgDeviceProviders providers;

    public CgDeviceEndpoint(@NonNull Context context) {
        this.providers = CgDeviceProviders.open(Objects.requireNonNull(context, "context"));
    }

    @NonNull
    @Override
    public DeviceTransport transport() {
        return DeviceTransport.BLE_CG;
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

    @Override
    public void close() {
        providers.close();
    }
}
