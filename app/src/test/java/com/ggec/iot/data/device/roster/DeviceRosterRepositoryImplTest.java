package com.ggec.iot.data.device.roster;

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
import static org.junit.Assert.assertTrue;

public final class DeviceRosterRepositoryImplTest {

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
    public void updatesPersistAndReloadCleanly() {
        MemoryStore store = new MemoryStore();
        DeviceRosterRepositoryImpl repo = new DeviceRosterRepositoryImpl(store, "roster.json", Runnable::run);
        assertTrue(repo.current().isEmpty());

        DeviceId id = new DeviceId("WY01", "11:22:33:44:55:66");
        DeviceRecord record = new DeviceRecord(
                id, new DeviceIdentity("WY01", "11:22:33:44:55:66", "WY01"), "书房耳机", 999L);
        repo.update(r -> r.upsert(record, true));

        DeviceRosterRepositoryImpl reloaded = new DeviceRosterRepositoryImpl(store, "roster.json", Runnable::run);
        assertEquals(repo.current(), reloaded.current());
        assertEquals("书房耳机", reloaded.current().find(id).orElseThrow().alias());
    }
}
