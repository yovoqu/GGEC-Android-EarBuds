package com.yovo.biz_ggec_cg.internal.center.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_cg.internal.center.protocol.basecmd.BaseCommandParser;
import com.yovo.biz_ggec_cg.internal.center.protocol.devcmd.DevCommandParser;
import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgDevModels;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class CgParsersTest {

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void devInfoParsed() {
        String json = "{\"battery\":88,\"charger\":1,\"firmware\":\"1.0.7\",\"emmc_fw_version\":\"e1\","
                + "\"isp_version\":\"isp9\",\"isp_build_no\":3,\"build_no\":42,\"model\":\"CG01\","
                + "\"sn\":\"SN123\",\"bt_addr\":\"AA:BB:CC:DD:EE:FF\",\"bt_name\":\"CG01-Glass\","
                + "\"bt_status\":1,\"time\":1763000000000}";
        Object o = DevCommandParser.parse(0, utf8(json));
        assertTrue(o instanceof CgDevModels.Info);
        CgDevModels.Info info = (CgDevModels.Info) o;
        assertEquals(88, info.battery());
        assertEquals(1, info.charger());
        assertEquals("1.0.7", info.firmware());
        assertEquals("CG01", info.model());
        assertEquals("SN123", info.sn());
        assertEquals("AA:BB:CC:DD:EE:FF", info.btAddr());
        assertEquals(1763000000000L, info.time());
    }

    @Test
    public void devBatteryAndCharger() {
        assertEquals(80, ((CgDevModels.Battery) DevCommandParser.parse(4, new byte[]{0x50})).level());
        assertEquals(2, ((CgDevModels.Charger) DevCommandParser.parse(5, new byte[]{0x02})).state());
        assertEquals(1, ((CgDevModels.IntValue) DevCommandParser.parse(13, new byte[]{0x01})).value());
    }

    @Test
    public void devStorageParsed() {
        Object o = DevCommandParser.parse(12, utf8("{\"total\":100,\"used\":40,\"free\":60}"));
        CgDevModels.Storage s = (CgDevModels.Storage) o;
        assertEquals(100, s.total());
        assertEquals(40, s.used());
        assertEquals(60, s.free());
    }

    @Test
    public void devAckCommandsReturnNull() {
        assertEquals(null, DevCommandParser.parse(1, null));   // Time
        assertEquals(null, DevCommandParser.parse(7, new byte[]{5})); // PromptVol
    }

    @Test
    public void baseBondParsed() {
        Object o = BaseCommandParser.parse(1,
                utf8("{\"btmac\":\"11:22:33:44:55:66\",\"btname\":\"CG01\",\"result\":\"ok\"}"));
        CgDevModels.BondAck ack = (CgDevModels.BondAck) o;
        assertEquals("11:22:33:44:55:66", ack.btmac());
        assertEquals("CG01", ack.btname());
        assertEquals("ok", ack.result());
    }
}
