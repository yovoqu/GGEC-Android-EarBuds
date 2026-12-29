package com.yovo.biz_ggec_record.internal.protocol;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Single source of truth for the CG01 business/cmd table across all 8 biz groups.
 * Every (biz, cmd) pair used by a command codec must be registered here; callers never
 * hard-code numeric cmd literals elsewhere.
 */
public final class RecordCommandTable {

    private RecordCommandTable() {
    }

    /** Business groups (Bit5~7 of bizCmd). */
    public enum Biz {
        BASE(0, "BASE"),
        DEV(1, "DEV"),
        OTA(2, "OTA"),
        WIFI(3, "WIFI"),
        DEBUG(4, "DEBUG"),
        CUSTOM(5, "CUSTOM"),
        CAMERA(6, "CAMERA"),
        AI(7, "AI");

        public final int index;
        public final String label;

        Biz(int index, String label) {
            this.index = index;
            this.label = label;
        }
    }

    public record Cmd(int biz, int cmd, String name) {
    }

    private static final Map<Integer, Cmd> INDEX = buildIndex();

    private static Map<Integer, Cmd> buildIndex() {
        Map<Integer, Cmd> m = new LinkedHashMap<>();
        // BASE (0)
        put(m, Biz.BASE, 0, "Version");
        put(m, Biz.BASE, 1, "Bond");
        put(m, Biz.BASE, 2, "Unbond");
        put(m, Biz.BASE, 3, "HeartBeat");
        // DEV (1)
        put(m, Biz.DEV, 0, "Info");
        put(m, Biz.DEV, 1, "Time");
        put(m, Biz.DEV, 2, "Backlight");
        put(m, Biz.DEV, 3, "Language");
        put(m, Biz.DEV, 4, "Battery");
        put(m, Biz.DEV, 5, "Charger");
        put(m, Biz.DEV, 6, "FactoryReset");
        put(m, Biz.DEV, 7, "TouchDetection");
        put(m, Biz.DEV, 8, "EQMode");
        put(m, Biz.DEV, 9, "GameMode");
        put(m, Biz.DEV, 10, "StandbyTime");
        put(m, Biz.DEV, 11, "PrivacyMode");
        put(m, Biz.DEV, 12, "Storage");
        put(m, Biz.DEV, 13, "HallDetection");
        put(m, Biz.DEV, 14, "BluetoothName");
        put(m, Biz.DEV, 15, "IndicatorLight");
        put(m, Biz.DEV, 16, "AutoPhoto");
        put(m, Biz.DEV, 17, "OcclusionDetection");
        put(m, Biz.DEV, 18, "Temperature");
        put(m, Biz.DEV, 19, "HallStatus");
        put(m, Biz.DEV, 20, "DeviceId");
        // OTA (2)
        put(m, Biz.OTA, 0, "CmdStart");
        put(m, Biz.OTA, 1, "Stop");
        put(m, Biz.OTA, 2, "FileStart");
        put(m, Biz.OTA, 3, "Progress");
        put(m, Biz.OTA, 4, "FileCancel");
        put(m, Biz.OTA, 5, "FileStop");
        put(m, Biz.OTA, 6, "IspStatus");
        put(m, Biz.OTA, 7, "Status");
        put(m, Biz.OTA, 8, "IspVerify");
        // WIFI (3)
        put(m, Biz.WIFI, 0, "Status");
        put(m, Biz.WIFI, 1, "Start");
        put(m, Biz.WIFI, 2, "Stop");
        put(m, Biz.WIFI, 3, "HttpStart");
        put(m, Biz.WIFI, 4, "HttpStop");
        put(m, Biz.WIFI, 5, "TransferStatus");
        // DEBUG (4)
        put(m, Biz.DEBUG, 0, "MicDumpStart");
        put(m, Biz.DEBUG, 1, "MicDumpStop");
        put(m, Biz.DEBUG, 2, "MoveFile");
        put(m, Biz.DEBUG, 3, "FactoryReset");
        put(m, Biz.DEBUG, 4, "FormatEmmc");
        put(m, Biz.DEBUG, 5, "EmmcLog");
        put(m, Biz.DEBUG, 6, "CleanLog");
        put(m, Biz.DEBUG, 7, "TransferLog");
        put(m, Biz.DEBUG, 8, "UplinkAlgo");
        put(m, Biz.DEBUG, 9, "DownlinkAlgo");
        put(m, Biz.DEBUG, 10, "ProductionTest");
        put(m, Biz.DEBUG, 11, "GetLogList");
        // CUSTOM (5)
        put(m, Biz.CUSTOM, 0, "RecordStart");
        put(m, Biz.CUSTOM, 1, "RecordStop");
        put(m, Biz.CUSTOM, 2, "RecordStatus");
        put(m, Biz.CUSTOM, 3, "GetAudioList");
        put(m, Biz.CUSTOM, 4, "GetAudio");
        put(m, Biz.CUSTOM, 5, "AudioFileDelete");
        put(m, Biz.CUSTOM, 6, "KeySettings");
        put(m, Biz.CUSTOM, 7, "KeyGettings");
        put(m, Biz.CUSTOM, 8, "TranslationState");
        put(m, Biz.CUSTOM, 9, "MusicControl");
        put(m, Biz.CUSTOM, 10, "CancelTrans");
        put(m, Biz.CUSTOM, 11, "GetAudioCount");
        put(m, Biz.CUSTOM, 12, "Reconnect");
        // CAMERA (6)
        put(m, Biz.CAMERA, 0, "SnapParams");
        put(m, Biz.CAMERA, 1, "VideoParams");
        put(m, Biz.CAMERA, 2, "Snap");
        put(m, Biz.CAMERA, 3, "Scan");
        put(m, Biz.CAMERA, 4, "Live");
        put(m, Biz.CAMERA, 5, "Video");
        put(m, Biz.CAMERA, 6, "Stop");
        put(m, Biz.CAMERA, 7, "Thumb");
        put(m, Biz.CAMERA, 8, "Photo");
        put(m, Biz.CAMERA, 9, "FileDelete");
        put(m, Biz.CAMERA, 10, "Empty");
        put(m, Biz.CAMERA, 11, "AVParams");
        put(m, Biz.CAMERA, 12, "AVStart");
        put(m, Biz.CAMERA, 13, "AVStatus");
        put(m, Biz.CAMERA, 14, "LiveStatus");
        // AI (7) - CG01 AI Pendant Spec v1.04 §3.8
        put(m, Biz.AI, 0, "CmdAiSessionOpen");
        put(m, Biz.AI, 1, "CmdAiSessionStop");
        put(m, Biz.AI, 2, "CmdNetwork");
        put(m, Biz.AI, 3, "CmdAiSessionStatus");
        put(m, Biz.AI, 4, "CmdAiEnable");
        put(m, Biz.AI, 5, "CmdAiSessionEnd");
        return Collections.unmodifiableMap(m);
    }

    private static void put(Map<Integer, Cmd> m, Biz biz, int cmd, String name) {
        int key = (biz.index << 8) | (cmd & 0xFF);
        m.put(key, new Cmd(biz.index, cmd, name));
    }

    private static int key(int biz, int cmd) {
        return ((biz & 0x7) << 8) | (cmd & 0xFF);
    }

    public static Optional<Cmd> of(int biz, int cmd) {
        return Optional.ofNullable(INDEX.get(key(biz, cmd)));
    }

    public static boolean exists(int biz, int cmd) {
        return INDEX.containsKey(key(biz, cmd));
    }

    public static String name(int biz, int cmd) {
        Cmd c = INDEX.get(key(biz, cmd));
        return c == null ? ("UNKNOWN(" + biz + "," + cmd + ")") : c.name();
    }

    /** bizCmd byte from biz + cmd (same packing as BfFrame). */
    public static int bizCmd(int biz, int cmd) {
        return ((biz & 0x7) << 5) | (cmd & 0x1F);
    }
}
