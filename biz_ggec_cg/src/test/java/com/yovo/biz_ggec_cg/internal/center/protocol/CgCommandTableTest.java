package com.yovo.biz_ggec_cg.internal.center.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CgCommandTableTest {

    @Test
    public void allEightBizGroupsAreRegistered() {
        assertTrue(CgCommandTable.exists(0, 0));  // BASE Version
        assertTrue(CgCommandTable.exists(1, 20)); // DEV DeviceId
        assertTrue(CgCommandTable.exists(2, 0));  // OTA CmdStart
        assertTrue(CgCommandTable.exists(3, 5));  // WIFI TransferStatus
        assertTrue(CgCommandTable.exists(4, 11)); // DEBUG GetLogList
        assertTrue(CgCommandTable.exists(5, 12)); // CUSTOM Reconnect
        assertTrue(CgCommandTable.exists(6, 13)); // CAMERA AVStatus
        assertFalse(CgCommandTable.exists(6, 14));
        assertTrue(CgCommandTable.exists(7, 5));  // AI CmdAiSessionEnd
        assertFalse(CgCommandTable.exists(1, 31));
    }

    @Test
    public void namesResolve() {
        assertEquals("Version", CgCommandTable.name(0, 0));
        assertEquals("Info", CgCommandTable.name(1, 0));
        assertEquals("PrivacyMode", CgCommandTable.name(1, 11));
        assertEquals("Photo", CgCommandTable.name(6, 8));
        assertEquals("UNKNOWN(1,31)", CgCommandTable.name(1, 31));
    }

    @Test
    public void bizCmdPackingMatchesFrame() {
        assertEquals(0x20, CgCommandTable.bizCmd(1, 0));
        assertEquals(0x2E, CgCommandTable.bizCmd(1, 14));
    }
}
