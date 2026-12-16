package com.ggec.iot.data.device.json;

import com.ggec.iot.data.store.DocumentFormatException;
import com.ggec.iot.data.store.DocumentStore;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;

import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 验证 v2 静态台账持久化：仅存静态身份，不含任何实时电量/固件/能力字段；旧版或损坏文件隔离到 .bad。
 */
public final class DeviceRosterJsonTest {

    private static final class MemoryStore implements DocumentStore {
        final Map<String, String> files = new HashMap<>();

        @Override
        public Optional<String> read(String name) {
            return Optional.ofNullable(files.get(name));
        }

        @Override
        public void write(String name, String content) {
            files.put(name, content);
        }

        @Override
        public void delete(String name) {
            files.remove(name);
        }

        @Override
        public List<String> list(String directory) {
            return List.copyOf(files.keySet());
        }
    }

    @Test
    public void roundTripPersistsOnlyStaticIdentity() {
        DeviceId id = new DeviceId("HS02", "AA:BB:CC:DD:EE:01");
        DeviceRecord record = new DeviceRecord(
                id,
                new DeviceIdentity("HS02_BLE", "AA:BB:CC:DD:EE:02", "HS02_CLASSIC"),
                "通勤耳机",
                123456L);
        DeviceRoster original = new DeviceRoster(List.of(record), id);

        String encoded = DeviceRosterJson.encode(original);
        assertFalse("v2 JSON 不得包含 battery 字段", encoded.contains("battery"));
        assertFalse("v2 JSON 不得包含 firmware 字段", encoded.contains("firmware"));
        assertFalse("v2 JSON 不得包含 facts 字段", encoded.contains("facts"));

        DeviceRoster decoded = DeviceRosterJson.decode(encoded);
        assertEquals(original, decoded);
    }

    @Test
    public void unsupportedVersionIsQuarantinedToBadFile() {
        MemoryStore store = new MemoryStore();
        store.write("roster.json", "{\"version\":1,\"devices\":[]}");
        DeviceRosterJson json = new DeviceRosterJson(store, "roster.json");

        try {
            json.read();
            fail("Expected DocumentFormatException for version 1");
        } catch (DocumentFormatException expected) {
            assertTrue(store.files.containsKey("roster.json.bad"));
            assertFalse(store.files.containsKey("roster.json"));
        }
    }
}
