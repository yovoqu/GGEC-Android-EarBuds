package com.yovo.biz_ggec_record.provider.lib_bluetooth;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RecordNearbyScannerTest {

    @Test
    public void matchesAdvertisingName_acceptsBesBleVariants() {
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("bes_ble"));
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("BES_BLE"));
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("bes_ble_01"));
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("AI_PENDANT"));
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("ai_pendant_01"));
        assertTrue(RecordNearbyScanner.matchesAdvertisingName("Ai_Pendant_Abc"));
    }

    @Test
    public void matchesAdvertisingName_requiresPrefix() {
        assertFalse(RecordNearbyScanner.matchesAdvertisingName("GGEC_bes_ble"));
        assertFalse(RecordNearbyScanner.matchesAdvertisingName("xxAI_PENDANT"));
    }

    @Test
    public void matchesAdvertisingName_rejectsOtherNames() {
        assertFalse(RecordNearbyScanner.matchesAdvertisingName(null));
        assertFalse(RecordNearbyScanner.matchesAdvertisingName(""));
        assertFalse(RecordNearbyScanner.matchesAdvertisingName("dabaicai"));
        assertFalse(RecordNearbyScanner.matchesAdvertisingName("AmbiqRecord"));
    }
}
