package com.yovo.biz_ggec_wy.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillErrorCategory;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class WyDeviceSkillTest {

    @Test
    public void wyDescribeAndGetBatteryAndInfoExposeStrictSchemasAndSummaries() throws Exception {
        WyDeviceSkill skill = new WyDeviceSkill(defaultBackend());
        DeviceSkillDescriptor desc = skill.describe();
        assertEquals(2, desc.operations().size());
        for (DeviceSkillOperation op : desc.operations()) {
            assertFalse(op.outputSchemaJson().isBlank());
            assertFalse(op.compactUsageHint().isBlank());
            assertFalse(new JSONObject(op.inputSchemaJson()).getBoolean("additionalProperties"));
            assertFalse(new JSONObject(op.outputSchemaJson()).getBoolean("additionalProperties"));
            if (WyDeviceSkill.OP_GET_BATTERY.equals(op.name())) {
                assertEquals("查询耳机电量", op.title());
            } else if (WyDeviceSkill.OP_GET_DEVICE_INFO.equals(op.name())) {
                assertEquals("查询耳机信息", op.title());
            }
        }

        AtomicReference<DeviceSkillResult> res = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{}", res::set);
        assertTrue(res.get().ok());
        assertFalse(res.get().displaySummary().isBlank());
        assertFalse(res.get().modelGuidance().isBlank());
        JSONObject obj = new JSONObject(res.get().outputJson());
        assertEquals("WY01", obj.getString("model"));
        assertEquals("2.0.1", obj.getString("firmware"));
        assertEquals(70, obj.getJSONObject("battery").getInt("leftPercent"));

        AtomicReference<DeviceSkillResult> batteryRes = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_BATTERY, null, batteryRes::set);
        assertTrue(batteryRes.get().ok());
        assertFalse(batteryRes.get().displaySummary().isBlank());
        assertEquals(75, new JSONObject(batteryRes.get().outputJson()).getJSONObject("battery").getInt("rightPercent"));
    }

    @Test
    public void rejectsMalformedJsonUnexpectedArgumentsUnsupportedOpsAndDisconnectedState() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            WyDeviceSkill skill = new WyDeviceSkill(defaultBackend(), new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> malformed = new AtomicReference<>();
            skill.execute(WyDeviceSkill.OP_GET_BATTERY, "{bad-json", malformed::set);
            assertFalse(malformed.get().ok());
            assertEquals("INVALID_ARGUMENTS", malformed.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.VALIDATION, malformed.get().error().category());

            AtomicReference<DeviceSkillResult> unexpected = new AtomicReference<>();
            skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{\"extra\":1}", unexpected::set);
            assertFalse(unexpected.get().ok());
            assertEquals("INVALID_ARGUMENTS", unexpected.get().errorCode());

            AtomicReference<DeviceSkillResult> unsupported = new AtomicReference<>();
            skill.execute("wy_unknown", "{}", unsupported::set);
            assertFalse(unsupported.get().ok());
            assertEquals("UNSUPPORTED_OPERATION", unsupported.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.UNSUPPORTED, unsupported.get().error().category());

            WyDeviceSkill disconnectedSkill = new WyDeviceSkill(new WyDeviceSkill.Backend() {
                @NonNull
                @Override
                public WyControl.State connectionState() {
                    return WyControl.State.DISCONNECTED;
                }

                @NonNull
                @Override
                public WyControl.Peer peer() {
                    return new WyControl.Peer("WY01", new WyDevice.Radios("AA", "WY01", "BB", "GGEC WY01"));
                }

                @NonNull
                @Override
                public WyDevice.Snapshot snapshot() {
                    return defaultBackend().snapshot();
                }
            }, new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> disc = new AtomicReference<>();
            disconnectedSkill.execute(WyDeviceSkill.OP_GET_BATTERY, "{}", disc::set);
            assertFalse(disc.get().ok());
            assertEquals("DEVICE_NOT_CONNECTED", disc.get().errorCode());
            assertNotNull(disc.get().error());
            assertEquals(DeviceSkillErrorCategory.DISCONNECTED, disc.get().error().category());
            assertFalse(disc.get().error().retryable());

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
            assertEquals(DeviceSkillErrorCategory.INTERNAL, errorRes.get().error().category());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void describeFallsBackToModelDisplayNameWhenBleNameIsBlank() throws Exception {
        WyDeviceSkill skill = new WyDeviceSkill(new WyDeviceSkill.Backend() {
            @NonNull
            @Override
            public WyControl.State connectionState() {
                return WyControl.State.READY;
            }

            @NonNull
            @Override
            public WyControl.Peer peer() {
                return new WyControl.Peer("WY01", new WyDevice.Radios("AA", "   ", "BB", ""));
            }

            @NonNull
            @Override
            public WyDevice.Snapshot snapshot() {
                return defaultBackend().snapshot();
            }
        });

        DeviceSkillDescriptor desc = skill.describe();
        assertEquals("WY01 智能耳机", desc.displayName());

        AtomicReference<DeviceSkillResult> infoRes = new AtomicReference<>();
        skill.execute(WyDeviceSkill.OP_GET_DEVICE_INFO, "{}", infoRes::set);
        assertTrue(infoRes.get().ok());
        assertEquals("WY01 智能耳机", new JSONObject(infoRes.get().outputJson()).getString("displayName"));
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
