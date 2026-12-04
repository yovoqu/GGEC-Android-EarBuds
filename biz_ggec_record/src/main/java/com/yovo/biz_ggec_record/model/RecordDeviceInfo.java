package com.yovo.biz_ggec_record.model;

import androidx.annotation.NonNull;

/**
 * CG01 / AI 吊坠设备信息与实时状态快照（由协议层 CmdInfo / CmdBattery / CmdCharger /
 * CmdHallDetection / CmdHallStatus / CmdStorage / CmdDeviceId / CmdTemperature 聚合）。
 */
public final class RecordDeviceInfo {

    public static final int UNKNOWN = -1;

    @NonNull
    private final String model;
    @NonNull
    private final String firmware;
    @NonNull
    private final String sn;
    @NonNull
    private final String btAddr;
    @NonNull
    private final String btName;
    private final int battery;
    private final int charger;
    private final long storageTotalMb;
    private final long storageUsedMb;
    private final long storageFreeMb;
    private final int hallDetection;
    private final int hallStatus;
    private final int temperature;
    private final int buildNo;
    @NonNull
    private final String ispVersion;
    private final int ispBuildNo;
    @NonNull
    private final String emmcFirmware;

    public RecordDeviceInfo(@NonNull String model,
                            @NonNull String firmware,
                            @NonNull String sn,
                            @NonNull String btAddr,
                            @NonNull String btName,
                            int battery,
                            int charger,
                            long storageTotalMb,
                            long storageUsedMb,
                            long storageFreeMb,
                            int hallDetection,
                            int hallStatus,
                            int temperature) {
        this(model, firmware, sn, btAddr, btName, battery, charger,
                storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temperature, UNKNOWN, "", UNKNOWN, "");
    }

    public RecordDeviceInfo(@NonNull String model,
                            @NonNull String firmware,
                            @NonNull String sn,
                            @NonNull String btAddr,
                            @NonNull String btName,
                            int battery,
                            int charger,
                            long storageTotalMb,
                            long storageUsedMb,
                            long storageFreeMb,
                            int hallDetection,
                            int hallStatus,
                            int temperature,
                            int buildNo,
                            @NonNull String ispVersion,
                            int ispBuildNo,
                            @NonNull String emmcFirmware) {
        this.model = model;
        this.firmware = firmware;
        this.sn = sn;
        this.btAddr = btAddr;
        this.btName = btName;
        this.battery = battery;
        this.charger = charger;
        this.storageTotalMb = storageTotalMb;
        this.storageUsedMb = storageUsedMb;
        this.storageFreeMb = storageFreeMb;
        this.hallDetection = hallDetection;
        this.hallStatus = hallStatus;
        this.temperature = temperature;
        this.buildNo = buildNo;
        this.ispVersion = ispVersion;
        this.ispBuildNo = ispBuildNo;
        this.emmcFirmware = emmcFirmware;
    }

    @NonNull
    public static RecordDeviceInfo empty() {
        return new RecordDeviceInfo("", "", "", "", "",
                UNKNOWN, UNKNOWN, 0L, 0L, 0L, UNKNOWN, UNKNOWN, UNKNOWN);
    }

    @NonNull
    public String model() {
        return model;
    }

    @NonNull
    public String firmware() {
        return firmware;
    }

    @NonNull
    public String sn() {
        return sn;
    }

    @NonNull
    public String btAddr() {
        return btAddr;
    }

    @NonNull
    public String btName() {
        return btName;
    }

    public int battery() {
        return battery;
    }

    public int charger() {
        return charger;
    }

    public long storageTotalMb() {
        return storageTotalMb;
    }

    public long storageUsedMb() {
        return storageUsedMb;
    }

    public long storageFreeMb() {
        return storageFreeMb;
    }

    public int hallDetection() {
        return hallDetection;
    }

    public int hallStatus() {
        return hallStatus;
    }

    public int temperature() {
        return temperature;
    }

    public int buildNo() {
        return buildNo;
    }

    @NonNull
    public String ispVersion() {
        return ispVersion;
    }

    public int ispBuildNo() {
        return ispBuildNo;
    }

    @NonNull
    public String emmcFirmware() {
        return emmcFirmware;
    }

    @NonNull
    public RecordDeviceInfo withInfo(@NonNull String nextModel,
                                     @NonNull String nextFirmware,
                                     @NonNull String nextSn,
                                     @NonNull String nextBtAddr,
                                     @NonNull String nextBtName,
                                     int nextBattery,
                                     int nextCharger,
                                     long nextTotal,
                                     long nextUsed,
                                     long nextFree) {
        return withInfo(nextModel, nextFirmware, nextSn, nextBtAddr, nextBtName,
                nextBattery, nextCharger, nextTotal, nextUsed, nextFree,
                UNKNOWN, "", UNKNOWN, "");
    }

    @NonNull
    public RecordDeviceInfo withInfo(@NonNull String nextModel,
                                     @NonNull String nextFirmware,
                                     @NonNull String nextSn,
                                     @NonNull String nextBtAddr,
                                     @NonNull String nextBtName,
                                     int nextBattery,
                                     int nextCharger,
                                     long nextTotal,
                                     long nextUsed,
                                     long nextFree,
                                     int nextBuildNo,
                                     @NonNull String nextIspVersion,
                                     int nextIspBuildNo,
                                     @NonNull String nextEmmcFirmware) {
        return new RecordDeviceInfo(
                nextModel.isEmpty() ? model : nextModel,
                nextFirmware.isEmpty() ? firmware : nextFirmware,
                nextSn.isEmpty() ? sn : nextSn,
                nextBtAddr.isEmpty() ? btAddr : nextBtAddr,
                nextBtName.isEmpty() ? btName : nextBtName,
                nextBattery >= 0 ? nextBattery : battery,
                nextCharger >= 0 ? nextCharger : charger,
                nextTotal > 0 ? nextTotal : storageTotalMb,
                nextUsed > 0 ? nextUsed : storageUsedMb,
                nextFree > 0 ? nextFree : storageFreeMb,
                hallDetection,
                hallStatus,
                temperature,
                nextBuildNo > 0 ? nextBuildNo : buildNo,
                nextIspVersion.isEmpty() ? ispVersion : nextIspVersion,
                nextIspBuildNo > 0 ? nextIspBuildNo : ispBuildNo,
                nextEmmcFirmware.isEmpty() ? emmcFirmware : nextEmmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withBattery(int nextBattery) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                nextBattery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withCharger(int nextCharger) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, nextCharger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withStorage(long total, long used, long free) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, total, used, free,
                hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withHallDetection(int enabled) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                enabled, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withHallStatus(int status) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, status, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withTemperature(int temp) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temp, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withBluetoothName(@NonNull String nextBtName) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, nextBtName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withDeviceId(@NonNull String nextSn, @NonNull String nextMac) {
        return new RecordDeviceInfo(model, firmware,
                nextSn.isEmpty() ? sn : nextSn,
                nextMac.isEmpty() ? btAddr : nextMac,
                btName, battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }
}
