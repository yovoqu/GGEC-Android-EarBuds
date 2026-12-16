package com.ggec.iot.domain.device.model;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 静态设备台账（纯身份列表 + 当前选中设备 ID），作为持久化仓库的唯一领域模型。
 */
public record DeviceRoster(
        List<DeviceRecord> records,
        @Nullable DeviceId activeId) {

    public DeviceRoster {
        records = List.copyOf(Objects.requireNonNull(records, "records"));
        if (activeId != null && records.stream().noneMatch(r -> r.id().equals(activeId))) {
            throw new IllegalArgumentException("activeId must exist in records: " + activeId);
        }
    }

    public static DeviceRoster empty() {
        return new DeviceRoster(List.of(), null);
    }

    public boolean isEmpty() {
        return records.isEmpty();
    }

    public Optional<DeviceRecord> find(DeviceId id) {
        if (id == null) {
            return Optional.empty();
        }
        for (DeviceRecord record : records) {
            if (record.id().equals(id)) {
                return Optional.of(record);
            }
        }
        return Optional.empty();
    }

    public Optional<DeviceRecord> active() {
        return find(activeId);
    }

    public DeviceRoster upsert(DeviceRecord record, boolean makeActive) {
        Objects.requireNonNull(record, "record");
        List<DeviceRecord> next = new ArrayList<>(records.size() + 1);
        boolean replaced = false;
        for (DeviceRecord existing : records) {
            if (existing.id().equals(record.id())) {
                next.add(record);
                replaced = true;
            } else {
                next.add(existing);
            }
        }
        if (!replaced) {
            next.add(record);
        }
        DeviceId nextActive = makeActive ? record.id() : activeId;
        return new DeviceRoster(next, nextActive);
    }

    public DeviceRoster remove(DeviceId id) {
        Objects.requireNonNull(id, "id");
        List<DeviceRecord> next = new ArrayList<>(records.size());
        for (DeviceRecord existing : records) {
            if (!existing.id().equals(id)) {
                next.add(existing);
            }
        }
        DeviceId nextActive;
        if (!id.equals(activeId)) {
            nextActive = activeId;
        } else {
            nextActive = next.isEmpty() ? null : next.get(0).id();
        }
        return new DeviceRoster(next, nextActive);
    }

    public DeviceRoster rename(DeviceId id, String alias) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(alias, "alias");
        List<DeviceRecord> next = new ArrayList<>(records.size());
        for (DeviceRecord existing : records) {
            if (existing.id().equals(id)) {
                next.add(existing.withAlias(alias));
            } else {
                next.add(existing);
            }
        }
        return new DeviceRoster(next, activeId);
    }

    public DeviceRoster selectActive(@Nullable DeviceId id) {
        if (id == null) {
            return new DeviceRoster(records, null);
        }
        if (find(id).isEmpty()) {
            return this;
        }
        return new DeviceRoster(records, id);
    }
}
