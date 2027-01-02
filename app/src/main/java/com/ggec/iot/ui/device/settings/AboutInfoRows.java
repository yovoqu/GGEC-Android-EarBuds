package com.ggec.iot.ui.device.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceInfoValue;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.ui.device.DeviceFormats;

import java.util.ArrayList;
import java.util.List;

/**
 * 关于页设备信息行构造器（直接消费单一真相源 {@link DeviceInfoSnapshot}）。
 *
 * <p>职责边界：</p>
 * <ul>
 *   <li>展示哪些设备属性与版本项由各 Biz 侧决定；本类不判断机型。</li>
 *   <li>本类是语义键（{@link DeviceInfoKey}）→ 字符串资源与原始值（{@link DeviceInfoValue}）→ 展示文案的唯一映射点，
 *       所有缺失/未上报值统一格式化为 {@link DeviceFormats#UNKNOWN}（{@code "--"}）。</li>
 * </ul>
 */
public final class AboutInfoRows {

    private AboutInfoRows() {
    }

    @NonNull
    public static List<DeviceSettingRow> build(@NonNull DeviceInfoSnapshot snapshot) {
        return build(snapshot, snapshot.profile());
    }

    @NonNull
    public static List<DeviceSettingRow> build(@NonNull DeviceInfoSnapshot snapshot,
                                               @Nullable DeviceProfileView profile) {
        List<DeviceSettingRow> rows = new ArrayList<>();
        DeviceFacts facts = snapshot.facts();
        DeviceIdentity identity = snapshot.identity();

        String modelDisplayName = (profile != null && !profile.displayName().isBlank())
                ? profile.displayName()
                : snapshot.modelDisplayName();
        addIfPresent(rows, R.string.device_row_model, modelDisplayName);
        for (DeviceInfoItem attr : facts.attributes()) {
            rows.add(new DeviceSettingRow.Attribute(
                    labelRes(attr.key()), formatValue(attr.value())));
        }
        for (DeviceInfoItem version : facts.versions()) {
            rows.add(new DeviceSettingRow.Version(
                    labelRes(version.key()), formatValue(version.value())));
        }
        addIfPresent(rows, R.string.device_row_ble_name, identity.bleName());
        addIfPresent(rows, R.string.device_row_ble_address, snapshot.id().address());
        addIfPresent(rows, R.string.device_row_classic_name, identity.classicName());
        addIfPresent(rows, R.string.device_row_classic_address, identity.classicAddress());
        return List.copyOf(rows);
    }

    @StringRes
    public static int labelRes(@NonNull DeviceInfoKey key) {
        return switch (key) {
            case FIRMWARE -> R.string.device_row_firmware;
            case BUILD_NO -> R.string.device_row_build_no;
            case HARDWARE_VERSION -> R.string.device_row_hardware_version;
            case SERIAL_NUMBER -> R.string.device_row_sn;
            case STORAGE -> R.string.device_row_storage;
            case EAR_COLOR -> R.string.device_row_color;
        };
    }

    @NonNull
    public static String formatValue(@NonNull DeviceInfoValue value) {
        if (value instanceof DeviceInfoValue.Text text) {
            return DeviceFormats.textOrUnknown(text.value().trim());
        }
        if (value instanceof DeviceInfoValue.Storage storage) {
            return DeviceFormats.storageMb(storage.usedMb(), storage.totalMb(), storage.freeMb());
        }
        return DeviceFormats.UNKNOWN;
    }

    private static void addIfPresent(@NonNull List<DeviceSettingRow> rows,
                                     @StringRes int labelRes,
                                     @Nullable String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        rows.add(new DeviceSettingRow.Info(labelRes, value));
    }
}
