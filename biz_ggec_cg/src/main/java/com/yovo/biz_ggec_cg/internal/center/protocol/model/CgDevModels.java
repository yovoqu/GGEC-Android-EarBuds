package com.yovo.biz_ggec_cg.internal.center.protocol.model;

/** Parsed DEV/BASE response models (immutable). */
public final class CgDevModels {

    private CgDevModels() {
    }

    public record Info(int battery, int charger, String firmware, String emmcFirmware,
                       String ispVersion, int ispBuildNo, int buildNo, String model, String sn,
                       String btAddr, String btName, int btStatus, long time) {
    }

    public record Battery(int level) {
    }

    public record Charger(int state) {
    }

    public record IntValue(int value) {
    }

    public record Storage(int total, int used, int free) {
    }

    public record BondAck(String btmac, String btname, String result) {
    }

    public record HeartBeat(int heartBeatSid) {
    }
}
