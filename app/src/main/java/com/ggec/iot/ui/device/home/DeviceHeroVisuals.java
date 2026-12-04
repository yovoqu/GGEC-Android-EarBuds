package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceFormFactor;

/**
 * 设备卡片主视觉解析器：把「设备形态/型号 → 卡片主图与标签」从 {@link DeviceHeroSectionView}
 * 解耦出来。后续接入真实机型渲染图时，只需在此扩展映射表。
 */
public final class DeviceHeroVisuals {

    private DeviceHeroVisuals() {
    }

    @NonNull
    public static DeviceHomeUiState.HeroVisual resolve(@Nullable DeviceFormFactor formFactor,
                                                       @Nullable String modelId) {
        DeviceFormFactor resolved = formFactor == null ? DeviceFormFactor.EARBUDS : formFactor;
        return switch (resolved) {
            case PENDANT -> new DeviceHomeUiState.HeroVisual(
                    R.drawable.ic_device_pendant_placeholder,
                    R.string.device_hero_pendant_desc,
                    R.string.device_type_pendant);
            case EARBUDS -> new DeviceHomeUiState.HeroVisual(
                    R.drawable.ic_device_earbuds_placeholder,
                    R.string.device_hero_image_desc,
                    R.string.device_type_earbuds);
        };
    }
}
