package com.ggec.iot.ui.device.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceLiveState;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.SyncPhase;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.usecase.ListDeviceEntries;
import com.ggec.iot.ui.device.DeviceCapabilityIds;

import org.junit.Test;

import java.util.List;
import java.util.Optional;

/**
 * 验证设备首页 4 模块信息架构（体验设置 / AI / 录音与媒体 / 更多）、全版块标题与零孤立半列排布。
 */
public final class DeviceHomeUiMapperTest {

    @Test
    public void hs02SectionsAreCleanlyGroupedAndSymmetrical() {
        DeviceProfileView hs02 = new DeviceProfileView(
                "HS02",
                "HS02",
                DeviceFormFactor.EARBUDS,
                List.of(
                        cap(DeviceCapabilityIds.EQ_MODE, DeviceCapabilityGroup.MUSIC, DeviceCapabilityKind.CHOICE),
                        cap(DeviceCapabilityIds.TOUCH_TAP, DeviceCapabilityGroup.CONTROL, DeviceCapabilityKind.CHOICE),
                        cap(DeviceCapabilityIds.WEAR_DETECT, DeviceCapabilityGroup.WEAR, DeviceCapabilityKind.TOGGLE),
                        cap(DeviceCapabilityIds.GAME_MODE, DeviceCapabilityGroup.FUNCTION, DeviceCapabilityKind.TOGGLE),
                        cap(DeviceCapabilityIds.FIND_EAR, DeviceCapabilityGroup.FUNCTION, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.DUAL_CONNECTION_DEVICES, DeviceCapabilityGroup.DUAL_CONNECTION, DeviceCapabilityKind.LIST),
                        cap(DeviceCapabilityIds.RECORD_STREAM, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.ACTION),
                        cap(DeviceCapabilityIds.AI_CHAT, DeviceCapabilityGroup.AI, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.REBOOT, DeviceCapabilityGroup.ABOUT, DeviceCapabilityKind.ACTION)));

        DeviceHomeUiState state = mapLive(hs02);
        assertTrue(state.dualConnection().isPresent());
        assertEquals(4, state.sections().size());

        // 1. 体验设置：音效设置[FULL] + 控制设置 | 佩戴设置
        DeviceHomeUiState.Section exp = state.sections().get(0);
        assertEquals(R.string.device_section_experience, exp.titleRes());
        assertEquals(3, exp.cards().size());
        assertEntryCard(exp.cards().get(0), DeviceCapabilityGroup.MUSIC, DeviceHomeUiState.CardSize.FULL);
        assertEntryCard(exp.cards().get(1), DeviceCapabilityGroup.CONTROL, DeviceHomeUiState.CardSize.HALF);
        assertEntryCard(exp.cards().get(2), DeviceCapabilityGroup.WEAR, DeviceHomeUiState.CardSize.HALF);

        // 2. AI：AI 对话[FULL]
        DeviceHomeUiState.Section ai = state.sections().get(1);
        assertEquals(R.string.device_section_ai, ai.titleRes());
        assertEquals(1, ai.cards().size());
        assertPageCard(ai.cards().get(0), DeviceHomeUiMapper.PAGE_AI_CHAT, DeviceHomeUiState.CardSize.FULL);

        // 3. 录音与媒体：录音[FULL]
        DeviceHomeUiState.Section media = state.sections().get(2);
        assertEquals(R.string.device_section_media, media.titleRes());
        assertEquals(1, media.cards().size());
        assertEntryCard(media.cards().get(0), DeviceCapabilityGroup.RECORD, DeviceHomeUiState.CardSize.FULL);

        // 4. 更多：查找设备 | 本机设置 + 关于设备[FULL]
        DeviceHomeUiState.Section more = state.sections().get(3);
        assertEquals(R.string.device_section_more, more.titleRes());
        assertEquals(3, more.cards().size());
        assertPageCard(more.cards().get(0), DeviceHomeUiMapper.PAGE_FIND_DEVICE, DeviceHomeUiState.CardSize.HALF);
        assertEntryCard(more.cards().get(1), DeviceCapabilityGroup.FUNCTION, DeviceHomeUiState.CardSize.HALF);
        assertEntryCard(more.cards().get(2), DeviceCapabilityGroup.ABOUT, DeviceHomeUiState.CardSize.FULL);

        assertAllSectionsTitledAndNoOrphanHalf(state);
    }

