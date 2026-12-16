package com.ggec.iot.data.device.json;

import androidx.annotation.NonNull;

import com.ggec.iot.data.json.JsonValues;
import com.ggec.iot.data.store.DocumentFormatException;

import org.json.JSONObject;

import java.util.Objects;

/**
 * 持久化 DTO：单台设备的静态身份资产（严禁包含电量、固件或能力实时值）。
 */
record DeviceDto(
        String modelId,
        String bleAddress,
        IdentityDto identity,
        String alias,
        long lastSeenMillis) {

    DeviceDto {
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(bleAddress, "bleAddress");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(alias, "alias");
    }

    @NonNull
    JSONObject toJson() {
        JSONObject root = new JSONObject();
        JsonValues.put(root, "modelId", modelId);
        JsonValues.put(root, "bleAddress", bleAddress);
        JsonValues.put(root, "identity", identity.toJson());
        JsonValues.put(root, "alias", alias);
        JsonValues.put(root, "lastSeenMillis", lastSeenMillis);
        return root;
    }

    @NonNull
    static DeviceDto fromJson(@NonNull JSONObject root, @NonNull String path) {
        String modelId = JsonValues.requiredString(root, "modelId");
        String bleAddress = JsonValues.requiredString(root, "bleAddress");
        if (modelId.isBlank() || bleAddress.isBlank()) {
            throw new DocumentFormatException(path, "modelId and bleAddress must not be blank");
        }
        JSONObject identityObj = root.optJSONObject("identity");
        if (identityObj == null) {
            throw new DocumentFormatException(path + ".identity", "identity is missing");
        }
        IdentityDto identity = IdentityDto.fromJson(identityObj);
        String alias = JsonValues.requiredString(root, "alias");
        long lastSeenMillis = JsonValues.requiredLong(root, "lastSeenMillis");
        if (lastSeenMillis < 0L) {
            throw new DocumentFormatException(path + ".lastSeenMillis", "lastSeenMillis must not be negative");
        }
        return new DeviceDto(modelId, bleAddress, identity, alias, lastSeenMillis);
    }
}
