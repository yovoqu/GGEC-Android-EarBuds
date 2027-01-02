package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.internal.variant.RecordVariantBindings;
import com.yovo.biz_ggec_record.model.RecordProduct;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Record 产品与能力目录真源。App 只读投影，不得另建第二套机型表或硬编码能力表。
 */
public final class RecordProductCatalog {

    /** Ambiq BLE 音视频录播设备。 */
    public static final String MODEL_AMBIQ = "AMBIQ";

    private static final List<RecordDevice.Feature> AMBIQ_FEATURES = buildAmbiqFeatures();

    @NonNull
    private static List<RecordDevice.Feature> buildAmbiqFeatures() {
        List<RecordDevice.Feature> features = new ArrayList<>();
        features.add(new RecordDevice.Feature(RecordDevice.Capability.AI_CHAT,
                RecordDevice.Group.AI, RecordDevice.Form.GATE));
        features.add(new RecordDevice.Feature(RecordDevice.Capability.RTSP_PREVIEW,
                RecordDevice.Group.RECORD, RecordDevice.Form.GATE));
        features.addAll(RecordVariantBindings.debugProductFeatures());
        features.add(new RecordDevice.Feature(RecordDevice.Capability.WIFI_PROVISION,
                RecordDevice.Group.RECORD, RecordDevice.Form.GATE));
        features.add(new RecordDevice.Feature(RecordDevice.Capability.HALL_DETECTION,
                RecordDevice.Group.WEAR, RecordDevice.Form.TOGGLE));
        features.add(new RecordDevice.Feature(RecordDevice.Capability.TOUCH_DETECTION,
                RecordDevice.Group.WEAR, RecordDevice.Form.TOGGLE));
        features.add(new RecordDevice.Feature(RecordDevice.Capability.FACTORY_RESET,
                RecordDevice.Group.ABOUT, RecordDevice.Form.ACTION));
        features.add(new RecordDevice.Feature(RecordDevice.Capability.BLUETOOTH_NAME,
                RecordDevice.Group.ABOUT, RecordDevice.Form.ACTION));
        return List.copyOf(features);
    }

    private static final List<RecordDevice.Product> DEVICE_PRODUCTS = List.of(
            new RecordDevice.Product(MODEL_AMBIQ, "AIRecord", AMBIQ_FEATURES));

    private static final List<RecordProduct> PRODUCTS = List.of(
            new RecordProduct(MODEL_AMBIQ, "AIRecord"));

    private RecordProductCatalog() {
    }

    @NonNull
    public static List<RecordProduct> products() {
        return PRODUCTS;
    }

    @NonNull
    public static List<RecordDevice.Product> deviceProducts() {
        return DEVICE_PRODUCTS;
    }

    @NonNull
    public static Optional<RecordDevice.Feature> feature(@NonNull String modelId,
                                                         @NonNull RecordDevice.Capability capability) {
        for (RecordDevice.Product product : DEVICE_PRODUCTS) {
            if (product.modelId().equals(modelId)) {
                for (RecordDevice.Feature feature : product.features()) {
                    if (feature.capability() == capability) {
                        return Optional.of(feature);
                    }
                }
            }
        }
        return Optional.empty();
    }

    public static boolean isKnownModel(@NonNull String modelId) {
        for (RecordProduct product : PRODUCTS) {
            if (product.modelId().equals(modelId)) {
                return true;
            }
        }
        return false;
    }
}