    @Test
    public void wy01SeparatesAiAndMediaWithoutEmptySections() {
        DeviceProfileView wy01 = new DeviceProfileView(
                "WY01",
                "WY01",
                DeviceFormFactor.EARBUDS,
                List.of(
                        cap(DeviceCapabilityIds.RECORD_STREAM, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.ACTION),
                        cap(DeviceCapabilityIds.AI_CHAT, DeviceCapabilityGroup.AI, DeviceCapabilityKind.GATE),
                        cap("DEVICE_INFO", DeviceCapabilityGroup.ABOUT, DeviceCapabilityKind.GATE)));

        DeviceHomeUiState state = mapLive(wy01);
        assertFalse(state.dualConnection().isPresent());
        assertEquals(2, state.sections().size());

        DeviceHomeUiState.Section ai = state.sections().get(0);
        assertEquals(R.string.device_section_ai, ai.titleRes());
        assertPageCard(ai.cards().get(0), DeviceHomeUiMapper.PAGE_AI_CHAT, DeviceHomeUiState.CardSize.FULL);

        DeviceHomeUiState.Section media = state.sections().get(1);
        assertEquals(R.string.device_section_media, media.titleRes());
        assertEntryCard(media.cards().get(0), DeviceCapabilityGroup.RECORD, DeviceHomeUiState.CardSize.FULL);

        assertAllSectionsTitledAndNoOrphanHalf(state);
    }

    @Test
    public void hs01OmitsAiSectionAndKeepsExperienceMediaMore() {
        DeviceProfileView hs01 = new DeviceProfileView(
                "HS01",
                "HS01",
                DeviceFormFactor.EARBUDS,
                List.of(
                        cap(DeviceCapabilityIds.EQ_MODE, DeviceCapabilityGroup.MUSIC, DeviceCapabilityKind.CHOICE),
                        cap(DeviceCapabilityIds.TOUCH_TAP, DeviceCapabilityGroup.CONTROL, DeviceCapabilityKind.CHOICE),
                        cap(DeviceCapabilityIds.WEAR_DETECT, DeviceCapabilityGroup.WEAR, DeviceCapabilityKind.TOGGLE),
                        cap(DeviceCapabilityIds.GAME_MODE, DeviceCapabilityGroup.FUNCTION, DeviceCapabilityKind.TOGGLE),
                        cap(DeviceCapabilityIds.FIND_EAR, DeviceCapabilityGroup.FUNCTION, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.RECORD_LOCAL, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.ACTION),
                        cap(DeviceCapabilityIds.REBOOT, DeviceCapabilityGroup.ABOUT, DeviceCapabilityKind.ACTION)));

        DeviceHomeUiState state = mapLive(hs01);
        assertEquals(3, state.sections().size());
        assertEquals(R.string.device_section_experience, state.sections().get(0).titleRes());
        assertEquals(R.string.device_section_media, state.sections().get(1).titleRes());
        assertEquals(R.string.device_section_more, state.sections().get(2).titleRes());

        assertAllSectionsTitledAndNoOrphanHalf(state);
    }

    @Test
    public void ambiqPlacesMediaAndMoreIntoCleanTwoColumnRows() {
        DeviceProfileView ambiq = new DeviceProfileView(
                "AMBIQ",
                "AIRecord",
                DeviceFormFactor.PENDANT,
                List.of(
                        cap(DeviceCapabilityIds.RTSP_PREVIEW, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.AV_PROTOCOL_DEBUG, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.WIFI_PROVISION, DeviceCapabilityGroup.RECORD, DeviceCapabilityKind.GATE),
                        cap(DeviceCapabilityIds.HALL_DETECTION, DeviceCapabilityGroup.WEAR, DeviceCapabilityKind.TOGGLE),
                        cap("FACTORY_RESET", DeviceCapabilityGroup.ABOUT, DeviceCapabilityKind.ACTION)));

        DeviceHomeUiState state = mapLive(ambiq);
        assertEquals(3, state.sections().size());

        // 1. 体验设置：佩戴设置[FULL]
        DeviceHomeUiState.Section exp = state.sections().get(0);
        assertEquals(R.string.device_section_experience, exp.titleRes());
        assertEquals(1, exp.cards().size());
        assertEntryCard(exp.cards().get(0), DeviceCapabilityGroup.WEAR, DeviceHomeUiState.CardSize.FULL);

        // 2. 录音与媒体：会议录音 | 音视频 | 码率配置 | Live 模式
        DeviceHomeUiState.Section media = state.sections().get(1);
        assertEquals(R.string.device_section_media, media.titleRes());
        assertEquals(4, media.cards().size());
        assertPageCard(media.cards().get(0), DeviceHomeUiMapper.PAGE_RECORDED_AUDIO, DeviceHomeUiState.CardSize.HALF);
        assertPageCard(media.cards().get(1), DeviceHomeUiMapper.PAGE_AV_PROTOCOL_DEBUG, DeviceHomeUiState.CardSize.HALF);
        assertPageCard(media.cards().get(2), DeviceHomeUiMapper.PAGE_AV_PARAMS_CONFIG, DeviceHomeUiState.CardSize.HALF);
        assertPageCard(media.cards().get(3), DeviceHomeUiMapper.PAGE_RTSP_PREVIEW, DeviceHomeUiState.CardSize.HALF);

        // 3. 更多：OTA | 关于设备
        DeviceHomeUiState.Section more = state.sections().get(2);
        assertEquals(R.string.device_section_more, more.titleRes());
        assertEquals(2, more.cards().size());
        assertPageCard(more.cards().get(0), DeviceHomeUiMapper.PAGE_OTA, DeviceHomeUiState.CardSize.HALF);
        assertEntryCard(more.cards().get(1), DeviceCapabilityGroup.ABOUT, DeviceHomeUiState.CardSize.HALF);

        assertAllSectionsTitledAndNoOrphanHalf(state);
    }

