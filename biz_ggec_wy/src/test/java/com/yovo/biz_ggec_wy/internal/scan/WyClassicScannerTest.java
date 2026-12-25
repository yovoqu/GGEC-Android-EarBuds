package com.yovo.biz_ggec_wy.internal.scan;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyScan;
import com.yovo.biz_ggec_wy.internal.center.port.WyBleScanPort;
import com.yovo.biz_ggec_wy.internal.center.port.WyClassicRadioPort;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WyClassicScannerTest {

    private static class FakeWyClassicRadio implements WyClassicRadioPort {
        final List<BondedDevice> bondedDevices = new ArrayList<>();
        DiscoveryListener discoveryListener;
        boolean discoveryStopped;

        @NonNull
        @Override
        public List<BondedDevice> getBondedDevices() {
            return new ArrayList<>(bondedDevices);
        }

        @Override
        public void startDiscovery(@NonNull DiscoveryListener listener) {
            this.discoveryListener = listener;
            this.discoveryStopped = false;
        }

        @Override
        public void stopDiscovery() {
            this.discoveryStopped = true;
        }

        void emitDiscovered(String name, String address, int rssi, long timestamp) {
            if (discoveryListener != null) {
                discoveryListener.onDeviceDiscovered(name, address, rssi, timestamp);
            }
        }

        @Override
        public void connect(@NonNull String classicAddress, @NonNull SppStateListener listener) {
        }

        @Override
        public void disconnect() {
        }

        @Override
        public void connectAudioSpp(@NonNull ActionCallback callback) {
        }

        @Override
        public void disconnectAudioSpp() {
        }

        @Override
        public void sendControl(@NonNull byte[] data, @NonNull SendCallback callback) {
        }

        @Override
        public boolean isControlConnected() {
            return false;
        }

        @Override
        public boolean isAudioConnected() {
            return false;
        }

        @Override
        public boolean isClassicConnected(@NonNull String classicAddress) {
            return true;
        }

        @Override
        public void release() {
        }
    }

    private static class FakeBleScan implements WyBleScanPort {
        Listener listener;
        boolean started;
        boolean stopped;

        @Override
        public void start(@NonNull Listener listener) {
            this.listener = listener;
            this.started = true;
        }

        @Override
        public void stop() {
            this.stopped = true;
            this.started = false;
        }

        @Override
        public boolean isScanning() {
            return started;
        }

        @Override
        public void release() {
        }

        void emitDevice(String name, String address, int rssi, long timestamp) {
            if (listener != null) {
                listener.onDeviceFound(name, address, rssi, timestamp);
            }
        }

        void emitFinished() {
            if (listener != null) {
                listener.onScanStopped();
            }
        }
    }

    @Test
    public void testBleNameFilterAcceptsOnlyGgecCes() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        FakeBleScan bleScan = new FakeBleScan();
        WyClassicScanner scanner = new WyClassicScanner(radio, bleScan, Runnable::run);

        List<List<WyScan.Found>> updates = new ArrayList<>();
        AtomicBoolean finished = new AtomicBoolean(false);

        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
                updates.add(new ArrayList<>(devices));
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
                finished.set(true);
            }
        });

        assertTrue(scanner.isScanning());

        // 1. 非 GGEC CES 广播名必须被忽略
        bleScan.emitDevice("HS01_Earbuds", "11:22:33:44:55:01", -60, 1000L);
        bleScan.emitDevice("WY01_Old", "11:22:33:44:55:02", -55, 1001L);
        bleScan.emitDevice("Other_BT", "11:22:33:44:55:03", -50, 1002L);
        bleScan.emitDevice(null, "11:22:33:44:55:04", -40, 1003L);

        assertEquals(0, updates.size());

        // 2. GGEC CES（标准大写） -> 接受并归属 WY01
        bleScan.emitDevice("GGEC CES", "AA:BB:CC:DD:EE:01", -70, 1004L);
        assertEquals(1, updates.size());
        assertEquals(1, updates.get(0).size());
        assertEquals("WY01", updates.get(0).get(0).modelId());
        assertEquals("AA:BB:CC:DD:EE:01", updates.get(0).get(0).radios().classicAddress());

        // 3. 忽略大小写与后缀 -> 接受并按信号排序
        bleScan.emitDevice("ggec ces-pro", "AA:BB:CC:DD:EE:02", -50, 1005L);
        assertEquals(2, updates.size());
        List<WyScan.Found> latestList = updates.get(1);
        assertEquals(2, latestList.size());
        assertEquals("AA:BB:CC:DD:EE:02", latestList.get(0).radios().classicAddress());
        assertEquals("AA:BB:CC:DD:EE:01", latestList.get(1).radios().classicAddress());

        // 4. 扫描完成
        bleScan.emitFinished();
        assertTrue(finished.get());
        assertFalse(scanner.isScanning());
    }

    @Test
    public void testStopScan() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        FakeBleScan bleScan = new FakeBleScan();
        WyClassicScanner scanner = new WyClassicScanner(radio, bleScan, Runnable::run);

        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
            }
        });
        assertTrue(scanner.isScanning());

        scanner.stop();
        assertFalse(scanner.isScanning());
        assertTrue(bleScan.stopped);
    }

    @Test
    public void testStartReportsBondedGgecCesDevicesImmediately() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("GGEC CES", "AA:BB:CC:11:22:33", false));
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("GGEC CES-2", "AA:BB:CC:11:22:44", true));
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("HS02-Paired", "AA:BB:CC:11:22:55", false));

        WyClassicScanner scanner = new WyClassicScanner(radio, new FakeBleScan(), Runnable::run);
        List<List<WyScan.Found>> updates = new ArrayList<>();

        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
                updates.add(new ArrayList<>(devices));
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
            }
        });

        assertFalse(updates.isEmpty());
        assertEquals(2, updates.get(0).size());
    }

    @Test
    public void testFilterRuleExcludesBondedDevicesIfNotWy01() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("GGEC CES", "AA:BB:CC:11:22:33", false));

        WyClassicScanner scanner = new WyClassicScanner(radio, new FakeBleScan(), Runnable::run);
        scanner.setFilterRule(new WyScan.Rule(java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of("HS02"), WyScan.Rule.MIN_RSSI_UNRESTRICTED));

        List<List<WyScan.Found>> updates = new ArrayList<>();
        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
                updates.add(new ArrayList<>(devices));
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
            }
        });

        assertTrue("非 WY01 规则下不应上报已配对设备", updates.isEmpty() || updates.get(updates.size() - 1).isEmpty());

        scanner.setFilterRule(new WyScan.Rule(java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of("WY01"), WyScan.Rule.MIN_RSSI_UNRESTRICTED));

        assertFalse(updates.isEmpty());
        List<WyScan.Found> last = updates.get(updates.size() - 1);
        assertEquals(1, last.size());
        assertEquals("WY01", last.get(0).modelId());
    }

    @Test
    public void testOutputNamePrefersBondedClassicNameOverBleName() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("WY01_MyBuds", "AA:BB:CC:DD:EE:01", false));
        FakeBleScan bleScan = new FakeBleScan();

        WyClassicScanner scanner = new WyClassicScanner(radio, bleScan, Runnable::run);
        List<List<WyScan.Found>> updates = new ArrayList<>();
        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
                updates.add(new ArrayList<>(devices));
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
            }
        });

        // 已配对设备名不是 GGEC CES，不会在扫描开始时直接上报
        assertTrue(updates.isEmpty());

        // BLE 扫描通过 GGEC CES 发现同地址设备 -> 输出经典蓝牙名称
        bleScan.emitDevice("GGEC CES", "aa:bb:cc:dd:ee:01", -65, 2000L);
        assertEquals(1, updates.size());
        assertEquals(1, updates.get(0).size());
        assertEquals("WY01_MyBuds", updates.get(0).get(0).radios().classicName());
        assertEquals("AA:BB:CC:DD:EE:01", updates.get(0).get(0).radios().classicAddress());
    }

    @Test
    public void testClassicDiscoveryOverridesBleNameWithoutAddingUnmatchedDevices() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        FakeBleScan bleScan = new FakeBleScan();

        WyClassicScanner scanner = new WyClassicScanner(radio, bleScan, Runnable::run);
        List<List<WyScan.Found>> updates = new ArrayList<>();
        scanner.start(new WyScan.Listener() {
            @Override
            public void onUpdated(List<WyScan.Found> devices) {
                updates.add(new ArrayList<>(devices));
            }

            @Override
            public void onFailed(WyControl.Failure failure) {
            }

            @Override
            public void onFinished() {
            }
        });

        // 1. 未经 BLE 发现的经典设备不应直接进入列表
        radio.emitDiscovered("OtherClassic", "11:22:33:44:55:99", -50, 1000L);
        assertEquals(0, updates.size());

        // 2. 经典发现先到并缓存，随后 BLE 发现 -> 直接输出经典名称
        radio.emitDiscovered("WY01-Cached", "AA:BB:CC:DD:EE:02", -60, 1001L);
        assertEquals(0, updates.size());
        bleScan.emitDevice("GGEC CES", "AA:BB:CC:DD:EE:02", -62, 1002L);
        assertEquals(1, updates.size());
        assertEquals("WY01-Cached", updates.get(0).get(0).radios().classicName());

        // 3. BLE 先到回退广播名，随后经典发现到达 -> 原地更新为经典名称且后续 BLE 不回退
        bleScan.emitDevice("GGEC CES", "AA:BB:CC:DD:EE:03", -70, 1003L);
        assertEquals(2, updates.size());
        assertEquals("GGEC CES", updates.get(1).get(1).radios().classicName());

        radio.emitDiscovered("WY01-Discovered", "AA:BB:CC:DD:EE:03", -68, 1004L);
        assertEquals(3, updates.size());
        assertEquals("WY01-Discovered", updates.get(2).get(1).radios().classicName());

        bleScan.emitDevice("GGEC CES", "AA:BB:CC:DD:EE:03", -66, 1005L);
        assertEquals(4, updates.size());
        assertEquals("WY01-Discovered", updates.get(3).get(1).radios().classicName());

        scanner.stop();
        assertTrue(radio.discoveryStopped);
    }
}
