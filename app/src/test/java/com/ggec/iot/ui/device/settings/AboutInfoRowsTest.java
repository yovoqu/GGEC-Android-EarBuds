package com.ggec.iot.ui.device.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.WearState;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class AboutInfoRowsTest {

    @Test
    public void buildOmitsEmptyAndUnknownFieldsAndIncludesVersionsSnAndStorage() {
        DeviceExtras extras = new DeviceExtras(
                "SN123456",
                5,
                "bfd6920-v2.5.0.1",
                12,
                "emmc-1.2",
                59648L,
                1024L,
                58624L,
                DeviceExtras.TEMP_NORMAL);
        DeviceSnapshot snapshot = new DeviceSnapshot(
                ConnectionState.READY,
                "AMBIQ",
                BatterySnapshot.wholeDevice(89, true),
                WearState.UNKNOWN,
                "fw-1.0.0",
                "55:44:33:22:11:C0",
                "bes_ble",
                "",
                "",
                DeviceSnapshot.UNKNOWN_EAR_COLOR,
                new DeviceState(Map.of()),
                Optional.empty(),
                List.of(),
                extras);

        List<DeviceSettingRow> rows = AboutInfoRows.build(snapshot);

        assertEquals(10, rows.size());
        assertEquals(R.string.device_row_model, ((DeviceSettingRow.Info) rows.get(0)).titleRes());
        assertEquals(R.string.device_row_ble_name, ((DeviceSettingRow.Info) rows.get(1)).titleRes());
        assertEquals(R.string.device_row_firmware, ((DeviceSettingRow.Info) rows.get(2)).titleRes());
        assertEquals("fw-1.0.0", ((DeviceSettingRow.Info) rows.get(2)).value());
        assertEquals(R.string.device_row_build_no, ((DeviceSettingRow.Info) rows.get(3)).titleRes());
        assertEquals("5", ((DeviceSettingRow.Info) rows.get(3)).value());
        assertEquals(R.string.device_row_isp_version, ((DeviceSettingRow.Info) rows.get(4)).titleRes());
        assertEquals("bfd6920-v2.5.0.1", ((DeviceSettingRow.Info) rows.get(4)).value());
        assertEquals(R.string.device_row_isp_build_no, ((DeviceSettingRow.Info) rows.get(5)).titleRes());
        assertEquals("12", ((DeviceSettingRow.Info) rows.get(5)).value());
        assertEquals(R.string.device_row_emmc_fw, ((DeviceSettingRow.Info) rows.get(6)).titleRes());
        assertEquals("emmc-1.2", ((DeviceSettingRow.Info) rows.get(6)).value());
        assertEquals(R.string.device_row_ble_address, ((DeviceSettingRow.Info) rows.get(7)).titleRes());
        assertEquals(R.string.device_row_sn, ((DeviceSettingRow.Info) rows.get(8)).titleRes());
        assertEquals(R.string.device_row_storage, ((DeviceSettingRow.Info) rows.get(9)).titleRes());
        assertEquals("可用 57.3 GB / 共 58.3 GB", ((DeviceSettingRow.Info) rows.get(9)).value());
        for (DeviceSettingRow row : rows) {
            assertFalse("--".equals(((DeviceSettingRow.Info) row).value()));
        }
    }
}
