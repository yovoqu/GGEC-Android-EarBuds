package com.ggec.iot.data.device.json;

import androidx.annotation.NonNull;

import com.ggec.iot.data.store.DocumentFormatException;
import com.ggec.iot.data.store.DocumentStore;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 静态台账严格版本化 JSON 读写器（version = 2）。
 *
 * <p>只持久化设备静态身份（{@link DeviceRecord}）与活动设备键；
 * 严格校验版本号，无旧版迁移分支、无 fallback 参数，损坏或版本不匹配的文档隔离到 {@code .bad}。</p>
 */
public final class DeviceRosterJson {

    public static final int VERSION = 2;

    private final DocumentStore documents;
    private final String document;

    public DeviceRosterJson(@NonNull DocumentStore documents, @NonNull String document) {
        this.documents = Objects.requireNonNull(documents, "documents");
        this.document = Objects.requireNonNull(document, "document");
    }

    @NonNull
    public Optional<DeviceRoster> read() {
        Optional<String> raw = documents.read(document);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(decode(raw.get()));
        } catch (DocumentFormatException broken) {
            documents.write(document + ".bad", raw.get());
            documents.delete(document);
            throw broken;
        }
    }

    public void write(@NonNull DeviceRoster roster) {
        documents.write(document, encode(roster));
    }

    @NonNull
    public static String encode(@NonNull DeviceRoster roster) {
        Objects.requireNonNull(roster, "roster");
        List<DeviceDto> devices = new ArrayList<>(roster.records().size());
        for (DeviceRecord record : roster.records()) {
            devices.add(toDto(record));
        }
        String activeKey = roster.activeId() != null ? roster.activeId().key() : null;
        RosterDto dto = new RosterDto(VERSION, activeKey, devices);
        return dto.toJson().toString();
    }

    @NonNull
    public static DeviceRoster decode(@NonNull String raw) {
        Objects.requireNonNull(raw, "raw");
        JSONObject root;
        try {
            root = new JSONObject(raw);
        } catch (JSONException e) {
            throw new DocumentFormatException("root", "invalid JSON: " + e.getMessage());
        }
        RosterDto dto = RosterDto.fromJson(root);
        if (dto.version() != VERSION) {
            throw new DocumentFormatException("version",
                    "unsupported roster version: " + dto.version() + " (expected " + VERSION + ")");
        }
        List<DeviceRecord> records = new ArrayList<>(dto.devices().size());
        for (DeviceDto deviceDto : dto.devices()) {
            records.add(toDomain(deviceDto));
        }
        DeviceId activeId = null;
        if (dto.activeKey() != null && !dto.activeKey().isEmpty()) {
            for (DeviceRecord record : records) {
                if (record.id().key().equals(dto.activeKey())) {
                    activeId = record.id();
                    break;
                }
            }
            if (activeId == null) {
                throw new DocumentFormatException("active", "active device not found in roster: " + dto.activeKey());
            }
        }
        return new DeviceRoster(records, activeId);
    }

    private static DeviceDto toDto(DeviceRecord record) {
        DeviceIdentity id = record.identity();
        return new DeviceDto(
                record.id().modelId(),
                record.id().address(),
                new IdentityDto(id.bleName(), id.classicAddress(), id.classicName()),
                record.alias(),
                record.lastSeenMillis());
    }

    private static DeviceRecord toDomain(DeviceDto dto) {
        DeviceId id = new DeviceId(dto.modelId(), dto.bleAddress());
        DeviceIdentity identity = new DeviceIdentity(
                dto.identity().bleName(),
                dto.identity().classicAddress(),
                dto.identity().classicName());
        return new DeviceRecord(id, identity, dto.alias(), dto.lastSeenMillis());
    }
}
