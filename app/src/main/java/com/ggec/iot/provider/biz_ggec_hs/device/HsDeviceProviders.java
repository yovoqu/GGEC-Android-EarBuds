package com.ggec.iot.provider.biz_ggec_hs.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.provider.biz_ggec_hs.record.HsRecordAdapter;
import com.yovo.biz_ggec_hs.YoHsSdk;

import java.util.Objects;

/**
 * 一次 {@code YoHsSdk} 实例的生命周期持有者，装配为统一的 {@link DeviceDriverPort}。
 */
public final class HsDeviceProviders {

    private final YoHsSdk sdk;
    private final HsDeviceDriver driver;

    private HsDeviceProviders(@NonNull YoHsSdk sdk) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        HsCapabilityCatalogAdapter catalog = new HsCapabilityCatalogAdapter(sdk);
        HsRecordAdapter record = new HsRecordAdapter(sdk);
        this.driver = new HsDeviceDriver(sdk, catalog, record);
    }

    @NonNull
    public static HsDeviceProviders open(@NonNull Context context) {
        return new HsDeviceProviders(YoHsSdk.open(context));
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
