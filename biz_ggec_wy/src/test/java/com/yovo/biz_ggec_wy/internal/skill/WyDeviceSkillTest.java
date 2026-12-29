package com.yovo.biz_ggec_wy.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class WyDeviceSkillTest {

    @Test
    public void wyGetBatteryAndInfo() throws Exception {
        WyDeviceSkill skill = new WyDeviceSkill(defaultBackend());

        AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{}", res::set);
        assertTrue(res.get().ok());
        JSONObject obj = new JSONObject(res.get().outputJson());
        assertEquals("WY01", obj.getString("model"));
        assertEquals("2.0.1", obj.getString("firmware"));
        assertEquals(70, obj.getJSONObject("battery").getInt("leftPercent"));

        AtomicReference<DeviceSkillResult> batteryRes = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_BATTERY, null, batteryRes::set);
        assertTrue(batteryRes.get().ok());
        assertEquals(75, new JSONObject(batteryRes.get().outputJson()).getJSONObject("battery").getInt("rightPercent"));
    }

    @Test
    public void rejectsMalformedJsonAndUnexpectedArgumentsAndHandlesExceptions() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            WyDeviceSkill skill = new WyDeviceSkill(defaultBackend(), new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> malformed = new AtomicReference<>();
            skill.execute(WyDeviceSkill.OP_GET_BATTERY, "{bad-json", malformed::set);
            assertFalse(malformed.get().ok());
            assertEquals("INVALID_ARGUMENTS", malformed.get().errorCode());

            AtomicReference<DeviceSkillResult> unexpected = new AtomicReference<>();
            skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{\"extra\":1}", unexpected::set);
            assertFalse(unexpected.get().ok());
            assertEquals("INVALID_ARGUMENTS", unexpected.get().errorCode());

            WyDeviceSkill throwingSkill = new WyDeviceSkill(new WyDeviceSkill.Backend() {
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
                    throw new IllegalStateException("snapshot failed");
                }
            }, new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> errorRes = new AtomicReference<>();
            throwingSkill.execute(WyDeviceSkill.OP_GET_BATTERY, "{}", errorRes::set);
            assertFalse(errorRes.get().ok());
            assertEquals(DeviceSkillExecutionGuard.ERROR_EXECUTION, errorRes.get().errorCode());
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static WyDeviceSkill.Backend defaultBackend() {
        return new WyDeviceSkill.Backend() {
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
        };
    }
}
