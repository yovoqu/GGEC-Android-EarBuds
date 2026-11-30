package com.ggec.earbuds.provider.biz_ggec_cg.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.earbuds.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.earbuds.domain.device.port.DeviceLinkPort;
import com.ggec.earbuds.domain.device.port.RecordPort;
import com.ggec.earbuds.provider.biz_ggec_cg.record.CgEmptyRecordPort;
import com.yovo.biz_ggec_cg.CgSdk;

import java.util.Objects;

/** Lifecycle holder for one CG01 {@link CgSdk} instance; exposes the three APP device ports. */
public final class CgDeviceProviders {

    private final CgSdk sdk;
    private final CgDeviceLinkAdapter link;
    private final CgCapabilityCatalogAdapter catalog;
    private final CgEmptyRecordPort record = new CgEmptyRecordPort();

    private CgDeviceProviders(@NonNull CgSdk sdk) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        this.link = new CgDeviceLinkAdapter(sdk);
        this.catalog = new CgCapabilityCatalogAdapter(sdk);
    }

    @NonNull
    public static CgDeviceProviders open(@NonNull Context context) {
        return new CgDeviceProviders(CgSdk.open(Objects.requireNonNull(context, "context")));
    }

    @NonNull
    public DeviceLinkPort deviceLink() {
        return link;
    }

    @NonNull
    public DeviceCapabilityCatalog deviceCatalog() {
        return catalog;
    }

    @NonNull
    public RecordPort recordPort() {
        return record;
    }

    public void close() {
        link.close();
        sdk.close();
    }
}
