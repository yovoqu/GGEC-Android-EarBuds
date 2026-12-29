package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RecordCommandTableTest {

    @Test
    public void allEightBizGroupsAreRegistered() {
        assertTrue(RecordCommandTable.exists(0, 0));  // BASE Version
        assertTrue(RecordCommandTable.exists(1, 20)); // DEV DeviceId
        assertTrue(RecordCommandTable.exists(2, 0));  // OTA CmdStart
        assertTrue(RecordCommandTable.exists(3, 5));  // WIFI TransferStatus
        assertTrue(RecordCommandTable.exists(4, 11)); // DEBUG GetLogList
        assertTrue(RecordCommandTable.exists(5, 12)); // CUSTOM Reconnect
        assertTrue(RecordCommandTable.exists(6, 13)); // CAMERA AVStatus
        assertTrue(RecordCommandTable.exists(6, 14)); // CAMERA LiveStatus
        assertFalse(RecordCommandTable.exists(6, 15));
        assertTrue(RecordCommandTable.exists(7, 5));  // AI CmdAiSessionEnd
        assertFalse(RecordCommandTable.exists(1, 31));
    }

    @Test
    public void namesResolve() {
        assertEquals("Version", RecordCommandTable.name(0, 0));
        assertEquals("Info", RecordCommandTable.name(1, 0));
        assertEquals("TouchDetection", RecordCommandTable.name(1, 7));
        assertEquals("PrivacyMode", RecordCommandTable.name(1, 11));
        assertEquals("Photo", RecordCommandTable.name(6, 8));
        assertEquals("UNKNOWN(1,31)", RecordCommandTable.name(1, 31));
    }

    @Test
    public void bizCmdPackingMatchesFrame() {
        assertEquals(0x20, RecordCommandTable.bizCmd(1, 0));
        assertEquals(0x2E, RecordCommandTable.bizCmd(1, 14));
    }
}
