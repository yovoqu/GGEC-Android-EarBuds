package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed DEV/BASE response models (immutable). */
public final class RecordDevModels {

    private RecordDevModels() {
    }

    public record Info(int battery, int charger, String firmware, String emmcFirmware,
                       String ispVersion, String ispBuildNo, String buildNo, String model, String sn,
                       String btAddr, String btName, int btStatus, long time,
                       long total, long used, long free, String verification) {
    }

    public record Battery(int level) {
    }

    public record Charger(int state) {
    }

    public record IntValue(int value) {
    }

    public record LongValue(long value) {
    }

    public record TextValue(String value) {
    }

    public record Storage(int total, int used, int free) {
    }

    public record DeviceId(String sn, String mac) {
    }

    public record BondAck(String btmac, String btname, String result) {
    }

    public record HeartBeat(int heartBeatSid) {
    }
}
