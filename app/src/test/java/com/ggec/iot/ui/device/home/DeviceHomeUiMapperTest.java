package com.ggec.iot.ui.device.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceStatus;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.ui.device.WriteState;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 设备首页：标题/电量/状态；正文按 HarmonyOS 版块分流成卡片（整列 / 半列），开关卡与入口卡按性质归位。
 */
public final class DeviceHomeUiMapperTest {

    private static final long NOW = 10_000_000L;
    private static final DeviceId ID = new DeviceId("HS02", "AA:BB:CC:DD:EE:02");

    private static final DeviceHomeUiMapper MAPPER = new DeviceHomeUiMapper(new DeviceCapabilityCatalog() {
        @Override
        public List<DeviceProfileView> models() {
            return List.of(new DeviceProfileView("HS02", "HS 系列耳机", capabilities()));
        }

        @Override
        public Optional<DeviceProfileView> model(String modelId) {
            return models().stream().filter(p -> p.modelId().equals(modelId)).findFirst();
        }
    });

    @Test
    public void connectedDeviceGetsTitleBatteryAndStatus() {
        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(live()), Optional.of(ID)), entries(), Map.of());

        assertEquals("Vidda V12", state.title());
        assertEquals(80, state.battery().left());
        assertTrue(state.battery().caseCharging());
        assertEquals(R.string.device_state_ready, state.statusTextRes());
        assertTrue(state.statusOnline());
        assertTrue(state.hasContent());
    }

    @Test
    public void connectingDeviceHidesBattery() {
        DeviceRecord connecting = new DeviceRecord(ID, "", identity(),
                new DeviceStatus(RecordOrigin.LIVE, ConnectionState.CONNECTING, NOW),
                new DeviceFacts(new BatterySnapshot(80, 70, 60, true), "1.0.3",
                        WearState.UNKNOWN, 2),
                new DeviceState(Map.of()));
        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(connecting), Optional.of(ID)), entries(), Map.of());

        assertEquals(BatterySnapshot.unknown(), state.battery());
        assertEquals(R.string.device_state_connecting, state.statusTextRes());
        assertFalse(state.statusOnline());
    }

    /** 六个固定版块，卡片按性质与宽度归位（含半列入口卡）。 */
    @Test
    public void sectionsCarryTheHarmonyOsGrouping() {
        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(live()), Optional.of(ID)), entries(), Map.of());
        assertEquals(6, state.sections().size());

        // 0 设备连接中心：双连接（整列入口卡）
        assertEquals(R.string.device_section_connection, state.sections().get(0).titleRes());
        assertEquals(List.of(DeviceCapabilityGroup.DUAL_CONNECTION), entryGroups(state.sections().get(0)));
        // 1 声音：仅音乐入口（音量自适应归「本机设置」，不在首页）
        assertEquals(R.string.device_section_sound, state.sections().get(1).titleRes());
        assertEquals(List.of(), toggleIds(state.sections().get(1)));
        assertEquals(List.of(DeviceCapabilityGroup.MUSIC), entryGroups(state.sections().get(1)));
        // 2 交互：游戏模式已移到「本机设置」，这里只剩控制入口
        assertEquals(R.string.device_section_interaction, state.sections().get(2).titleRes());
        assertEquals(List.of(), toggleIds(state.sections().get(2)));
        assertEquals(List.of(DeviceCapabilityGroup.CONTROL), entryGroups(state.sections().get(2)));
        // 3 佩戴：独立「佩戴设置」入口（不再内联开关）
        assertEquals(R.string.device_section_wear, state.sections().get(3).titleRes());
        assertEquals(List.of(), toggleIds(state.sections().get(3)));
        assertEquals(1, countPageCard(state.sections().get(3)));
        // 4 AI：独立「AI 对话」入口（HS02 / WY01 支持）
        assertEquals(R.string.device_section_ai, state.sections().get(4).titleRes());
        assertEquals(List.of(), toggleIds(state.sections().get(4)));
        assertEquals(1, countPageCard(state.sections().get(4)));
        // 5 更多：查找设备页面卡 + 本机设置/录音/关于设备（共 4 张 → 偶数全两列）
        assertEquals(R.string.device_section_more, state.sections().get(5).titleRes());
        assertEquals(1, countPageCard(state.sections().get(5)));
        List<DeviceHomeUiState.EntryCard> moreEntries = entryCards(state.sections().get(5));
        assertEquals(3, moreEntries.size());
        assertEquals(DeviceHomeUiState.CardSize.HALF, moreEntries.get(0).size());
        assertEquals(DeviceHomeUiState.CardSize.HALF, moreEntries.get(1).size());
        assertEquals(DeviceHomeUiState.CardSize.HALF, moreEntries.get(2).size());
    }

    @Test
    public void noInlineTogglesOnHome() {
        Map<String, DeviceHomeUiState.WriteSlot> writes = Map.of("WEAR_DETECT",
                new DeviceHomeUiState.WriteSlot(
                        WriteState.SENDING, Optional.of(true)));

        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(live()), Optional.of(ID)), entries(), writes);

        for (DeviceHomeUiState.Section section : state.sections()) {
            assertTrue(toggleIds(section).isEmpty());
        }
    }

    @Test
    public void disconnectedRosterKeepsTheDropdownButNoContent() {
        DeviceRecord archived = new DeviceRecord(ID, "", identity(),
                DeviceStatus.archived(NOW - 60_000L), DeviceFacts.unknown(),
                new DeviceState(Map.of()));

        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(archived), Optional.empty()), List.of(), Map.of());

        assertTrue(state.title().isEmpty());
        assertFalse(state.hasContent());
        assertEquals(R.string.device_home_disconnected_body, state.emptyBodyRes());
    }

    @Test
    public void anEmptyRosterUsesTheFirstRunEmptyCopy() {
        DeviceHomeUiState state = MAPPER.map(DeviceRoster.empty(), List.of(), Map.of());
        assertEquals(R.string.device_home_empty_body, state.emptyBodyRes());
        assertTrue(state.devices().isEmpty());
    }

    @Test
    public void modelWithoutFindEarHidesFindDevicePageCard() {
        DeviceId wyId = new DeviceId("WY01", "C4:D7:DC:48:31:9B");
        DeviceHomeUiMapper wyMapper = new DeviceHomeUiMapper(new DeviceCapabilityCatalog() {
            @Override
            public List<DeviceProfileView> models() {
                return List.of(new DeviceProfileView("WY01", "WY01", List.of(
                        new DeviceCapabilityView("AI_CHAT", "AI 对话", DeviceCapabilityGroup.AI,
                                DeviceCapabilityKind.GATE, List.of(), Optional.empty()))));
            }

            @Override
            public Optional<DeviceProfileView> model(String modelId) {
                return models().stream().filter(p -> p.modelId().equals(modelId)).findFirst();
            }
        });
        DeviceRecord wyRecord = new DeviceRecord(wyId, "",
                new DeviceIdentity("WY01-Lilili", "C4:D7:DC:48:31:9B", ""),
                new DeviceStatus(RecordOrigin.LIVE, ConnectionState.READY, NOW),
                new DeviceFacts(new BatterySnapshot(80, 90, 100, false), "", WearState.UNKNOWN, 0),
                new DeviceState(Map.of()));
        List<DeviceEntry> wyEntries = List.of(
                new DeviceEntry(DeviceCapabilityGroup.RECORD, 1),
                new DeviceEntry(DeviceCapabilityGroup.ABOUT, 2));

        DeviceHomeUiState state = wyMapper.map(
                new DeviceRoster(List.of(wyRecord), Optional.of(wyId)), wyEntries, Map.of());

        assertEquals(0, countPageCard(state.sections().get(3))); // 无佩戴设置
        assertEquals(1, countPageCard(state.sections().get(4))); // 有 AI 对话
        assertEquals(0, countPageCard(state.sections().get(5))); // 无查找设备
        assertEquals(2, entryCards(state.sections().get(5)).size());
    }

    @Test
    public void earbudsUsesEarbudsHeroAndThreeBatterySlots() {
        DeviceHomeUiState state = MAPPER.map(
                new DeviceRoster(List.of(live()), Optional.of(ID)), entries(), Map.of());

        assertEquals(R.drawable.ic_device_earbuds_placeholder, state.heroVisual().imageRes());
        assertEquals(R.string.device_type_earbuds, state.heroVisual().formLabelRes());
        assertEquals(3, state.batterySlots().size());
        assertEquals(R.string.device_battery_left, state.batterySlots().get(0).labelRes());
        assertEquals(80, state.batterySlots().get(0).level());
        assertEquals(R.string.device_battery_right, state.batterySlots().get(1).labelRes());
        assertEquals(70, state.batterySlots().get(1).level());
        assertEquals(R.string.device_battery_case, state.batterySlots().get(2).labelRes());
        assertEquals(60, state.batterySlots().get(2).level());
        assertTrue(state.batterySlots().get(2).charging());
    }

    @Test
    public void pendantUsesPendantHeroAndWholeDeviceBatterySlot() {
        DeviceId recId = new DeviceId("REC01", "11:22:33:44:55:99");
        DeviceHomeUiMapper recMapper = new DeviceHomeUiMapper(new DeviceCapabilityCatalog() {
            @Override
            public List<DeviceProfileView> models() {
                return List.of(new DeviceProfileView("REC01", "AI 吊坠",
                        DeviceFormFactor.PENDANT, List.of()));
            }

            @Override
            public Optional<DeviceProfileView> model(String modelId) {
                return models().stream().filter(p -> p.modelId().equals(modelId)).findFirst();
            }
        });
        DeviceRecord recRecord = new DeviceRecord(recId, "",
                new DeviceIdentity("AI-Pendant", "11:22:33:44:55:99", ""),
                new DeviceStatus(RecordOrigin.LIVE, ConnectionState.READY, NOW),
                new DeviceFacts(BatterySnapshot.wholeDevice(85, true), "1.0.0",
                        WearState.UNKNOWN, 0, DeviceExtras.TEMP_NORMAL),
                new DeviceState(Map.of()));

        DeviceHomeUiState state = recMapper.map(
                new DeviceRoster(List.of(recRecord), Optional.of(recId)), List.of(), Map.of());

        assertEquals(R.drawable.ic_device_pendant_placeholder, state.heroVisual().imageRes());
        assertEquals(R.string.device_type_pendant, state.heroVisual().formLabelRes());
        assertEquals(1, state.batterySlots().size());
        assertEquals(R.string.device_battery_device, state.batterySlots().get(0).labelRes());
        assertEquals(85, state.batterySlots().get(0).level());
        assertTrue(state.batterySlots().get(0).charging());
        assertEquals(DeviceExtras.TEMP_NORMAL, state.temperatureStatus());
    }

    @Test
    public void wifiProvisionCapabilityShowsPageCardInMoreSection() {
        DeviceId recId = new DeviceId("REC01", "11:22:33:44:55:99");
        DeviceHomeUiMapper recMapper = new DeviceHomeUiMapper(new DeviceCapabilityCatalog() {
            @Override
            public List<DeviceProfileView> models() {
                return List.of(new DeviceProfileView("REC01", "AI 吊坠",
                        DeviceFormFactor.PENDANT, List.of(
                        new DeviceCapabilityView("WIFI_PROVISION", "WiFi 配网",
                                DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.GATE,
                                List.of(), Optional.empty()))));
            }

            @Override
            public Optional<DeviceProfileView> model(String modelId) {
                return models().stream().filter(p -> p.modelId().equals(modelId)).findFirst();
            }
        });
        DeviceRecord recRecord = new DeviceRecord(recId, "",
                new DeviceIdentity("AI-Pendant", "11:22:33:44:55:99", ""),
                new DeviceStatus(RecordOrigin.LIVE, ConnectionState.READY, NOW),
                new DeviceFacts(BatterySnapshot.wholeDevice(85, false), "1.0.0",
                        WearState.UNKNOWN, 0),
                new DeviceState(Map.of()));

        DeviceHomeUiState state = recMapper.map(
                new DeviceRoster(List.of(recRecord), Optional.of(recId)),
                List.of(new DeviceEntry(DeviceCapabilityGroup.RECORD, 1)),
                Map.of());

        DeviceHomeUiState.Section more = state.sections().get(5);
        assertEquals(R.string.device_section_more, more.titleRes());
        assertEquals(1, countPageCard(more));
        boolean found = more.cards().stream()
                .filter(c -> c instanceof DeviceHomeUiState.PageCard)
                .map(c -> (DeviceHomeUiState.PageCard) c)
                .anyMatch(c -> DeviceHomeUiMapper.PAGE_WIFI_PROVISION.equals(c.pageId()));
        assertTrue(found);
    }

    private static int countPageCard(DeviceHomeUiState.Section section) {
        return (int) section.cards().stream()
                .filter(c -> c instanceof DeviceHomeUiState.PageCard).count();
    }

    private static List<DeviceHomeUiState.EntryCard> entryCards(DeviceHomeUiState.Section section) {        return section.cards().stream()
                .filter(c -> c instanceof DeviceHomeUiState.EntryCard)
                .map(c -> (DeviceHomeUiState.EntryCard) c).toList();
    }

    private static List<DeviceCapabilityGroup> entryGroups(DeviceHomeUiState.Section section) {
        return entryCards(section).stream().map(DeviceHomeUiState.EntryCard::group).toList();
    }

    private static List<String> toggleIds(DeviceHomeUiState.Section section) {
        return section.cards().stream()
                .filter(c -> c instanceof DeviceHomeUiState.ToggleCard)
                .map(c -> ((DeviceHomeUiState.ToggleCard) c).capabilityId()).toList();
    }

    private static List<DeviceEntry> entries() {
        return List.of(
                new DeviceEntry(DeviceCapabilityGroup.DUAL_CONNECTION, 2),
                new DeviceEntry(DeviceCapabilityGroup.MUSIC, 3),
                new DeviceEntry(DeviceCapabilityGroup.CONTROL, 9),
                new DeviceEntry(DeviceCapabilityGroup.FUNCTION, 4),
                new DeviceEntry(DeviceCapabilityGroup.RECORD, 4),
                new DeviceEntry(DeviceCapabilityGroup.ABOUT, 3));
    }

    private static List<DeviceCapabilityView> capabilities() {
        return List.of(
                new DeviceCapabilityView("GAME_MODE", "游戏模式", DeviceCapabilityGroup.CONTROL,
                        DeviceCapabilityKind.TOGGLE, List.of(), Optional.empty()),
                new DeviceCapabilityView("WEAR_DETECT", "佩戴检测", DeviceCapabilityGroup.CONTROL,
                        DeviceCapabilityKind.TOGGLE, List.of(), Optional.empty()),
                new DeviceCapabilityView("AI_CHAT", "AI 对话", DeviceCapabilityGroup.AI,
                        DeviceCapabilityKind.GATE, List.of(), Optional.empty()),
                new DeviceCapabilityView("VOLUME_ADAPTIVE", "音量自适应", DeviceCapabilityGroup.MUSIC,
                        DeviceCapabilityKind.TOGGLE, List.of(), Optional.empty()),
                new DeviceCapabilityView("FIND_EAR", "查找耳机", DeviceCapabilityGroup.FUNCTION,
                        DeviceCapabilityKind.ACTION, List.of(), Optional.empty()));
    }

    private static DeviceRecord live() {
        return new DeviceRecord(ID, "", identity(),
                new DeviceStatus(RecordOrigin.LIVE, ConnectionState.READY, NOW),
                new DeviceFacts(new BatterySnapshot(80, 70, 60, true), "1.0.3",
                        WearState.UNKNOWN, 2),
                new DeviceState(Map.of("GAME_MODE", new ControlValue.Toggle(true))));
    }

    private static DeviceIdentity identity() {
        return new DeviceIdentity("Vidda V12", "11:22:33:44:55:66", "");
    }
}
