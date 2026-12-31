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
import java.util.function.Predicate;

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

    private static byte[] buildAdPacketWithNameAndManufacturer(String localName,
                                                               String manufacturer,
                                                               boolean nameFirst) {
        byte[] nameBytes = localName != null ? localName.getBytes(StandardCharsets.UTF_8) : null;
        byte[] mfgBytes = manufacturer.getBytes(StandardCharsets.UTF_8);
        int nameFieldLen = nameBytes != null ? (2 + nameBytes.length) : 0;
        int mfgFieldLen = 2 + mfgBytes.length;
        byte[] packet = new byte[3 + nameFieldLen + mfgFieldLen];
        int offset = 0;
        // Flags: LE General Discoverable
        packet[offset++] = 0x02;
        packet[offset++] = 0x01;
        packet[offset++] = 0x06;
        if (nameFirst && nameBytes != null) {
            packet[offset++] = (byte) (nameBytes.length + 1);
            packet[offset++] = 0x09;
            System.arraycopy(nameBytes, 0, packet, offset, nameBytes.length);
            offset += nameBytes.length;
        }
        packet[offset++] = (byte) (mfgBytes.length + 1);
        packet[offset++] = (byte) 0xFF;
        System.arraycopy(mfgBytes, 0, packet, offset, mfgBytes.length);
        offset += mfgBytes.length;
        if (!nameFirst && nameBytes != null) {
            packet[offset++] = (byte) (nameBytes.length + 1);
            packet[offset++] = 0x09;
            System.arraycopy(nameBytes, 0, packet, offset, nameBytes.length);
        }
        return packet;
    }

    private static class FakeBleScan implements WyBleScanPort {
        Predicate<byte[]> advMatcher;
        Listener listener;
        boolean started;
        boolean stopped;

        @Override
        public void start(@NonNull Predicate<byte[]> advertisingMatcher,
                          @NonNull Listener listener) {
            this.advMatcher = advertisingMatcher;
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

        void emitRaw(byte[] rawBytes, String bleName, String address, int rssi, long timestamp) {
            if (listener == null) {
                return;
            }
            if (advMatcher != null && advMatcher.test(rawBytes)) {
                listener.onDeviceFound(bleName != null ? bleName : "", address, rssi, timestamp);
            }
        }

        void emitDevice(String advMarker, String bleName, String address, int rssi, long timestamp) {
            if (advMarker == null) {
                emitRaw(new byte[0], bleName, address, rssi, timestamp);
                return;
            }
            emitRaw(buildAdPacket(0xFF, advMarker), bleName, address, rssi, timestamp);
        }

        void emitFinished() {
            if (listener != null) {
                listener.onScanStopped();
            }
        }
    }

    @Test
    public void testAdvFilterAcceptsGgecAndLegacyMarkersAndDisplaysScannedBleName() {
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

        // 1. 非 WY 标识或仅在 AD Type 0x09 出现必须被忽略
        bleScan.emitDevice("HS01_Earbuds", "HS01_Earbuds", "11:22:33:44:55:01", -60, 1000L);
        bleScan.emitDevice("WY01_Old", "WY01_Old", "11:22:33:44:55:02", -55, 1001L);
        bleScan.emitDevice("Other_BT", "Other_BT", "11:22:33:44:55:03", -50, 1002L);
        bleScan.emitDevice("GGEC_OTHER", "GGEC_OTHER", "11:22:33:44:55:07", -50, 1002L);
        bleScan.emitDevice(null, "NoAdv", "11:22:33:44:55:04", -40, 1003L);
        bleScan.emitRaw(buildAdPacket(0x09, "GGEC"), "GGEC", "11:22:33:44:55:08", -45, 1003L);
        bleScan.emitRaw(buildAdPacket(0x09, "GGEC_CES"), "GGEC_CES", "11:22:33:44:55:05", -45, 1003L);
        bleScan.emitRaw(buildAdPacket(0x09, "GGEC CES"), "GGEC CES", "11:22:33:44:55:06", -45, 1003L);

        assertEquals(0, updates.size());

        // 2. 新版实机广播包：0x0201060C09575930312D4C696C696C6905FF47474543
        //    (Flags=0x06, 0x09="WY01-Lilili", 0xFF="GGEC")
        byte[] realWy01Packet = new byte[]{
                0x02, 0x01, 0x06,
                0x0C, 0x09, 0x57, 0x59, 0x30, 0x31, 0x2D, 0x4C, 0x69, 0x6C, 0x69, 0x6C, 0x69,
                0x05, (byte) 0xFF, 0x47, 0x47, 0x45, 0x43
        };
        assertEquals("GGEC", WyClassicScanner.extractAdvMarkerFromRaw(realWy01Packet));
        bleScan.emitRaw(realWy01Packet, "WY01-Lilili", "AA:BB:CC:DD:EE:01", -70, 1004L);
        assertEquals(1, updates.size());
        assertEquals(1, updates.get(0).size());
        assertEquals("WY01", updates.get(0).get(0).modelId());
        assertEquals("AA:BB:CC:DD:EE:01", updates.get(0).get(0).radios().classicAddress());
        assertEquals("WY01-Lilili", updates.get(0).get(0).radios().bleName());
        assertEquals("", updates.get(0).get(0).radios().classicName());
        assertEquals("WY01-Lilili", updates.get(0).get(0).radios().displayName());

        // 3. 兼容旧版 GGEC_CES / GGEC CES 与未广播 BLE 名称时保持空串不兜底，并保持首次发现顺序
        bleScan.emitDevice("GGEC_CES", "WY01_BLE_02", "AA:BB:CC:DD:EE:02", -55, 1005L);
        bleScan.emitDevice("ggec ces-pro", "", "AA:BB:CC:DD:EE:03", -50, 1006L);
        assertEquals(3, updates.size());
        List<WyScan.Found> latestList = updates.get(2);
        assertEquals(3, latestList.size());
        assertEquals("AA:BB:CC:DD:EE:01", latestList.get(0).radios().classicAddress());
        assertEquals("AA:BB:CC:DD:EE:02", latestList.get(1).radios().classicAddress());
        assertEquals("WY01_BLE_02", latestList.get(1).radios().displayName());
        assertEquals("AA:BB:CC:DD:EE:03", latestList.get(2).radios().classicAddress());
        assertEquals("", latestList.get(2).radios().bleName());
        assertEquals("", latestList.get(2).radios().classicName());
        assertEquals("", latestList.get(2).radios().displayName());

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
    public void testStartDoesNotReportBondedDevicesAndIgnoresClassicName() {
        FakeWyClassicRadio radio = new FakeWyClassicRadio();
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("GGEC CES", "AA:BB:CC:11:22:33", false));
        radio.bondedDevices.add(new WyClassicRadioPort.BondedDevice("WY01-MyBuds", "AA:BB:CC:11:22:44", true));
        radio.classicNameCache.put("AA:BB:CC:11:22:44", "WY01-StackCached");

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

        // 收到 BLE 广播后直接展示扫描到的 BLE 名称，不再使用已配对/协议栈缓存的经典名称
        bleScan.emitDevice("GGEC", "BleEarbuds-44", "AA:BB:CC:11:22:44", -55, 2000L);
        List<WyScan.Found> last = updates.get(updates.size() - 1);
        assertEquals(1, last.size());
        assertEquals("WY01", last.get(0).modelId());
        assertEquals("BleEarbuds-44", last.get(0).radios().bleName());
        assertEquals("", last.get(0).radios().classicName());
        assertEquals("BleEarbuds-44", last.get(0).radios().displayName());
        assertEquals(0, radio.startDiscoveryCalls);
    }

    @Test
    public void testVariableLocalName0x09DoesNotAffect0xFFMatchingAndUpdatesDynamically() {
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

        // 0x09 为任意长度/内容/顺序（短名、任意前缀、中文 UTF-8、位于 0xFF 之后或缺失），
        // 只要 AD Type 0xFF 包含 GGEC 即按 TLV 识别为 WY01，并动态展示当前 0x09 名称。
        byte[] packetNameBeforeMfg = buildAdPacketWithNameAndManufacturer("WY01-Lilili", "GGEC", true);
        byte[] packetRenamed = buildAdPacketWithNameAndManufacturer("我的耳机Pro", "GGEC", true);
        byte[] packetNameAfterMfg = buildAdPacketWithNameAndManufacturer("A", "GGEC", false);
        byte[] packetWithoutName = buildAdPacketWithNameAndManufacturer(null, "GGEC", true);

        assertTrue(WyClassicScanner.matchesAdvertisingData(packetNameBeforeMfg));
        assertTrue(WyClassicScanner.matchesAdvertisingData(packetRenamed));
        assertTrue(WyClassicScanner.matchesAdvertisingData(packetNameAfterMfg));
        assertTrue(WyClassicScanner.matchesAdvertisingData(packetWithoutName));

        // 同一设备 0x09 名称变化时，展示名应随新广播动态更新
        bleScan.emitRaw(packetNameBeforeMfg, "WY01-Lilili", "AA:BB:CC:DD:EE:10", -65, 1000L);
        assertEquals("WY01-Lilili", updates.get(updates.size() - 1).get(0).radios().displayName());

        bleScan.emitRaw(packetRenamed, "我的耳机Pro", "AA:BB:CC:DD:EE:10", -62, 1001L);
        assertEquals("我的耳机Pro", updates.get(updates.size() - 1).get(0).radios().displayName());

        // 另一设备 0x09 位于 0xFF 之后且为极短名称
        bleScan.emitRaw(packetNameAfterMfg, "A", "AA:BB:CC:DD:EE:11", -60, 1002L);
        assertEquals("A", updates.get(updates.size() - 1).get(1).radios().displayName());

        // 无 0x09 名称字段的设备仍被识别且名称为空串
        bleScan.emitRaw(packetWithoutName, "", "AA:BB:CC:DD:EE:12", -58, 1003L);
        assertEquals("", updates.get(updates.size() - 1).get(2).radios().displayName());
    }
}
