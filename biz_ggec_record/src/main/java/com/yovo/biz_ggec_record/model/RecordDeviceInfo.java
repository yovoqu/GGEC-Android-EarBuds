package com.yovo.biz_ggec_record.model;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * AI 吊坠设备信息与实时状态快照（由协议层 CmdInfo / CmdBattery / CmdCharger /
 * CmdTouchDetection / CmdHallDetection / CmdHallStatus / CmdStorage / CmdDeviceId / CmdTemperature 聚合）。
 *
 * <p>职责边界：本类只承载协议事实与类型化展示 Schema（{@link #attributes()}、{@link #versions()}），
 * 不包含任何界面中文文案或 UI 格式化逻辑。</p>
 */
public final class RecordDeviceInfo {

    public static final int UNKNOWN = -1;

    /** Biz 声明的版本字段语义键。 */
    public enum VersionKey {
        BUILD_NO
    }

    /** Biz 声明的设备属性语义键。 */
    public enum AttributeKey {
        SERIAL_NUMBER,
        STORAGE
    }

    /** Biz 声明的版本条目（未上报时 value 为空串）。 */
    public record VersionField(@NonNull VersionKey key, @NonNull String value) {
    }

    /** Biz 声明的属性原始值（类型化，不含 UI 格式化文案）。 */
    public sealed interface AttributeValue {
        record Text(@NonNull String value) implements AttributeValue {
        }

        record Storage(long usedMb, long totalMb, long freeMb) implements AttributeValue {
        }
    }

    /** Biz 声明的设备属性条目。 */
    public record AttributeField(@NonNull AttributeKey key, @NonNull AttributeValue value) {
    }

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
    private final int touchDetection;
    private final int hallDetection;
    private final int hallStatus;
    private final int temperature;
    @NonNull
    private final String buildNo;
    @NonNull
    private final String ispVersion;
    @NonNull
    private final String ispBuildNo;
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
                            int touchDetection,
                            int hallDetection,
                            int hallStatus,
                            int temperature,
                            @NonNull String buildNo,
                            @NonNull String ispVersion,
                            @NonNull String ispBuildNo,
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
        this.touchDetection = touchDetection;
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
                UNKNOWN, UNKNOWN, 0L, 0L, 0L, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN,
                "", "", "", "");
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

    public int touchDetection() {
        return touchDetection;
    }

    public int hallDetection() {
        return hallDetection;
    }

    public int hallStatus() {
        return hallStatus;
    }

    /** 固件协议语义（CmdHallStatus cmd=19）：1=滑盖已开（镜头露出），0=滑盖已合，-1=未知。 */
    public boolean isCameraCoverOpen() {
        return hallStatus == 1;
    }

    /** 固件协议语义（CmdHallStatus cmd=19）：0=滑盖已合（镜头遮挡），1=滑盖已开，-1=未知。 */
    public boolean isCameraCoverClosed() {
        return hallStatus == 0;
    }

    public int temperature() {
        return temperature;
    }

    @NonNull
    public String buildNo() {
        return buildNo;
    }

    @NonNull
    public String ispVersion() {
        return ispVersion;
    }

    @NonNull
    public String ispBuildNo() {
        return ispBuildNo;
    }

    @NonNull
    public String emmcFirmware() {
        return emmcFirmware;
    }

    /** AI 吊坠声明的设备属性 Schema（仅语义键 + 原始值，不含 UI 文案）。 */
    @NonNull
    public List<AttributeField> attributes() {
        return List.of(
                new AttributeField(AttributeKey.SERIAL_NUMBER,
                        new AttributeValue.Text(sn.isBlank() ? "" : sn)),
                new AttributeField(AttributeKey.STORAGE,
                        new AttributeValue.Storage(storageUsedMb, storageTotalMb, storageFreeMb)));
    }

    /** AI 吊坠声明的版本 Schema（仅展示 BUILD_NO）。 */
    @NonNull
    public List<VersionField> versions() {
        return List.of(new VersionField(VersionKey.BUILD_NO, buildNo.isBlank() ? "" : buildNo));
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
                                     @NonNull String nextBuildNo,
                                     @NonNull String nextIspVersion,
                                     @NonNull String nextIspBuildNo,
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
                touchDetection,
                hallDetection,
                hallStatus,
                temperature,
                nextBuildNo.isBlank() ? buildNo : nextBuildNo,
                nextIspVersion.isEmpty() ? ispVersion : nextIspVersion,
                nextIspBuildNo.isBlank() ? ispBuildNo : nextIspBuildNo,
                nextEmmcFirmware.isEmpty() ? emmcFirmware : nextEmmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withBattery(int nextBattery) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                nextBattery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withCharger(int nextCharger) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, nextCharger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withStorage(long total, long used, long free) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, total, used, free,
                touchDetection, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withTouchDetection(int enabled) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                enabled, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withHallDetection(int enabled) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, enabled, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withHallStatus(int status) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, status, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withTemperature(int temp) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, btName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, hallStatus, temp, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withBluetoothName(@NonNull String nextBtName) {
        return new RecordDeviceInfo(model, firmware, sn, btAddr, nextBtName,
                battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }

    @NonNull
    public RecordDeviceInfo withDeviceId(@NonNull String nextSn, @NonNull String nextMac) {
        return new RecordDeviceInfo(model, firmware,
                nextSn.isEmpty() ? sn : nextSn,
                nextMac.isEmpty() ? btAddr : nextMac,
                btName, battery, charger, storageTotalMb, storageUsedMb, storageFreeMb,
                touchDetection, hallDetection, hallStatus, temperature, buildNo, ispVersion, ispBuildNo, emmcFirmware);
    }
}
