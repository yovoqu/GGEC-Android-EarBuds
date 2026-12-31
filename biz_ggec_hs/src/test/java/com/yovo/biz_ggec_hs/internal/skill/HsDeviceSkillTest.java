package com.yovo.biz_ggec_hs.internal.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.internal.center.catalog.HsCatalogImpl;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillErrorCategory;
import com.yovo.lib_device_skill.DeviceSkillExecutionGuard;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.json.JSONObject;
import org.junit.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class HsDeviceSkillTest {

    @Test
    public void hs02GetBatteryAndSetGetSwitchesUseCachedSnapshotAndStrictSchemas() throws Exception {
        Map<HsDevice.Capability, HsControl.Value> values = new EnumMap<>(HsDevice.Capability.class);
        values.put(HsDevice.Capability.GAME_MODE, new HsControl.Value.Toggle(false));
        values.put(HsDevice.Capability.WEAR_DETECT, new HsControl.Value.Toggle(true));
        values.put(HsDevice.Capability.LDAC, new HsControl.Value.Toggle(false));
        HsCatalogImpl catalog = new HsCatalogImpl();
        AtomicInteger readCalls = new AtomicInteger();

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
                readCalls.incrementAndGet();
                HsControl.Value v = values.get(capability);
                return v != null
                        ? new HsControl.Outcome.Ok<>(v)
                        : new HsControl.Outcome.Err<>(HsControl.Failure.NOT_READY);
            }

            @Override
            public void write(
                    @NonNull HsDevice.Capability capability,
                    @NonNull HsControl.Value value,
                    @NonNull HsControl.Callback callback) {
                values.put(capability, value);
                callback.onResult(new HsControl.Outcome.Ok<>(null));
            }
        };

        HsDeviceSkill skill = new HsDeviceSkill(backend);
        DeviceSkillDescriptor desc = skill.describe();
        assertEquals("HS02", desc.modelId());
        assertTrue(desc.toSkillMarkdown().contains("dual_connection"));
        assertEquals(4, desc.operations().size());
        for (DeviceSkillOperation op : desc.operations()) {
            assertFalse(op.outputSchemaJson().isBlank());
            assertFalse(op.compactUsageHint().isBlank());
            assertFalse(new JSONObject(op.inputSchemaJson()).getBoolean("additionalProperties"));
            new JSONObject(op.outputSchemaJson());
            switch (op.name()) {
                case HsDeviceSkill.OP_GET_BATTERY -> assertEquals("查询耳机电量", op.title());
                case HsDeviceSkill.OP_GET_SWITCHES -> assertEquals("查询耳机设置", op.title());
                case HsDeviceSkill.OP_SET_SWITCH -> assertEquals("调节耳机设置", op.title());
                case HsDeviceSkill.OP_GET_DEVICE_INFO -> assertEquals("查询耳机信息", op.title());
                default -> throw new AssertionError("Unexpected op: " + op.name());
            }
        }

        AtomicReference<DeviceSkillResult> batteryRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_BATTERY, "{}", batteryRes::set);
        assertTrue(batteryRes.get().ok());
        assertFalse(batteryRes.get().displaySummary().isBlank());
        assertFalse(batteryRes.get().modelGuidance().isBlank());
        JSONObject batJson = new JSONObject(batteryRes.get().outputJson()).getJSONObject("battery");
        assertEquals(85, batJson.getInt("leftPercent"));
        assertEquals(90, batJson.getInt("rightPercent"));
        assertEquals(60, batJson.getInt("casePercent"));

        AtomicReference<DeviceSkillResult> allSwitches = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{}", allSwitches::set);
        assertTrue(allSwitches.get().ok());
        assertEquals(0, readCalls.get());

        AtomicReference<DeviceSkillResult> infoRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_DEVICE_INFO, "{}", infoRes::set);
        assertTrue(infoRes.get().ok());
        assertEquals(0, readCalls.get());

        AtomicReference<DeviceSkillResult> setRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"game_mode\",\"enabled\":true}", setRes::set);
        assertTrue(setRes.get().ok());
        assertFalse(setRes.get().displaySummary().isBlank());
        assertTrue(((HsControl.Value.Toggle) values.get(HsDevice.Capability.GAME_MODE)).enabled());

        AtomicReference<DeviceSkillResult> getRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{\"setting\":\"dual_connection\"}", getRes::set);
        assertTrue(getRes.get().ok());
        assertTrue(new JSONObject(getRes.get().outputJson()).getBoolean("enabled"));

        AtomicReference<DeviceSkillResult> badRes = new AtomicReference<>();
        skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"unknown_switch\",\"enabled\":true}", badRes::set);
        assertFalse(badRes.get().ok());
        assertEquals("UNSUPPORTED_SETTING", badRes.get().errorCode());
        assertNotNull(badRes.get().error());
        assertEquals(DeviceSkillErrorCategory.UNSUPPORTED, badRes.get().error().category());
    }

    @Test
    public void unknownModelAndEmptySwitchProductOmitSwitchOperations() {
        HsDeviceSkill unknownModelSkill = new HsDeviceSkill(minimalBackend(
                "HS99",
                List.of(new HsDevice.Product("HS02", "HS02", "HS", HsDevice.Type.EARBUDS,
                        Set.of(HsDevice.Capability.GAME_MODE))),
                false));

        DeviceSkillDescriptor unknownDesc = unknownModelSkill.describe();
        List<String> opNames = unknownDesc.operations().stream().map(DeviceSkillOperation::name).toList();
        assertEquals(List.of(HsDeviceSkill.OP_GET_BATTERY, HsDeviceSkill.OP_GET_DEVICE_INFO), opNames);
        assertFalse(unknownDesc.toSkillMarkdown().contains("\"enum\":[]"));

        AtomicReference<DeviceSkillResult> setRes = new AtomicReference<>();
        unknownModelSkill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"game_mode\",\"enabled\":true}", setRes::set);
        assertFalse(setRes.get().ok());
        assertEquals("UNSUPPORTED_OPERATION", setRes.get().errorCode());
        assertEquals(DeviceSkillErrorCategory.UNSUPPORTED, setRes.get().error().category());

        HsDeviceSkill emptySwitchSkill = new HsDeviceSkill(minimalBackend(
                "HS_LITE",
                List.of(new HsDevice.Product("HS_LITE", "HS_LITE", "HS", HsDevice.Type.EARBUDS,
                        Set.of(HsDevice.Capability.BATTERY, HsDevice.Capability.DEVICE_INFO))),
                false));
        List<String> liteOps = emptySwitchSkill.describe().operations().stream()
                .map(DeviceSkillOperation::name).toList();
        assertEquals(List.of(HsDeviceSkill.OP_GET_BATTERY, HsDeviceSkill.OP_GET_DEVICE_INFO), liteOps);
    }

    @Test
    public void returnsInvalidArgumentsOnMalformedJsonExtraKeysAndSuppressesDuplicateWriteCallbacks() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            HsDeviceSkill skill = new HsDeviceSkill(
                    minimalBackend(
                            "HS02",
                            List.of(new HsDevice.Product("HS02", "HS02", "HS", HsDevice.Type.EARBUDS,
                                    Set.of(HsDevice.Capability.GAME_MODE))),
                            true),
                    new DeviceSkillExecutionGuard(scheduler));

            AtomicReference<DeviceSkillResult> badGet = new AtomicReference<>();
            skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{malformed", badGet::set);
            assertFalse(badGet.get().ok());
            assertEquals("INVALID_ARGUMENTS", badGet.get().errorCode());
            assertEquals(DeviceSkillErrorCategory.VALIDATION, badGet.get().error().category());

            AtomicReference<DeviceSkillResult> extraGetKey = new AtomicReference<>();
            skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{\"setting\":\"game_mode\",\"extra\":1}", extraGetKey::set);
            assertFalse(extraGetKey.get().ok());
            assertEquals("INVALID_ARGUMENTS", extraGetKey.get().errorCode());

            AtomicReference<DeviceSkillResult> extraSetKey = new AtomicReference<>();
            skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"game_mode\",\"enabled\":true,\"extra\":1}", extraSetKey::set);
            assertFalse(extraSetKey.get().ok());
            assertEquals("INVALID_ARGUMENTS", extraSetKey.get().errorCode());

            AtomicReference<DeviceSkillResult> badSettingType = new AtomicReference<>();
            skill.execute(HsDeviceSkill.OP_GET_SWITCHES, "{\"setting\":123}", badSettingType::set);
            assertFalse(badSettingType.get().ok());
            assertEquals("INVALID_ARGUMENTS", badSettingType.get().errorCode());

            AtomicReference<DeviceSkillResult> badBattery = new AtomicReference<>();
            skill.execute(HsDeviceSkill.OP_GET_BATTERY, "{bad", badBattery::set);
            assertFalse(badBattery.get().ok());
            assertEquals("INVALID_ARGUMENTS", badBattery.get().errorCode());

            AtomicInteger calls = new AtomicInteger();
            skill.execute(HsDeviceSkill.OP_SET_SWITCH, "{\"setting\":\"game_mode\",\"enabled\":true}",
                    res -> calls.incrementAndGet());
            assertEquals(1, calls.get());
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static HsDeviceSkill.Backend minimalBackend(
            String modelId,
            List<HsDevice.Product> products,
            boolean duplicateWriteCallback) {
        return new HsDeviceSkill.Backend() {
            @NonNull
            @Override
            public HsControl.State connectionState() {
                return HsControl.State.READY;
            }

            @NonNull
            @Override
            public HsControl.Peer peer() {
                return new HsControl.Peer(modelId, new HsDevice.Radios("AA", modelId, "BB", modelId));
            }

            @NonNull
            @Override
            public HsDevice.Snapshot snapshot() {
                return new HsDevice.Snapshot(
                        HsControl.State.READY,
                        new HsDevice.Battery(80, 80, 50, false, 0),
                        new HsDevice.Info("1.0.0", 1, HsDevice.Ear.NONE),
                        Map.of(),
                        Optional.empty());
            }

            @NonNull
            @Override
            public List<HsDevice.Product> products() {
                return products;
            }

            @NonNull
            @Override
            public HsControl.Outcome<HsControl.Value> read(@NonNull HsDevice.Capability capability) {
                throw new AssertionError("Switch snapshots must not block on backend.read");
            }

            @Override
            public void write(
                    @NonNull HsDevice.Capability capability,
                    @NonNull HsControl.Value value,
                    @NonNull HsControl.Callback callback) {
                callback.onResult(new HsControl.Outcome.Ok<>(null));
                if (duplicateWriteCallback) {
                    callback.onResult(new HsControl.Outcome.Ok<>(null));
                }
            }
        };
    }
}
