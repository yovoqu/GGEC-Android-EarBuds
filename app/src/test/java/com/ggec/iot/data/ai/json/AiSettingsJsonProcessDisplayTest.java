package com.ggec.iot.data.ai.json;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;

import org.json.JSONObject;
import org.junit.Test;

public final class AiSettingsJsonProcessDisplayTest {

    @Test
    public void roundTripsProcessDisplayModeAndDefaultsMissingFieldToDefault() throws Exception {
        AiSettingsJson codec = new AiSettingsJson();
        AiSettings detailed = AiSettingsChanges.processDisplayMode(AiProcessDisplayMode.DETAILED)
                .apply(AiSettings.EMPTY);

        String encoded = codec.encode(detailed);
        AiSettings decoded = codec.decode(encoded);
        assertEquals(AiProcessDisplayMode.DETAILED, decoded.preferences().processDisplayMode());

        // 向后兼容：已存在的 v7 设置 JSON 缺少 processDisplayMode 字段时自动回退 DEFAULT
        JSONObject root = new JSONObject(encoded);
        root.getJSONObject("preferences").remove("processDisplayMode");
        AiSettings legacyDecoded = codec.decode(root.toString());
        assertEquals(AiProcessDisplayMode.DEFAULT, legacyDecoded.preferences().processDisplayMode());
    }
}