    @Test
    public void emptyRosterMapsToEmptyNoDevicesPhase() {
        DeviceProfileView profile = new DeviceProfileView("HS02", "HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceHomeUiMapper mapper = new DeviceHomeUiMapper(singleCatalog(profile));

        DeviceHomeUiState state = mapper.map(DeviceRosterView.empty(), List.of());
        assertTrue(state.phase() instanceof DeviceHomePhase.EmptyNoDevices);
        assertTrue(state.title().isEmpty());
        assertTrue(state.sections().isEmpty());
        assertTrue(state.devices().isEmpty());
    }

    @Test
    public void disconnectedRosterMapsToDisconnectedWithRosterAndClearsRealtimeValues() {
        DeviceId id = new DeviceId("HS02", "AA:00:00:00:00:01");
        DeviceProfileView profile = new DeviceProfileView("HS02", "HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02"), "", 100L);
        DeviceInfoSnapshot archived = DeviceInfoSnapshot.archived(record, profile);
        DeviceHomeUiMapper mapper = new DeviceHomeUiMapper(singleCatalog(profile));

        DeviceHomeUiState state = mapper.map(new DeviceRosterView(List.of(archived), id), List.of());
        assertTrue(state.phase() instanceof DeviceHomePhase.DisconnectedWithRoster);
        assertEquals(id.key(), state.phase().targetKey());
        assertEquals("HS02", state.title());
        assertTrue(state.sections().isEmpty());
        assertFalse(state.statusOnline());
        assertEquals(BatterySnapshot.unknown(), state.battery());
        assertEquals(1, state.devices().size());
        assertFalse(state.devices().get(0).connected());
        assertFalse(state.devices().get(0).connecting());
    }

    @Test
    public void connectingDeviceMapsToConnectingPhaseInsteadOfEmptyState() {
        DeviceId id = new DeviceId("HS02", "AA:00:00:00:00:01");
        DeviceProfileView profile = new DeviceProfileView("HS02", "HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02"), "我的耳机", 100L);
        DeviceInfoSnapshot connecting = new DeviceInfoSnapshot(
                id, record, profile, RecordOrigin.ARCHIVED,
                DeviceLiveState.empty(ConnectionState.CONNECTING));
        DeviceHomeUiMapper mapper = new DeviceHomeUiMapper(singleCatalog(profile));

