package com.ggec.iot.ui.device.settings;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceLiveState;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.SyncPhase;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.ui.device.DeviceFormats;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class AboutInfoRowsTest {

    @Test
    public void buildRendersBizDeclaredAttributesAndVersionsWithPlaceholderForMissingValues() {
        List<DeviceInfoItem> attributes = List.of(
                DeviceInfoItem.text(DeviceInfoKey.SERIAL_NUMBER, "SN123456"),
                DeviceInfoItem.storage(DeviceInfoKey.STORAGE, 1024L, 59648L, 58624L));
        List<DeviceInfoItem> versions = List.of(
                DeviceInfoItem.text(DeviceInfoKey.BUILD_NO, "1.0.0_261225_105648"),
                DeviceInfoItem.text(DeviceInfoKey.HARDWARE_VERSION, "   "));
        DeviceFacts facts = new DeviceFacts(
                BatterySnapshot.wholeDevice(89, true),
                WearState.UNKNOWN,
                DeviceFacts.TEMP_NORMAL,
                attributes,
                versions);
        DeviceInfoSnapshot snapshot = infoSnapshot("AMBIQ", "55:44:33:22:11:C0", "bes_ble", facts);

        List<DeviceSettingRow> rows = AboutInfoRows.build(snapshot);

        assertEquals(7, rows.size());
        assertEquals(R.string.device_row_model, ((DeviceSettingRow.Info) rows.get(0)).titleRes());

        assertEquals(R.string.device_row_sn, ((DeviceSettingRow.Attribute) rows.get(1)).titleRes());
        assertEquals("SN123456", ((DeviceSettingRow.Attribute) rows.get(1)).value());

        assertEquals(R.string.device_row_storage, ((DeviceSettingRow.Attribute) rows.get(2)).titleRes());
        assertEquals("可用 57.3 GB / 共 58.3 GB", ((DeviceSettingRow.Attribute) rows.get(2)).value());

        assertEquals(R.string.device_row_build_no, ((DeviceSettingRow.Version) rows.get(3)).titleRes());
        assertEquals("1.0.0_261225_105648", ((DeviceSettingRow.Version) rows.get(3)).value());

        assertEquals(R.string.device_row_hardware_version, ((DeviceSettingRow.Version) rows.get(4)).titleRes());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Version) rows.get(4)).value());

        assertEquals(R.string.device_row_ble_name, ((DeviceSettingRow.Info) rows.get(5)).titleRes());
        assertEquals(R.string.device_row_ble_address, ((DeviceSettingRow.Info) rows.get(6)).titleRes());
    }

    @Test
    public void buildFormatsZeroStorageAsUnknownPlaceholder() {
        DeviceFacts facts = new DeviceFacts(
                BatterySnapshot.unknown(),
                WearState.UNKNOWN,
                DeviceFacts.UNKNOWN_INT,
                List.of(
                        DeviceInfoItem.text(DeviceInfoKey.SERIAL_NUMBER, ""),
                        DeviceInfoItem.storage(DeviceInfoKey.STORAGE, 0L, 0L, 0L)),
                List.of(DeviceInfoItem.text(DeviceInfoKey.BUILD_NO, "")));
        DeviceInfoSnapshot snapshot = infoSnapshot("AMBIQ", "55:44:33:22:11:C0", "bes_ble", facts);

        List<DeviceSettingRow> rows = AboutInfoRows.build(snapshot);

        assertEquals(6, rows.size());
        assertEquals(R.string.device_row_sn, ((DeviceSettingRow.Attribute) rows.get(1)).titleRes());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Attribute) rows.get(1)).value());
        assertEquals(R.string.device_row_storage, ((DeviceSettingRow.Attribute) rows.get(2)).titleRes());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Attribute) rows.get(2)).value());
        assertEquals(R.string.device_row_build_no, ((DeviceSettingRow.Version) rows.get(3)).titleRes());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Version) rows.get(3)).value());
    }

    @Test
    public void buildUsesBizProfileDisplayNameForModelRowAndFallsBackToModelId() {
        DeviceFacts facts = DeviceFacts.unknown();
        DeviceProfileView hs02Profile = new DeviceProfileView("HS02", "AIClip 1", List.of());
        DeviceProfileView wy01Profile = new DeviceProfileView("WY01", "AIClip 2", List.of());

        DeviceInfoSnapshot hs02WithProfile = infoSnapshot("HS02", "11:22:33:44:55:66", "HS02-BLE", facts, hs02Profile);
        List<DeviceSettingRow> hs02Rows = AboutInfoRows.build(hs02WithProfile);
        assertEquals("AIClip 1", ((DeviceSettingRow.Info) hs02Rows.get(0)).value());

        DeviceInfoSnapshot wy01WithoutProfile = infoSnapshot("WY01", "AA:BB:CC:DD:EE:FF", "WY01-BLE", facts, null);
        List<DeviceSettingRow> wy01RowsWithExplicitProfile = AboutInfoRows.build(wy01WithoutProfile, wy01Profile);
        assertEquals("AIClip 2", ((DeviceSettingRow.Info) wy01RowsWithExplicitProfile.get(0)).value());

        List<DeviceSettingRow> wy01RowsFallback = AboutInfoRows.build(wy01WithoutProfile);
        assertEquals("WY01", ((DeviceSettingRow.Info) wy01RowsFallback.get(0)).value());
    }

    private static DeviceInfoSnapshot infoSnapshot(String modelId, String bleAddress,
                                                   String bleName, DeviceFacts facts) {
        return infoSnapshot(modelId, bleAddress, bleName, facts, null);
    }

    private static DeviceInfoSnapshot infoSnapshot(String modelId, String bleAddress,
                                                   String bleName, DeviceFacts facts,
                                                   DeviceProfileView profile) {
        DeviceId id = new DeviceId(modelId, bleAddress);
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity(bleName, "", ""), "", 0L);
        DeviceLiveState live = new DeviceLiveState(
                ConnectionState.READY,
                SyncPhase.SYNCED,
                facts,
                new DeviceState(Map.of()),
                Optional.empty(),
                List.of());
        return new DeviceInfoSnapshot(id, record, profile, RecordOrigin.LIVE, live);
    }
}
