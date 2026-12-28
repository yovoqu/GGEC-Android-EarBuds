package com.yovo.biz_ggec_wy.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class WyDeviceSkillTest {

    @Test
    public void wyGetBatteryAndInfo() throws Exception {
        WyDeviceSkill skill = new WyDeviceSkill(new WyDeviceSkill.Backend() {
            @NonNull
            @Override
            public WyControl.State connectionState() {
                return WyControl.State.READY;
            }

            @NonNull
            @Override
            public WyControl.Peer peer() {
                return new WyControl.Peer("WY01", new WyDevice.Radios("AA", "WY01", "BB", "GGEC WY01"));
            }

            @NonNull
            @Override
            public WyDevice.Snapshot snapshot() {
                return new WyDevice.Snapshot(
                        WyControl.State.READY,
                        new WyDevice.Battery(70, 75, 50, false),
                        new WyDevice.Info("2.0.1", "HW-B"),
                        Map.of());
            }
        });

        AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{}", res::set);
        assertTrue(res.get().ok());
        JSONObject obj = new JSONObject(res.get().outputJson());
        assertEquals("WY01", obj.getString("model"));
        assertEquals("2.0.1", obj.getString("firmware"));
        assertEquals(70, obj.getJSONObject("battery").getInt("leftPercent"));
    }
}
