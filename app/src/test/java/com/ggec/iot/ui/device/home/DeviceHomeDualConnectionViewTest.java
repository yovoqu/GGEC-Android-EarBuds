package com.ggec.iot.ui.device.home;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.domain.device.model.PairedDeviceView.PairedBusiness;
import com.ggec.iot.domain.device.model.PairedDeviceView.PairedDeviceType;

import org.junit.Test;

import java.util.List;

/** 首页双连接响应式卡片纯逻辑测试：设备类型解析、响应式宽度计算、排序优先级。 */
public final class DeviceHomeDualConnectionViewTest {

    @Test
    public void effectiveType_resolvesCurrentDeviceOtherAsPhone() {
        PairedDeviceView currentMoto = new PairedDeviceView(
                "motorola edge 60 pro", "AA:BB:CC:DD:EE:01", PairedDeviceType.OTHER,
                true, PairedBusiness.IDLE, true, false);
        assertEquals(PairedDeviceType.PHONE, DeviceHomeDualConnectionView.effectiveType(currentMoto));
    }

    @Test
    public void effectiveType_preservesExplicitFirmwareTypesAndNonCurrentOther() {
        PairedDeviceView pc = new PairedDeviceView(
                "ThinkPad X1", "AA:BB:CC:DD:EE:02", PairedDeviceType.COMPUTER,
                true, PairedBusiness.MUSIC, true, false);
        PairedDeviceView pad = new PairedDeviceView(
                "iPad Pro", "AA:BB:CC:DD:EE:03", PairedDeviceType.PAD,
                false, PairedBusiness.IDLE, false, true);
        PairedDeviceView tv = new PairedDeviceView(
                "Living Room TV", "AA:BB:CC:DD:EE:04", PairedDeviceType.TV,
                false, PairedBusiness.IDLE, false, false);
        PairedDeviceView watch = new PairedDeviceView(
                "Watch Ultra", "AA:BB:CC:DD:EE:05", PairedDeviceType.WEARABLE,
                true, PairedBusiness.IDLE, false, false);
        PairedDeviceView unknownOther = new PairedDeviceView(
                "Unknown Device", "AA:BB:CC:DD:EE:06", PairedDeviceType.OTHER,
                false, PairedBusiness.IDLE, false, false);

        assertEquals(PairedDeviceType.COMPUTER, DeviceHomeDualConnectionView.effectiveType(pc));
        assertEquals(PairedDeviceType.PAD, DeviceHomeDualConnectionView.effectiveType(pad));
        assertEquals(PairedDeviceType.TV, DeviceHomeDualConnectionView.effectiveType(tv));
        assertEquals(PairedDeviceType.WEARABLE, DeviceHomeDualConnectionView.effectiveType(watch));
        assertEquals(PairedDeviceType.OTHER, DeviceHomeDualConnectionView.effectiveType(unknownOther));
    }

    @Test
    public void resolveCardWidthPx_adaptsResponsivelyByDeviceCount() {
        int available = 1080;
        int gap = 24;
        int minWidth = 372;
        int singleMax = 456;

        // 1 device: 39% of 1080 = 421 (clamped within [372, 456])
        assertEquals(421, DeviceHomeDualConnectionView.resolveCardWidthPx(
                available, 1, gap, minWidth, singleMax));
        // 2 devices: (1080 - 24) / 2 = 528, clamped to singleMax 456
        assertEquals(456, DeviceHomeDualConnectionView.resolveCardWidthPx(
                available, 2, gap, minWidth, singleMax));
        // 2 devices on compact width: (860 - 24) / 2 = 418 (exact 2-column fit)
        assertEquals(418, DeviceHomeDualConnectionView.resolveCardWidthPx(
                860, 2, gap, minWidth, singleMax));
        // 3+ devices: 38% peek-scroll (1080 - 24) * 0.38 = 401
        assertEquals(401, DeviceHomeDualConnectionView.resolveCardWidthPx(
                available, 3, gap, minWidth, singleMax));
        // Narrow screen clamps to minWidth
        assertEquals(minWidth, DeviceHomeDualConnectionView.resolveCardWidthPx(
                600, 2, gap, minWidth, singleMax));
        // Wide screen single card clamps to singleMax
        assertEquals(singleMax, DeviceHomeDualConnectionView.resolveCardWidthPx(
                2000, 1, gap, minWidth, singleMax));
        // Non-positive available width falls back to minWidth
        assertEquals(minWidth, DeviceHomeDualConnectionView.resolveCardWidthPx(
                0, 1, gap, minWidth, singleMax));
    }

    @Test
    public void sortDevices_ordersActiveBusinessThenCurrentThenPriorityThenConnected() {
        PairedDeviceView disconnectedOther = new PairedDeviceView(
                "Old Phone", "00:00:00:00:00:01", PairedDeviceType.PHONE,
                false, PairedBusiness.IDLE, false, false);
        PairedDeviceView disconnectedPriority = new PairedDeviceView(
                "Priority Pad", "00:00:00:00:00:02", PairedDeviceType.PAD,
                false, PairedBusiness.IDLE, false, true);
        PairedDeviceView connectedCurrent = new PairedDeviceView(
                "Current Phone", "00:00:00:00:00:03", PairedDeviceType.PHONE,
                true, PairedBusiness.IDLE, true, false);
        PairedDeviceView connectedMusic = new PairedDeviceView(
                "Music PC", "00:00:00:00:00:04", PairedDeviceType.COMPUTER,
                true, PairedBusiness.MUSIC, false, false);

        List<PairedDeviceView> sorted = DeviceHomeDualConnectionView.sortDevices(
                List.of(disconnectedOther, disconnectedPriority, connectedCurrent, connectedMusic));

        assertEquals("Music PC", sorted.get(0).name());
        assertEquals("Current Phone", sorted.get(1).name());
        assertEquals("Priority Pad", sorted.get(2).name());
        assertEquals("Old Phone", sorted.get(3).name());
    }
}
