package com.ggec.iot.provider.biz_ggec_wy.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.provider.biz_ggec_wy.record.WyRecordAdapter;
import com.yovo.biz_ggec_wy.YoWySdk;

import java.util.Objects;

/**
 * {@code YoWySdk} 实例的生命周期持有者，装配为统一的 {@link DeviceDriverPort}。
 */
public final class WyDeviceProviders {

    private final YoWySdk sdk;
    private final WyDeviceDriver driver;

    private WyDeviceProviders(@NonNull YoWySdk sdk) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        WyCapabilityCatalogAdapter catalog = new WyCapabilityCatalogAdapter(sdk);
        WyRecordAdapter record = new WyRecordAdapter(sdk);
        this.driver = new WyDeviceDriver(sdk, catalog, record);
    }

    @NonNull
    public static WyDeviceProviders open(@NonNull Context context) {
        return new WyDeviceProviders(YoWySdk.open(context));
    }

    @NonNull
    public DeviceDriverPort driver() {
        return driver;
    }

    public void close() {
        driver.close();
        sdk.close();
    }
}
