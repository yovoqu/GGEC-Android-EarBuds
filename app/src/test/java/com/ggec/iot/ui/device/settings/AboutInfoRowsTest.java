package com.ggec.iot.ui.device.settings;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceLiveState;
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
                new DeviceInfoItem("sn", "设备序列号", "SN123456"),
                new DeviceInfoItem("storage", "存储空间", ""));
        List<DeviceInfoItem> versions = List.of(
                new DeviceInfoItem("build_no", "版本号", "5"),
                new DeviceInfoItem("extra", "扩展版本", "   "));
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

        assertEquals("sn", ((DeviceSettingRow.Attribute) rows.get(1)).key());
        assertEquals("设备序列号", ((DeviceSettingRow.Attribute) rows.get(1)).label());
        assertEquals("SN123456", ((DeviceSettingRow.Attribute) rows.get(1)).value());

        assertEquals("storage", ((DeviceSettingRow.Attribute) rows.get(2)).key());
        assertEquals("存储空间", ((DeviceSettingRow.Attribute) rows.get(2)).label());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Attribute) rows.get(2)).value());

        assertEquals("build_no", ((DeviceSettingRow.Version) rows.get(3)).key());
        assertEquals("版本号", ((DeviceSettingRow.Version) rows.get(3)).label());
        assertEquals("5", ((DeviceSettingRow.Version) rows.get(3)).value());

        assertEquals("extra", ((DeviceSettingRow.Version) rows.get(4)).key());
        assertEquals("扩展版本", ((DeviceSettingRow.Version) rows.get(4)).label());
        assertEquals(DeviceFormats.UNKNOWN, ((DeviceSettingRow.Version) rows.get(4)).value());

        assertEquals(R.string.device_row_ble_name, ((DeviceSettingRow.Info) rows.get(5)).titleRes());
        assertEquals(R.string.device_row_ble_address, ((DeviceSettingRow.Info) rows.get(6)).titleRes());
    }

    private static DeviceInfoSnapshot infoSnapshot(String modelId, String bleAddress,
                                                   String bleName, DeviceFacts facts) {
        DeviceId id = new DeviceId(modelId, bleAddress);
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity(bleName, "", ""), "", 0L);
        DeviceLiveState live = new DeviceLiveState(
                ConnectionState.READY,
                SyncPhase.SYNCED,
                facts,
                new DeviceState(Map.of()),
                Optional.empty(),
                List.of());
        return new DeviceInfoSnapshot(id, record, null, RecordOrigin.LIVE, live);
    }
}
