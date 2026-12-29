package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.protocol.basecmd.BaseCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDevModels;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class RecordParsersTest {

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void devInfoParsed() {
        String json = "{\"battery\":88,\"charger\":1,\"firmware\":\"1.0.7\",\"emmc_fw_version\":\"e1\","
                + "\"isp_version\":\"isp9\",\"isp_build_no\":3,\"build_no\":42,\"model\":\"CG01\","
                + "\"sn\":\"SN123\",\"bt_addr\":\"AA:BB:CC:DD:EE:FF\",\"bt_name\":\"CG01-Glass\","
                + "\"bt_status\":1,\"time\":1763000000000,\"total\":59648,\"used\":1024,"
                + "\"free\":58624,\"verification\":\"ENC_SN\"}";
        Object o = DevCommandParser.parse(0, utf8(json));
        assertTrue(o instanceof RecordDevModels.Info);
        RecordDevModels.Info info = (RecordDevModels.Info) o;
        assertEquals(88, info.battery());
        assertEquals(1, info.charger());
        assertEquals("1.0.7", info.firmware());
        assertEquals("e1", info.emmcFirmware());
        assertEquals("isp9", info.ispVersion());
        assertEquals("3", info.ispBuildNo());
        assertEquals("42", info.buildNo());
        assertEquals("CG01", info.model());
        assertEquals("SN123", info.sn());
        assertEquals("AA:BB:CC:DD:EE:FF", info.btAddr());
        assertEquals(1763000000000L, info.time());
        assertEquals(59648L, info.total());
        assertEquals(1024L, info.used());
        assertEquals(58624L, info.free());
        assertEquals("ENC_SN", info.verification());
    }

    @Test
    public void devInfoSupportsStringBuildNoAndTreatsZeroAsEmpty() {
        String stringBuild = "{\"model\":\"\",\"time\":1798169773,\"battery\":0,\"charger\":1,"
                + "\"total\":0,\"used\":0,\"free\":0,\"firmware\":\"\","
                + "\"build_no\":\"1.0.0_261225_105648\"}";
        RecordDevModels.Info parsed = (RecordDevModels.Info) DevCommandParser.parse(0, utf8(stringBuild));
        assertEquals("1.0.0_261225_105648", parsed.buildNo());

        String zeroBuild = "{\"build_no\":0}";
        RecordDevModels.Info parsedZero = (RecordDevModels.Info) DevCommandParser.parse(0, utf8(zeroBuild));
        assertEquals("", parsedZero.buildNo());
    }

    @Test
    public void devBatteryAndCharger() {
        assertEquals(80, ((RecordDevModels.Battery) DevCommandParser.parse(4, new byte[]{0x50})).level());
        assertEquals(2, ((RecordDevModels.Charger) DevCommandParser.parse(5, new byte[]{0x02})).state());
        assertEquals(1, ((RecordDevModels.IntValue) DevCommandParser.parse(7, new byte[]{0x01})).value());
        assertEquals(1, ((RecordDevModels.IntValue) DevCommandParser.parse(13, new byte[]{0x01})).value());
    }

    @Test
    public void devStorageAndDeviceIdParsed() {
        Object o = DevCommandParser.parse(12, utf8("{\"total\":100,\"used\":40,\"free\":60}"));
        RecordDevModels.Storage s = (RecordDevModels.Storage) o;
        assertEquals(100, s.total());
        assertEquals(40, s.used());
        assertEquals(60, s.free());

        RecordDevModels.DeviceId id = (RecordDevModels.DeviceId) DevCommandParser.parse(20,
                utf8("{\"sn\":\"SN999\",\"mac\":\"AA:11:22:33:44:55\"}"));
        assertEquals("SN999", id.sn());
        assertEquals("AA:11:22:33:44:55", id.mac());
    }

    @Test
    public void devTimeAndU8AndNameParsed() {
        assertEquals(null, DevCommandParser.parse(1, null));
        RecordDevModels.LongValue time = (RecordDevModels.LongValue) DevCommandParser.parse(1,
                new byte[]{0x00, 0x00, 0x01, (byte) 0x9A, 0x00, 0x00, 0x00, 0x01});
        assertEquals(0x0000019A00000001L, time.value());
        assertEquals(5, ((RecordDevModels.IntValue) DevCommandParser.parse(7, new byte[]{5})).value());
        assertEquals("CG01-BT", ((RecordDevModels.TextValue) DevCommandParser.parse(14, utf8("CG01-BT"))).value());
    }

    @Test
    public void baseBondParsed() {
        Object o = BaseCommandParser.parse(1,
                utf8("{\"btmac\":\"11:22:33:44:55:66\",\"btname\":\"CG01\",\"result\":\"ok\"}"));
        RecordDevModels.BondAck ack = (RecordDevModels.BondAck) o;
        assertEquals("11:22:33:44:55:66", ack.btmac());
        assertEquals("CG01", ack.btname());
        assertEquals("ok", ack.result());
    }
}
