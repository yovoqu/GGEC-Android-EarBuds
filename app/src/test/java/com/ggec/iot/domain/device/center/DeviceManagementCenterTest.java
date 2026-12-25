package com.ggec.iot.domain.device.center;

import com.ggec.iot.domain.device.center.strategy.DeviceSyncStrategyRegistry;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRoster;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.DeviceRosterRepository;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.testing.device.FakeDeviceDriverPort;

import org.junit.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 验证 {@link DeviceManagementCenter} 多设备台账 + 单活跃会话仲裁 + 每台设备独立中心生命周期。
 */
public final class DeviceManagementCenterTest {

    private static final class InMemoryRosterRepo implements DeviceRosterRepository {
        private DeviceRoster current = DeviceRoster.empty();
        private final CopyOnWriteArrayList<Consumer<DeviceRoster>> listeners = new CopyOnWriteArrayList<>();

        @Override
        public DeviceRoster current() {
            return current;
        }

        @Override
        public Subscription observe(Consumer<DeviceRoster> listener) {
            listeners.add(listener);
            listener.accept(current);
            return () -> listeners.remove(listener);
        }

        @Override
        public Subscription observeFailures(Consumer<DeviceFailure> listener) {
            return () -> { };
        }

        @Override
        public Optional<DeviceFailure> startupFailure() {
            return Optional.empty();
        }

        @Override
        public void update(UnaryOperator<DeviceRoster> change) {
            current = change.apply(current);
            for (Consumer<DeviceRoster> listener : listeners) {
                listener.accept(current);
            }
        }
    }

    @Test
    public void switchingDevicesClearsPreviousCenterAndKeepsIndependentCenters() {
        DeviceProfileView hsProfile = new DeviceProfileView(
                "HS02", "GGEC HS02", DeviceFormFactor.EARBUDS, List.of());
        DeviceProfileView wyProfile = new DeviceProfileView(
                "WY01", "GGEC WY01", DeviceFormFactor.EARBUDS, List.of());
        FakeDeviceDriverPort hsDriver = new FakeDeviceDriverPort("hs", List.of(hsProfile));
        FakeDeviceDriverPort wyDriver = new FakeDeviceDriverPort("wy", List.of(wyProfile));

        InMemoryRosterRepo repo = new InMemoryRosterRepo();
        DeviceManagementCenter center = new DeviceManagementCenter(
                repo,
                new DeviceDriverRegistry(List.of(hsDriver, wyDriver)),
                DeviceSyncStrategyRegistry.createDefault(),
                () -> 10_000L);

        DeviceTarget hsTarget = new DeviceTarget(
                new DeviceId("HS02", "AA:00:00:00:00:01"),
                new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02 Classic"));
        DeviceTarget wyTarget = new DeviceTarget(
                new DeviceId("WY01", "BB:00:00:00:00:01"),
                new DeviceIdentity("WY01", "BB:00:00:00:00:01", "WY01"));

        AtomicReference<ConnectSettlement> s1 = new AtomicReference<>();
        center.open(hsTarget, s1::set);
        hsDriver.settleReady();
        assertTrue(s1.get() instanceof ConnectSettlement.Ready);

        hsDriver.emitSnapshot(new DeviceSnapshot(
                ConnectionState.READY, "HS02",
                new DeviceFacts(
                        new BatterySnapshot(70, 75, 80, false),
                        WearState.UNKNOWN, DeviceFacts.UNKNOWN_INT,
                        List.of(DeviceInfoItem.text(DeviceInfoKey.EAR_COLOR, "1")),
                        List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "2.0.0"))),
                "AA:00:00:00:00:01", "HS02", "AA:00:00:00:00:02", "HS02 Classic",
                DeviceState.empty(), Optional.empty(), List.of()));

        DeviceInfoSnapshot hsLive = center.centerOf(hsTarget.id()).orElseThrow().current();
        assertTrue(hsLive.isLive());
        assertEquals(70, hsLive.facts().battery().left());

        // 切换到 WY01：HS02 驱动断开且其信息中心实时态立即清空
        AtomicReference<ConnectSettlement> s2 = new AtomicReference<>();
        center.open(wyTarget, s2::set);
        wyDriver.settleReady();
        assertTrue(s2.get() instanceof ConnectSettlement.Ready);
        assertEquals(1, hsDriver.disconnectCount);

