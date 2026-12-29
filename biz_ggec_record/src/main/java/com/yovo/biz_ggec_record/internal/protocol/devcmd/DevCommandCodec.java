package com.yovo.biz_ggec_record.internal.protocol.devcmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/**
 * DEV (biz 1) command builders. Flag bits follow the legacy DevConfigCmdImpl exactly, including
 * its asymmetry (e.g. backlight setter does NOT set the setter bit, matching legacy 1:1).
 */
public final class DevCommandCodec {

    public static final long PRIVACY_TIMEOUT_MS = 4000L;

    private DevCommandCodec() {
    }

    private static BfFrame.Builder dev(int cmd) {
        return BfFrame.build(Biz.DEV.index, cmd);
    }

    // ---- getters (default NONE + getter) ----
    public static BfFrame info() {
        return dev(0).build();
    }

    public static BfFrame timeGet() {
        return dev(1).build();
    }

    public static BfFrame backlightGet() {
        return dev(2).build();
    }

    public static BfFrame languageGet() {
        return dev(3).build();
    }

    public static BfFrame battery() {
        return dev(4).build();
    }

    public static BfFrame chargerGet() {
        return dev(5).build();
    }

    public static BfFrame touchDetectionGet() {
        return dev(7).build();
    }

    public static BfFrame promptVolGet() {
        return dev(7).build();
    }

    public static BfFrame eqModeGet() {
        return dev(8).build();
    }

    public static BfFrame gameModeGet() {
        return dev(9).build();
    }

    public static BfFrame standbyTimeGet() {
        return dev(10).build();
    }

    public static BfFrame privacyModeGet() {
        return dev(11).build();
    }

    public static BfFrame storageGet() {
        return dev(12).build();
    }

    public static BfFrame hallDetectionGet() {
        return dev(13).build();
    }

    public static BfFrame bluetoothNameGet() {
        return dev(14).build();
    }

    public static BfFrame indicatorLightGet() {
        return dev(15).build();
    }

    public static BfFrame autoPhotoGet() {
        return dev(16).build();
    }

    public static BfFrame occlusionDetectionGet() {
        return dev(17).build();
    }

    public static BfFrame temperatureGet() {
        return dev(18).build();
    }

    public static BfFrame hallStatusGet() {
        return dev(19).build();
    }

    public static BfFrame deviceIdGet() {
        return dev(20).build();
    }

    public static BfFrame factoryReset() {
        return dev(6).build();
    }

    // ---- setters (flags per legacy) ----
    public static BfFrame timeSet(long epochMillis) {
        byte[] data = new byte[8];
        for (int i = 7; i >= 0; i--) {
            data[i] = (byte) (epochMillis & 0xFF);
            epochMillis >>= 8;
        }
        return dev(1).dataType(BfFlags.DATA_TYPE_U64).reqType(BfFlags.REQ_TYPE_SETTER).data(data).build();
    }

    public static BfFrame backlightSet(int value) {
        // legacy quirk: no setter bit
        return dev(2).dataType(BfFlags.DATA_TYPE_U8).data((byte) value).build();
    }

    public static BfFrame languageSet(int value) {
        return dev(3).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) value).build();
    }

    public static BfFrame touchDetectionSet(int value) {
        return u8Setter(7, value);
    }

    public static BfFrame promptVolSet(int value) {
        return u8Setter(7, value);
    }

    public static BfFrame eqModeSet(int value) {
        return u8Setter(8, value);
    }

    public static BfFrame gameModeSet(int value) {
        return u8Setter(9, value);
    }

    public static BfFrame standbyTimeSet(int value) {
        return u8Setter(10, value);
    }

    public static BfFrame privacyModeSet(int value) {
        return u8Setter(11, value);
    }

    public static BfFrame hallDetectionSet(int value) {
        return u8Setter(13, value);
    }

    public static BfFrame bluetoothNameSet(String name) {
        return dev(14).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(name.getBytes(StandardCharsets.UTF_8)).build();
    }

    public static BfFrame indicatorLightSet(int value) {
        return u8Setter(15, value);
    }

    public static BfFrame autoPhotoSet(int value) {
        return u8Setter(16, value);
    }

    public static BfFrame occlusionDetectionSet(int value) {
        return u8Setter(17, value);
    }

    public static BfFrame temperatureSet(int value) {
        return u8Setter(18, value);
    }

    private static BfFrame u8Setter(int cmd, int value) {
        return dev(cmd).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) value).build();
    }
}
