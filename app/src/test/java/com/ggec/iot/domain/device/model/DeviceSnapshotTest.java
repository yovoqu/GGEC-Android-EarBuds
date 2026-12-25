package com.ggec.iot.domain.device.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 领域快照的构造契约：缺失语义由调用方写成显式值（{@link DeviceFacts#unknown()}、空串、空表、
 * 空 Optional），记录本身不把 null 静默补成默认值。
 */
public final class DeviceSnapshotTest {

    @Test
    public void nullRequiredFieldsAreRejectedAtConstruction() {
        assertEquals("connection", assertThrows(NullPointerException.class,
                () -> snapshot(null, "HS01", DeviceFacts.unknown(),
                        "HS01", "AA:BB:CC:00:00:01", new DeviceState(Map.of()),
                        Optional.empty(), List.of())).getMessage());
        assertEquals("facts", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", null,
                        "HS01", "AA:BB:CC:00:00:01", new DeviceState(Map.of()),
                        Optional.empty(), List.of())).getMessage());
        assertEquals("bleName", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", DeviceFacts.unknown(),
                        null, "AA:BB:CC:00:00:01", new DeviceState(Map.of()),
                        Optional.empty(), List.of())).getMessage());
        assertEquals("bleAddress", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", DeviceFacts.unknown(),
                        "HS01", null, new DeviceState(Map.of()),
                        Optional.empty(), List.of())).getMessage());
        assertEquals("state", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", DeviceFacts.unknown(),
                        "HS01", "AA:BB:CC:00:00:01", null,
                        Optional.empty(), List.of())).getMessage());
        assertEquals("dualConnection", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", DeviceFacts.unknown(),
                        "HS01", "AA:BB:CC:00:00:01", new DeviceState(Map.of()),
                        null, List.of())).getMessage());
        assertEquals("recordFiles", assertThrows(NullPointerException.class,
                () -> snapshot(ConnectionState.READY, "HS01", DeviceFacts.unknown(),
                        "HS01", "AA:BB:CC:00:00:01", new DeviceState(Map.of()),
                        Optional.empty(), null)).getMessage());
    }

    @Test
    public void idleCarriesExplicitUnknownFactsAndListData() {
        DeviceSnapshot idle = DeviceSnapshot.idle();

        assertEquals(ConnectionState.IDLE, idle.connection());
        assertEquals(DeviceFacts.unknown(), idle.facts());
        assertEquals(BatterySnapshot.UNKNOWN, idle.facts().battery().left());
        assertEquals(BatterySnapshot.UNKNOWN, idle.facts().battery().right());
        assertEquals(BatterySnapshot.UNKNOWN, idle.facts().battery().caseLevel());
        assertEquals(WearState.UNKNOWN, idle.facts().wearState());
        assertTrue(idle.facts().attributes().isEmpty());
        assertTrue(idle.facts().versions().isEmpty());
        assertEquals("", idle.bleName());
        assertEquals("", idle.bleAddress());
        assertEquals("", idle.classicAddress());
        assertEquals("", idle.classicName());
        assertTrue(idle.state().values().isEmpty());
        assertTrue(idle.dualConnection().isEmpty());
        assertTrue(idle.recordFiles().isEmpty());
        assertFalse(idle.isConnected());
    }

    @Test
    public void idleIsTheOnlyStateWithoutModelIdentity() {
        assertNull(DeviceSnapshot.idle().modelId());
    }

    @Test
    public void listDataTravelsThroughTheSnapshotWithoutCopyingFacts() {
        DualConnectionView dual = new DualConnectionView(true, "AA:BB:CC:00:00:02",
                List.of(new PairedDeviceView("Phone", "AA:BB:CC:00:00:02",
                        PairedDeviceView.PairedDeviceType.PHONE, true,
                        PairedDeviceView.PairedBusiness.IDLE, false, true)));
        List<RecordFileView> files = List.of(new RecordFileView("f1", "rec", 12, 2048L));

        DeviceFacts facts = new DeviceFacts(
                BatterySnapshot.unknown(), WearState.NOT_WORN, DeviceFacts.UNKNOWN_INT,
                List.of(),
                List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "1.0.3")));
        DeviceSnapshot snapshot = snapshot(ConnectionState.READY, "HS02", facts,
                "Vidda V11", "AA:BB:CC:00:00:01", new DeviceState(Map.of()), Optional.of(dual), files);

        assertEquals(Optional.of(dual), snapshot.dualConnection());
        assertEquals(files, snapshot.recordFiles());
        assertTrue(snapshot.isConnected());
    }

    private static DeviceSnapshot snapshot(ConnectionState connection, String modelId,
                                           DeviceFacts facts, String displayName, String bleAddress,
                                           DeviceState state,
                                           Optional<DualConnectionView> dualConnection,
                                           List<RecordFileView> recordFiles) {
        return new DeviceSnapshot(connection, modelId, facts,
                bleAddress, displayName, "", "", state,
                dualConnection, recordFiles);
    }
}
