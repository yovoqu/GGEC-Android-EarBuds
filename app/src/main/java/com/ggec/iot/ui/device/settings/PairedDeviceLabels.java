package com.ggec.iot.ui.device.settings;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.PairedDeviceView;

/** 已配对设备的展示词汇：设备类型与业务状态各一处映射。 */
public final class PairedDeviceLabels {

    private PairedDeviceLabels() {
    }

    @StringRes
    public static int type(@NonNull PairedDeviceView.PairedDeviceType type) {
        return switch (type) {
            case OTHER -> R.string.device_paired_type_other;
            case PHONE -> R.string.device_paired_type_phone;
            case COMPUTER -> R.string.device_paired_type_computer;
            case PAD -> R.string.device_paired_type_pad;
            case TV -> R.string.device_paired_type_tv;
            case WEARABLE -> R.string.device_paired_type_wearable;
        };
    }

    @StringRes
    public static int business(@NonNull PairedDeviceView.PairedBusiness business) {
        return switch (business) {
            case IDLE -> R.string.device_paired_business_idle;
            case MUSIC -> R.string.device_paired_business_music;
            case CALL -> R.string.device_paired_business_call;
        };
    }

    @DrawableRes
    public static int icon(@NonNull PairedDeviceView.PairedDeviceType type) {
        return switch (type) {
            case OTHER -> R.drawable.ic_paired_device_other;
            case PHONE -> R.drawable.ic_paired_device_phone;
            case COMPUTER -> R.drawable.ic_paired_device_computer;
            case PAD -> R.drawable.ic_paired_device_pad;
            case TV -> R.drawable.ic_paired_device_tv;
            case WEARABLE -> R.drawable.ic_paired_device_wearable;
        };
    }
}
