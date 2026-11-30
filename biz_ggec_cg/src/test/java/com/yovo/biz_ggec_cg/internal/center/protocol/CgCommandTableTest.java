package com.yovo.biz_ggec_cg.internal.center.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CgCommandTableTest {

    @Test
    public void allEightBizGroupsAreRegistered() {
        assertTrue(CgCommandTable.exists(0, 0));  // BASE Version
        assertTrue(CgCommandTable.exists(1, 16)); // DEV AutoPhoto
        assertTrue(CgCommandTable.exists(2, 0));  // OTA CmdStart
        assertTrue(CgCommandTable.exists(3, 3));  // WIFI HttpStart
        assertTrue(CgCommandTable.exists(4, 6));  // DEBUG CleanLog
        assertTrue(CgCommandTable.exists(5, 7));  // CUSTOM KeyGettings
        assertTrue(CgCommandTable.exists(6, 8));  // CAMERA Photo
        assertTrue(CgCommandTable.exists(7, 2));  // AI CmdNetwork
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