        DeviceInfoSnapshot hsAfterSwitch = center.centerOf(hsTarget.id()).orElseThrow().current();
        assertFalse(hsAfterSwitch.isLive());
        assertEquals(BatterySnapshot.unknown(), hsAfterSwitch.facts().battery());
        assertTrue(hsAfterSwitch.facts().versions().isEmpty());

        // 重命名与遗忘
        center.rename(wyTarget.id(), "办公耳机");
        assertEquals("办公耳机", center.currentActive().orElseThrow().displayName());

        List<Optional<DeviceInfoSnapshot>> activeEvents = new java.util.ArrayList<>();
        center.observeActive(activeEvents::add);

        center.forget(hsTarget.id());
        assertTrue(center.centerOf(hsTarget.id()).isEmpty());
        assertEquals(1, center.currentRoster().devices().size());

        // 遗忘最后一台设备：observeActive 必须收到 Optional.empty() 通知
        center.forget(wyTarget.id());
        assertTrue(center.currentActive().isEmpty());
        assertTrue(activeEvents.get(activeEvents.size() - 1).isEmpty());
    }

    @Test
    public void newDeviceIsOnlyAddedToRosterAfterConnectReady() {
        DeviceProfileView hsProfile = new DeviceProfileView(
                "HS02", "GGEC HS02", DeviceFormFactor.EARBUDS, List.of());
        FakeDeviceDriverPort hsDriver = new FakeDeviceDriverPort("hs", List.of(hsProfile));
        InMemoryRosterRepo repo = new InMemoryRosterRepo();
        DeviceManagementCenter center = new DeviceManagementCenter(
                repo,
                new DeviceDriverRegistry(List.of(hsDriver)),
                DeviceSyncStrategyRegistry.createDefault(),
                () -> 10_000L);

        DeviceTarget hsTarget = new DeviceTarget(
                new DeviceId("HS02", "AA:00:00:00:00:01"),
                new DeviceIdentity("HS02", "AA:00:00:00:00:02", "HS02 Classic"));

        AtomicReference<ConnectSettlement> failedSettlement = new AtomicReference<>();
        center.open(hsTarget, failedSettlement::set);

        // 连接中不得写入台账或出现在设备菜单
        assertTrue(repo.current().isEmpty());
        assertTrue(center.currentRoster().isEmpty());
        assertTrue(center.centerOf(hsTarget.id()).isEmpty());

        // 连接失败后仍不得加入台账
        hsDriver.settleFailed(DeviceFailure.TIMEOUT);
        assertTrue(failedSettlement.get() instanceof ConnectSettlement.Failed);
        assertTrue(repo.current().isEmpty());
        assertTrue(center.currentRoster().isEmpty());
        assertTrue(center.centerOf(hsTarget.id()).isEmpty());

        // 再次发起连接并在 settleReady 前驱动上报 READY 快照
        AtomicReference<ConnectSettlement> readySettlement = new AtomicReference<>();
        center.open(hsTarget, readySettlement::set);
        assertTrue(repo.current().isEmpty());

        hsDriver.emitSnapshot(new DeviceSnapshot(
                ConnectionState.READY, "HS02",
                new DeviceFacts(
                        new BatterySnapshot(85, 90, 60, false),
                        WearState.UNKNOWN, DeviceFacts.UNKNOWN_INT,
                        List.of(DeviceInfoItem.text(DeviceInfoKey.EAR_COLOR, "1")),
                        List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "2.1.0"))),
                "AA:00:00:00:00:01", "HS02", "AA:00:00:00:00:02", "HS02 Classic",
                DeviceState.empty(), Optional.empty(), List.of()));
        hsDriver.settleReady();

        assertTrue(readySettlement.get() instanceof ConnectSettlement.Ready);
        assertEquals(1, repo.current().records().size());
        assertEquals(1, center.currentRoster().devices().size());
        DeviceInfoSnapshot live = center.currentActive().orElseThrow();
        assertTrue(live.isLive());
        assertEquals(85, live.facts().battery().left());
        assertEquals(List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "2.1.0")), live.facts().versions());
    }

    @Test
    public void cancellingOrSupersedingNewConnectionNeverAddsToRoster() {
        DeviceProfileView hsProfile = new DeviceProfileView(
                "HS02", "GGEC HS02", DeviceFormFactor.EARBUDS, List.of());
        FakeDeviceDriverPort hsDriver = new FakeDeviceDriverPort("hs", List.of(hsProfile));
        InMemoryRosterRepo repo = new InMemoryRosterRepo();
        DeviceManagementCenter center = new DeviceManagementCenter(
                repo,
                new DeviceDriverRegistry(List.of(hsDriver)),
                DeviceSyncStrategyRegistry.createDefault(),
                () -> 10_000L);

        DeviceTarget first = new DeviceTarget(
                new DeviceId("HS02", "AA:00:00:00:00:01"),
                new DeviceIdentity("HS02-A", "AA:00:00:00:00:02", "HS02-A Classic"));
        DeviceTarget second = new DeviceTarget(
                new DeviceId("HS02", "BB:00:00:00:00:01"),
                new DeviceIdentity("HS02-B", "BB:00:00:00:00:02", "HS02-B Classic"));

        AtomicReference<ConnectSettlement> s1 = new AtomicReference<>();
        center.open(first, s1::set);
        center.closeActive();
        assertTrue(s1.get() instanceof ConnectSettlement.Failed);
        assertTrue(repo.current().isEmpty());
        assertTrue(center.currentRoster().isEmpty());

        AtomicReference<ConnectSettlement> s2 = new AtomicReference<>();
        AtomicReference<ConnectSettlement> s3 = new AtomicReference<>();
        center.open(first, s2::set);
        center.open(second, s3::set);
        assertTrue(s2.get() instanceof ConnectSettlement.Failed);
        hsDriver.settleReady();
        assertTrue(s3.get() instanceof ConnectSettlement.Ready);

        assertEquals(1, repo.current().records().size());
        assertEquals(second.id(), repo.current().records().get(0).id());
        assertTrue(repo.current().find(first.id()).isEmpty());
    }

    @Test
    public void failedNewDevicePreservesExistingArchivedDeviceAndReconnectFailureKeepsRegisteredDevice() {
        DeviceProfileView hsProfile = new DeviceProfileView(
                "HS02", "GGEC HS02", DeviceFormFactor.EARBUDS, List.of());
        FakeDeviceDriverPort hsDriver = new FakeDeviceDriverPort("hs", List.of(hsProfile));
        InMemoryRosterRepo repo = new InMemoryRosterRepo();
        DeviceManagementCenter center = new DeviceManagementCenter(
                repo,
                new DeviceDriverRegistry(List.of(hsDriver)),
                DeviceSyncStrategyRegistry.createDefault(),
                () -> 10_000L);

        DeviceTarget existing = new DeviceTarget(
                new DeviceId("HS02", "AA:00:00:00:00:01"),
                new DeviceIdentity("HS02-A", "AA:00:00:00:00:02", "HS02-A Classic"));
        DeviceTarget failingNew = new DeviceTarget(
                new DeviceId("HS02", "BB:00:00:00:00:01"),
                new DeviceIdentity("HS02-B", "BB:00:00:00:00:02", "HS02-B Classic"));

        AtomicReference<ConnectSettlement> s1 = new AtomicReference<>();
        center.open(existing, s1::set);
        hsDriver.settleReady();
        assertTrue(s1.get() instanceof ConnectSettlement.Ready);

        // 连接一台新设备失败：原有设备转为归档态保留，新设备不入台账
        AtomicReference<ConnectSettlement> s2 = new AtomicReference<>();
        center.open(failingNew, s2::set);
        hsDriver.settleFailed(DeviceFailure.DEVICE_ERROR);
        assertTrue(s2.get() instanceof ConnectSettlement.Failed);

        assertEquals(1, repo.current().records().size());
        assertEquals(existing.id(), repo.current().records().get(0).id());
        assertFalse(center.centerOf(existing.id()).orElseThrow().current().isLive());
        assertTrue(center.centerOf(failingNew.id()).isEmpty());

        // 重连已登记设备失败：设备保留在台账中且仍为归档态
        AtomicReference<ConnectSettlement> s3 = new AtomicReference<>();
        center.open(existing, s3::set);
        assertEquals(ConnectionState.CONNECTING,
                center.centerOf(existing.id()).orElseThrow().current().connection());
        hsDriver.settleFailed(DeviceFailure.TIMEOUT);
        assertTrue(s3.get() instanceof ConnectSettlement.Failed);
        assertEquals(1, repo.current().records().size());
        assertEquals(ConnectionState.DISCONNECTED,
                center.centerOf(existing.id()).orElseThrow().current().connection());
        assertFalse(center.centerOf(existing.id()).orElseThrow().current().isLive());
    }
}
