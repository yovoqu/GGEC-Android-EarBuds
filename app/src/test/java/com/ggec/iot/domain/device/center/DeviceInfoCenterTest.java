package com.ggec.iot.domain.device.center;

import com.ggec.iot.domain.device.center.strategy.DeviceSyncStrategyRegistry;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.SyncPhase;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.testing.device.FakeDeviceDriverPort;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 验证每台设备独立的 {@link DeviceInfoCenter}：
 * <ul>
 *   <li>不同机型按各自 {@code DeviceSyncStrategy} 编排首次拉取（HS02 拉 CORE+DUAL，WY01 拉 CORE，AMBIQ 拉 CORE+RECORD_STATUS）。</li>
 *   <li>超时自动重试一次。</li>
 *   <li>设备主动上报实时合入。</li>
 *   <li>断连立即清空全部实时态并作废在途同步。</li>
 * </ul>
 */
public final class DeviceInfoCenterTest {

    private static final DeviceCapabilityView DUAL_CAP = new DeviceCapabilityView(
            "DUAL_CONNECTION_DEVICES", "Dual",
            DeviceCapabilityGroup.DUAL_CONNECTION, DeviceCapabilityKind.LIST,
            List.of(), Optional.empty());

    @Test
    public void hs02StrategyFetchesCoreAndDualConnectionOnReady() {
        DeviceProfileView hs02Profile = new DeviceProfileView(
                "HS02", "GGEC HS02", DeviceFormFactor.EARBUDS, List.of(DUAL_CAP));
        FakeDeviceDriverPort driver = new FakeDeviceDriverPort("hs", List.of(hs02Profile));
        DeviceRecord record = new DeviceRecord(
                new DeviceId("HS02", "AA:BB:CC:DD:EE:01"),
                new DeviceIdentity("HS02_BLE", "AA:BB:CC:DD:EE:02", "HS02_CLASSIC"),
                "",
                1000L);
        DeviceInfoCenter center = new DeviceInfoCenter(
                record, hs02Profile, DeviceSyncStrategyRegistry.createDefault().resolve("HS02"));

        assertEquals(RecordOrigin.ARCHIVED, center.current().origin());
        assertEquals(SyncPhase.IDLE, center.current().syncPhase());

        center.onReady(driver);

        assertEquals(List.of(RefreshScope.CORE, RefreshScope.DUAL_CONNECTION), driver.fetchedScopes);
        assertEquals(SyncPhase.SYNCED, center.current().syncPhase());
        assertTrue(center.current().isLive());
    }

    @Test
    public void wy01StrategyRetriesCoreOnceOnTimeoutAndMergesActiveReport() {
        DeviceProfileView wyProfile = new DeviceProfileView(
                "WY01", "GGEC WY01", DeviceFormFactor.EARBUDS, List.of());
        FakeDeviceDriverPort driver = new FakeDeviceDriverPort("wy", List.of(wyProfile));
        AtomicInteger attempts = new AtomicInteger();
        driver.fetchHandler = (scope, cb) -> {
            if (attempts.incrementAndGet() == 1) {
                cb.accept(new DeviceWriteResult.Failed(DeviceFailure.TIMEOUT));
            } else {
                cb.accept(new DeviceWriteResult.Ok());
            }
        };
        DeviceRecord record = new DeviceRecord(
                new DeviceId("WY01", "11:22:33:44:55:66"),
                new DeviceIdentity("WY01", "11:22:33:44:55:66", "WY01"),
                "我的耳机",
                2000L);
        DeviceInfoCenter center = new DeviceInfoCenter(
                record, wyProfile, DeviceSyncStrategyRegistry.createDefault().resolve("WY01"));

        center.onReady(driver);

        assertEquals(List.of(RefreshScope.CORE, RefreshScope.CORE), driver.fetchedScopes);
        assertEquals(SyncPhase.SYNCED, center.current().syncPhase());
        assertEquals("我的耳机", center.current().displayName());

        // 模拟设备主动上报电量和控制值
        DeviceFacts facts = new DeviceFacts(
                new BatterySnapshot(85, 90, 100, true),
                WearState.NOT_WORN,
                DeviceFacts.UNKNOWN_INT,
                List.of(),
                List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "1.2.3")));
        DeviceSnapshot report = new DeviceSnapshot(
                ConnectionState.READY, "WY01",
                facts,
                "11:22:33:44:55:66", "WY01", "11:22:33:44:55:66", "WY01",
                new DeviceState(Map.of("EQ_MODE", new ControlValue.Choice("1"))),
                Optional.empty(), List.of());
        center.onDriverSnapshot(report);

        DeviceInfoSnapshot live = center.current();
        assertEquals(85, live.facts().battery().left());
        assertEquals(List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "1.2.3")), live.facts().versions());
        assertEquals(Optional.of(new ControlValue.Choice("1")), live.state().value("EQ_MODE"));

        // 断连：清空全部实时态，仅保留静态身份与别名
        center.onDisconnected();
        DeviceInfoSnapshot archived = center.current();
        assertFalse(archived.isLive());
        assertEquals(RecordOrigin.ARCHIVED, archived.origin());
        assertEquals(SyncPhase.IDLE, archived.syncPhase());
        assertEquals(BatterySnapshot.unknown(), archived.facts().battery());
        assertTrue(archived.facts().versions().isEmpty());
        assertTrue(archived.state().values().isEmpty());
        assertEquals("我的耳机", archived.displayName());
    }

    @Test
    public void recordStrategyFetchesCoreAndRecordStatus() {
        DeviceProfileView ambiqProfile = new DeviceProfileView(
                "AMBIQ", "AIRecord", DeviceFormFactor.PENDANT, List.of());
        FakeDeviceDriverPort driver = new FakeDeviceDriverPort("record", List.of(ambiqProfile));
        DeviceRecord record = new DeviceRecord(
                new DeviceId("AMBIQ", "CC:DD:EE:FF:00:11"),
                new DeviceIdentity("bes_bl", "", ""),
                "",
                3000L);
        DeviceInfoCenter center = new DeviceInfoCenter(
                record, ambiqProfile, DeviceSyncStrategyRegistry.createDefault().resolve("AMBIQ"));

        center.onReady(driver);

        assertEquals(List.of(RefreshScope.CORE, RefreshScope.RECORD_STATUS), driver.fetchedScopes);
        assertEquals(SyncPhase.SYNCED, center.current().syncPhase());
    }
}
