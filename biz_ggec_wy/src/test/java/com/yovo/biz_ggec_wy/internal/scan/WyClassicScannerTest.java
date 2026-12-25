package com.yovo.biz_ggec_wy.internal.scan;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyScan;
import com.yovo.biz_ggec_wy.internal.center.port.WyBleScanPort;
import com.yovo.biz_ggec_wy.internal.center.port.WyClassicRadioPort;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WyClassicScannerTest {

    private static class FakeWyClassicRadio implements WyClassicRadioPort {
        final List<BondedDevice> bondedDevices = new ArrayList<>();
        final Map<String, String> classicNameCache = new HashMap<>();
        int startDiscoveryCalls;

        @NonNull
        @Override
        public List<BondedDevice> getBondedDevices() {
            return new ArrayList<>(bondedDevices);
        }

        @NonNull
        @Override
        public String resolveClassicName(@NonNull String classicAddress) {
            return classicNameCache.getOrDefault(classicAddress.trim().toUpperCase(Locale.US), "");
        }

        @Override
        public void startDiscovery(@NonNull DiscoveryListener listener) {
            startDiscoveryCalls++;
        }

        @Override
        public void stopDiscovery() {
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

    private static byte[] buildAdPacket(int adType, String value) {
        byte[] payload = value.getBytes(StandardCharsets.UTF_8);
        byte[] packet = new byte[3 + 2 + payload.length];
        // Flags: LE General Discoverable
        packet[0] = 0x02;
        packet[1] = 0x01;
        packet[2] = 0x06;
        // Target AD structure
        packet[3] = (byte) (payload.length + 1);
        packet[4] = (byte) adType;
        System.arraycopy(payload, 0, packet, 5, payload.length);
        return packet;
    }

    private static class FakeBleScan implements WyBleScanPort {
        Function<byte[], String> nameExtractor;
        Listener listener;
        boolean started;
        boolean stopped;

        @Override
        public void start(@NonNull Function<byte[], String> advertisingNameExtractor,
                          @NonNull Listener listener) {
            this.nameExtractor = advertisingNameExtractor;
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

        void emitRaw(byte[] rawBytes, String address, int rssi, long timestamp) {
            if (listener == null) {
                return;
            }
            String extracted = nameExtractor != null ? nameExtractor.apply(rawBytes) : null;
            if (extracted != null) {
                listener.onDeviceFound(extracted, address, rssi, timestamp);
            }
        }

        void emitDevice(String name, String address, int rssi, long timestamp) {
            if (name == null) {
                emitRaw(new byte[0], address, rssi, timestamp);
                return;
            }
            emitRaw(buildAdPacket(0xFF, name), address, rssi, timestamp);
        }

        void emitFinished() {
            if (listener != null) {
                listener.onScanStopped();
            }
        }
    }

    @Test
    public void testBleNameFilterAcceptsOnlyGgecCesAndPreservesDiscoveryOrder() {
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
        assertEquals("BLE 扫描期间不得并行触发经典 Inquiry", 0, radio.startDiscoveryCalls);

        // 1. 非 WY 标识或旧的 AD Type 0x09 必须被忽略
        bleScan.emitDevice("HS01_Earbuds", "11:22:33:44:55:01", -60, 1000L);
        bleScan.emitDevice("WY01_Old", "11:22:33:44:55:02", -55, 1001L);
        bleScan.emitDevice("Other_BT", "11:22:33:44:55:03", -50, 1002L);
        bleScan.emitDevice(null, "11:22:33:44:55:04", -40, 1003L);
        bleScan.emitRaw(buildAdPacket(0x09, "GGEC_CES"), "11:22:33:44:55:05", -45, 1003L);
        bleScan.emitRaw(buildAdPacket(0x09, "GGEC CES"), "11:22:33:44:55:06", -45, 1003L);

        assertEquals(0, updates.size());

        // 2. AD Type 0xFF + GGEC_CES（标准大写） -> 接受并归属 WY01；未解析 BT 名称时 classicName/displayName 为空，不用 BLE 名兜底
        bleScan.emitDevice("GGEC_CES", "AA:BB:CC:DD:EE:01", -70, 1004L);
        assertEquals(1, updates.size());
        assertEquals(1, updates.get(0).size());
        assertEquals("WY01", updates.get(0).get(0).modelId());
        assertEquals("AA:BB:CC:DD:EE:01", updates.get(0).get(0).radios().classicAddress());
        assertEquals("", updates.get(0).get(0).radios().bleName());
        assertEquals("", updates.get(0).get(0).radios().classicName());
        assertEquals("", updates.get(0).get(0).radios().displayName());

        // 3. 兼容 GGEC CES（空格）与忽略大小写/后缀 -> 接受并保持首次发现顺序（不随 RSSI 抖动重排）
        bleScan.emitDevice("ggec ces-pro", "AA:BB:CC:DD:EE:02", -50, 1005L);
        assertEquals(2, updates.size());
        List<WyScan.Found> latestList = updates.get(1);
        assertEquals(2, latestList.size());
        assertEquals("AA:BB:CC:DD:EE:01", latestList.get(0).radios().classicAddress());
        assertEquals("AA:BB:CC:DD:EE:02", latestList.get(1).radios().classicAddress());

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
    public void testStartDoesNotReportBondedDevicesWithoutBleBroadcast() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("GGEC CES", "AA:BB:CC:11:22:33", false));
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("WY01-MyBuds", "AA:BB:CC:11:22:44", true));
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("HS02-Paired", "AA:BB:CC:11:22:55", false));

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

        assertTrue("未收到 BLE 广播前不得展示已配对设备", updates.isEmpty());

        // 切换过滤规则后仍不得把未广播的已配对设备塞进列表
        scanner.setFilterRule(new WyScan.Rule(java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of("WY01"), WyScan.Rule.MIN_RSSI_UNRESTRICTED));
        assertTrue(updates.get(updates.size() - 1).isEmpty());

        // 只有真实收到 BLE 广播的设备才上报，并复用已配对的经典名称
        bleScan.emitDevice("GGEC_CES", "AA:BB:CC:11:22:44", -55, 2000L);
        List<WyScan.Found> last = updates.get(updates.size() - 1);
        assertEquals(1, last.size());
        assertEquals("WY01", last.get(0).modelId());
        assertEquals("WY01-MyBuds", last.get(0).radios().classicName());
        assertEquals("", last.get(0).radios().bleName());
        assertEquals("WY01-MyBuds", last.get(0).radios().displayName());
    }

    @Test
    public void testOutputNamePrefersBondedOrResolvedClassicNameWithoutInquiry() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("MyCustomBuds", "AA:BB:CC:DD:EE:01", false));
        radio.classicNameCache.put("AA:BB:CC:DD:EE:02", "WY01-StackCached");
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

        // 1. 已配对自定义名称设备：启动时不误报，BLE 扫到同地址时输出经典名称
        assertTrue(updates.isEmpty());
        bleScan.emitDevice("GGEC CES", "aa:bb:cc:dd:ee:01", -65, 2000L);
        assertEquals(1, updates.size());
        assertEquals("MyCustomBuds", updates.get(0).get(0).radios().classicName());
        assertEquals("", updates.get(0).get(0).radios().bleName());
        assertEquals("MyCustomBuds", updates.get(0).get(0).radios().displayName());

        // 2. 未配对但系统协议栈有经典名缓存：轻量解析命中经典名，不触发 startDiscovery
        bleScan.emitDevice("GGEC CES", "AA:BB:CC:DD:EE:02", -62, 2001L);
        assertEquals(2, updates.size());
        assertEquals("WY01-StackCached", updates.get(1).get(1).radios().classicName());
        assertEquals("WY01-StackCached", updates.get(1).get(1).radios().displayName());
        assertEquals(0, radio.startDiscoveryCalls);
    }
}
