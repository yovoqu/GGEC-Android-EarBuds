package com.yovo.biz_ggec_hs.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.internal.center.catalog.HsCatalogImpl;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class HsDeviceSkillTest {

    @Test
    public void hs02GetBatteryAndSetGetSwitches() throws Exception {
        Map<HsDevice.Capability, HsControl.Value> values = new EnumMap<>(HsDevice.Capability.class);
        values.put(HsDevice.Capability.GAME_MODE, new HsControl.Value.Toggle(false));
        values.put(HsDevice.Capability.WEAR_DETECT, new HsControl.Value.Toggle(true));
        values.put(HsDevice.Capability.LDAC, new HsControl.Value.Toggle(false));
        HsCatalogImpl catalog = new HsCatalogImpl();

        HsDeviceSkill.Backend backend = new HsDeviceSkill.Backend() {
            @NonNull
            @Override
            public HsControl.State connectionState() {
                return HsControl.State.READY;
            }

            @NonNull
            @Override
            public HsControl.Peer peer() {
                return new HsControl.Peer("HS02", new HsDevice.Radios("AA", "HS02-BLE", "BB", "GGEC HS02"));
            }

            @NonNull
            @Override
            public HsDevice.Snapshot snapshot() {
                return new HsDevice.Snapshot(
                        HsControl.State.READY,
                        new HsDevice.Battery(85, 90, 60, true, 0),
                        new HsDevice.Info("1.2.3", 1, HsDevice.Ear.NONE),
                        values,
                        Optional.of(new HsControl.Dual(true, "", List.of())));
            }

            @NonNull
            @Override
            public List<HsDevice.Product> products() {
                return catalog.models();
            }

            @NonNull
            @Override
            public HsControl.Outcome<HsControl.Value> read(@NonNull HsDevice.Capability capability) {
                HsControl.Value v = values.get(capability);
                return v != null
                        ? new HsControl.Outcome.Ok<>(v)
                        : new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY);
            }

            @Override
            public void write(@NonNull HsDevice.Capability capability, @NonNull HsControl.Value value,
                              @NonNull HsControl.Callback callback) {
                values.put(capability, value);
                callback.onResult(new HsControl.Outcome.Ok<>(null));
            }
        };

        HsDeviceSkill skill = new HsDeviceSkill(backend);
        DeviceSkillDescriptor desc = skill.describe();
        assertEquals("HS02", desc.modelId());
        assertTrue(desc.toSkillMarkdown().contains("dual_connection"));

        AtomicReference<DeviceSkillResult> batteryRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_BATTERY, "{}", batteryRes::set);
        assertTrue(batteryRes.get().ok());
        JSONObject batJson = new JSONObject(batteryRes.get().outputJson()).getJSONObject("battery");
        assertEquals(85, batJson.getInt("leftPercent"));
        assertEquals(90, batJson.getInt("rightPercent"));
        assertEquals(60, batJson.getInt("casePercent"));

        AtomicReference<DeviceSkillResult> setRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"game_mode\",\"enabled\":true}", setRes::set);
        assertTrue(setRes.get().ok());
        assertTrue(((HsControl.Value.Toggle) values.get(HsDevice.Capability.GAME_MODE)).enabled());

        AtomicReference<DeviceSkillResult> getRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{\"setting\":\"dual_connection\"}", getRes::set);
        assertTrue(getRes.get().ok());
        assertTrue(new JSONObject(getRes.get().outputJson()).getBoolean("enabled"));

        AtomicReference<DeviceSkillResult> badRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"unknown_switch\",\"enabled\":true}", badRes::set);
        assertFalse(badRes.get().ok());
        assertEquals("UNSUPPORTED_SETTING", badRes.get().errorCode());
    }
}