        DeviceHomeUiState state = mapper.map(new DeviceRosterView(List.of(connecting), id), List.of());
        assertTrue(state.phase() instanceof DeviceHomePhase.Connecting);
        assertEquals(id.key(), state.phase().targetKey());
        assertEquals("我的耳机", state.title());
        assertEquals(R.string.device_connect_in_progress, state.statusTextRes());
        assertFalse(state.statusOnline());
        assertTrue(state.sections().isEmpty());
        assertEquals(BatterySnapshot.unknown(), state.battery());
        assertEquals(1, state.devices().size());
        assertTrue(state.devices().get(0).connecting());
        assertFalse(state.devices().get(0).connected());
    }

    @Test
    public void syncingLiveDeviceMapsToSyncingPhase() {
        DeviceId id = new DeviceId("HS02", "AA:00:00:00:00:01");
        DeviceProfileView profile = new DeviceProfileView("HS02", "HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02"), "", 100L);
        DeviceLiveState live = new DeviceLiveState(
                ConnectionState.READY,
                SyncPhase.SYNCING,
                DeviceFacts.unknown(),
                DeviceState.empty(),
                Optional.empty(),
                List.of());
        DeviceInfoSnapshot snapshot = new DeviceInfoSnapshot(id, record, profile, RecordOrigin.LIVE, live);
        DeviceHomeUiMapper mapper = new DeviceHomeUiMapper(singleCatalog(profile));

        DeviceHomeUiState state = mapper.map(new DeviceRosterView(List.of(snapshot), id), List.of());
        assertTrue(state.phase() instanceof DeviceHomePhase.Syncing);
        assertTrue(state.statusOnline());
        assertEquals(R.string.device_state_syncing, state.statusTextRes());
    }

    @Test
    public void failedAttemptMapsToConnectFailedPhaseWithTargetAndFailure() {
        DeviceId id = new DeviceId("HS02", "AA:00:00:00:00:01");
        DeviceProfileView profile = new DeviceProfileView("HS02", "HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02"), "", 100L);
        DeviceInfoSnapshot archived = DeviceInfoSnapshot.archived(record, profile);
        DeviceHomeUiMapper mapper = new DeviceHomeUiMapper(singleCatalog(profile));

        DeviceHomeUiState state = mapper.map(
                new DeviceRosterView(List.of(archived), id),
                List.of(),
                new DeviceHomeUiMapper.FailedAttempt(id.key(), DeviceFailure.TIMEOUT));
        assertTrue(state.phase() instanceof DeviceHomePhase.ConnectFailed);
        DeviceHomePhase.ConnectFailed failed = (DeviceHomePhase.ConnectFailed) state.phase();
        assertEquals(id.key(), failed.targetKey());
        assertEquals(DeviceFailure.TIMEOUT, failed.failure());
        assertFalse(state.statusOnline());
        assertTrue(state.sections().isEmpty());
    }

    private static DeviceHomeUiState mapLive(DeviceProfileView profile) {
        DeviceId id = new DeviceId(profile.modelId(), "AA:00:00:00:00:01");
        DeviceRecord record = new DeviceRecord(
                id,
                new DeviceIdentity(profile.displayName(), "AA:00:00:00:00:02", profile.displayName()),
                "",
                1000L);
        DeviceLiveState live = new DeviceLiveState(
                ConnectionState.READY,
                SyncPhase.SYNCED,
                new DeviceFacts(
                        BatterySnapshot.wholeDevice(90, false),
                        WearState.UNKNOWN,
                        DeviceFacts.UNKNOWN_INT,
                        List.of(),
                        List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "1.0.0"))),
                DeviceState.empty(),
                Optional.empty(),
                List.of());
        DeviceInfoSnapshot snapshot = new DeviceInfoSnapshot(
                id, record, profile, RecordOrigin.LIVE, live);
        DeviceCapabilityCatalog catalog = singleCatalog(profile);
        List<DeviceEntry> entries = new ListDeviceEntries(catalog).execute(id);
        return new DeviceHomeUiMapper(catalog).map(new DeviceRosterView(List.of(snapshot), id), entries);
    }

    private static DeviceCapabilityCatalog singleCatalog(DeviceProfileView profile) {
        return new DeviceCapabilityCatalog() {
            @Override
            public List<DeviceProfileView> models() {
                return List.of(profile);
            }

            @Override
            public Optional<DeviceProfileView> model(String modelId) {
                return profile.modelId().equals(modelId) ? Optional.of(profile) : Optional.empty();
            }
        };
    }

    private static DeviceCapabilityView cap(String id, DeviceCapabilityGroup group, DeviceCapabilityKind kind) {
        return new DeviceCapabilityView(id, id, group, kind, List.of(), Optional.empty());
    }

    private static void assertEntryCard(DeviceHomeUiState.Card card,
                                        DeviceCapabilityGroup group,
                                        DeviceHomeUiState.CardSize size) {
        assertTrue(card instanceof DeviceHomeUiState.EntryCard);
        DeviceHomeUiState.EntryCard entry = (DeviceHomeUiState.EntryCard) card;
        assertEquals(group, entry.group());
        assertEquals(size, entry.size());
    }

    private static void assertPageCard(DeviceHomeUiState.Card card,
                                       String pageId,
                                       DeviceHomeUiState.CardSize size) {
        assertTrue(card instanceof DeviceHomeUiState.PageCard);
        DeviceHomeUiState.PageCard page = (DeviceHomeUiState.PageCard) card;
        assertEquals(pageId, page.pageId());
        assertEquals(size, page.size());
    }

    private static void assertAllSectionsTitledAndNoOrphanHalf(DeviceHomeUiState state) {
        for (DeviceHomeUiState.Section section : state.sections()) {
            assertTrue("Visible section must have a title", section.hasTitle());
            assertFalse("Emitted section must not be empty", section.cards().isEmpty());
            int halfRun = 0;
            for (DeviceHomeUiState.Card card : section.cards()) {
                if (card.size() == DeviceHomeUiState.CardSize.HALF) {
                    halfRun++;
                } else {
                    assertEquals("HALF run before FULL card must be even", 0, halfRun % 2);
                    halfRun = 0;
                }
            }
            assertEquals("Trailing HALF run must be even (zero orphan half cards)", 0, halfRun % 2);
        }
    }
}
