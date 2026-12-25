package com.ggec.iot.ui.device.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.ui.device.DeviceFormats;

import java.util.ArrayList;
import java.util.List;

/**
 * 关于页设备信息行构造器（直接消费单一真相源 {@link DeviceInfoSnapshot}）。
 *
 * <p>架构原则：</p>
 * <ul>
 *   <li>基础身份信息（型号、蓝牙名称/地址）来自 {@code DeviceRecord}。</li>
 *   <li>设备属性（{@link DeviceFacts#attributes()}）与版本信息（{@link DeviceFacts#versions()}）
 *       完全由 Biz 侧决定展示哪些条目与顺序；已声明但尚未获取到数值的条目统一以
 *       {@link DeviceFormats#UNKNOWN}（{@code "--"}）展示。</li>
 * </ul>
 */
public final class AboutInfoRows {

    private AboutInfoRows() {
    }

    @NonNull
    public static List<DeviceSettingRow> build(@NonNull DeviceInfoSnapshot snapshot) {
        List<DeviceSettingRow> rows = new ArrayList<>();
        DeviceFacts facts = snapshot.facts();
        DeviceIdentity identity = snapshot.identity();

        addIfPresent(rows, R.string.device_row_model, snapshot.id().modelId());
        for (DeviceInfoItem attr : facts.attributes()) {
            if (!attr.label().isBlank()) {
                rows.add(new DeviceSettingRow.Attribute(
                        attr.key(), attr.label(), DeviceFormats.textOrUnknown(attr.value().trim())));
            }
        }
        for (DeviceInfoItem version : facts.versions()) {
            if (!version.label().isBlank()) {
                rows.add(new DeviceSettingRow.Version(
                        version.key(), version.label(), DeviceFormats.textOrUnknown(version.value().trim())));
            }
        }
        addIfPresent(rows, R.string.device_row_ble_name, identity.bleName());
        addIfPresent(rows, R.string.device_row_ble_address, snapshot.id().address());
        addIfPresent(rows, R.string.device_row_classic_name, identity.classicName());
        addIfPresent(rows, R.string.device_row_classic_address, identity.classicAddress());
        return List.copyOf(rows);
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
