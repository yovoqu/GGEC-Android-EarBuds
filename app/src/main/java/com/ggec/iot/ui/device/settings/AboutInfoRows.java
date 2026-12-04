package com.ggec.iot.ui.device.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.ui.device.DeviceFormats;

import java.util.ArrayList;
import java.util.List;

/** 关于页只展示设备真实上报且非空的事实，不展示空值占位。 */
public final class AboutInfoRows {

    private AboutInfoRows() {
    }

    @NonNull
    public static List<DeviceSettingRow> build(@NonNull DeviceSnapshot snapshot) {
        List<DeviceSettingRow> rows = new ArrayList<>();
        DeviceExtras extras = snapshot.extras();
        addIfPresent(rows, R.string.device_row_model, snapshot.modelId());
        addIfPresent(rows, R.string.device_row_ble_name, snapshot.bleName());
        addIfPresent(rows, R.string.device_row_firmware, snapshot.firmware());
        if (extras.buildNo() > 0) {
            rows.add(new DeviceSettingRow.Info(R.string.device_row_build_no,
                    String.valueOf(extras.buildNo())));
        }
        addIfPresent(rows, R.string.device_row_isp_version, extras.ispVersion());
        if (extras.ispBuildNo() > 0) {
            rows.add(new DeviceSettingRow.Info(R.string.device_row_isp_build_no,
                    String.valueOf(extras.ispBuildNo())));
        }
        addIfPresent(rows, R.string.device_row_emmc_fw, extras.emmcFirmware());
        addIfPresent(rows, R.string.device_row_ble_address, snapshot.bleAddress());
        addIfPresent(rows, R.string.device_row_classic_name, snapshot.classicName());
        addIfPresent(rows, R.string.device_row_classic_address, snapshot.classicAddress());
        if (snapshot.earColor() >= 0) {
            rows.add(new DeviceSettingRow.Info(R.string.device_row_color,
                    DeviceFormats.earColor(snapshot.earColor())));
        }
        addIfPresent(rows, R.string.device_row_sn, extras.serialNumber());
        if (extras.hasStorage()) {
            rows.add(new DeviceSettingRow.Info(R.string.device_row_storage,
                    DeviceFormats.storageMb(extras.storageUsedMb(), extras.storageTotalMb(),
                            extras.storageFreeMb())));
        }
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
