package com.ggec.iot.provider.biz_ggec_hs;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.yovo.biz_ggec_hs.api.HsDevice;

import org.junit.Test;

/**
 * 跨模块「未知标记」同值契约。
 */
public final class HsDeviceInfoContractTest {

    @Test
    public void unknownBatteryLevelIsTheSameSentinelOnBothSides() {
        assertEquals(HsDevice.Battery.UNKNOWN_LEVEL, BatterySnapshot.UNKNOWN);
    }

    @Test
    public void unknownInfoFieldsExposeEmptyValuesInBizSchema() {
        HsDevice.Info info = new HsDevice.Info(
                HsDevice.Info.UNKNOWN_FIRMWARE,
                HsDevice.Info.UNKNOWN_EAR_COLOR,
                HsDevice.Ear.UNKNOWN);
        assertEquals(1, info.attributes().size());
        assertEquals("", info.attributes().get(0).value());
        assertEquals(1, info.versions().size());
        assertEquals("", info.versions().get(0).value());
    }
}
