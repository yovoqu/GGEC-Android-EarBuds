package com.ggec.iot.domain.device.model;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class DeviceRosterTest {

    private static DeviceRecord record(String address, long lastSeen, String alias) {
        return new DeviceRecord(
                new DeviceId("HS02", address),
                new DeviceIdentity("HS02_BLE", address, "HS02_CLASSIC"),
                alias,
                lastSeen);
    }

    @Test
    public void upsertReplacesByIdAndPreservesOrder() {
        DeviceRoster roster = DeviceRoster.empty()
                .upsert(record("AA:00:00:00:00:01", 100L, ""), true)
                .upsert(record("AA:00:00:00:00:02", 200L, ""), false)
                .upsert(record("AA:00:00:00:00:01", 300L, "主力机"), true);

        assertEquals(2, roster.records().size());
        DeviceRecord replaced = roster.records().get(0);
        assertEquals(300L, replaced.lastSeenMillis());
        assertEquals("主力机", replaced.alias());
        assertEquals("AA:00:00:00:00:02", roster.records().get(1).id().address());
        assertEquals(replaced.id(), roster.activeId());
    }

    @Test
    public void removeActiveClearsOrAdvancesActiveId() {
        DeviceRecord only = record("AA:00:00:00:00:01", 100L, "");
        DeviceRoster roster = new DeviceRoster(List.of(only), only.id());

        DeviceRoster next = roster.remove(only.id());
        assertTrue(next.records().isEmpty());
        assertNull(next.activeId());
    }

    @Test
    public void renameUpdatesAliasOnly() {
        DeviceRecord rec = record("AA:00:00:00:00:01", 100L, "");
        DeviceRoster roster = new DeviceRoster(List.of(rec), rec.id())
                .rename(rec.id(), "我的耳机");

        assertEquals("我的耳机", roster.find(rec.id()).orElseThrow().alias());
    }
}
