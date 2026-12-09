package com.ggec.iot.domain.record.model;

/**
 * WIFI CmdStatus 快照（领域侧）：设备 WiFi 连接与服务状态。
 */
public final class RecordWifiStatus {

    private final String mode;
    private final String status;
    private final String cause;
    private final String httpd;
    private final String ssid;
    private final String passwd;
    private final String ip;

    public RecordWifiStatus(
            String mode,
            String status,
            String cause,
            String httpd,
            String ssid,
            String passwd,
            String ip) {
        this.mode = mode == null ? "" : mode;
        this.status = status == null ? "" : status;
        this.cause = cause == null ? "" : cause;
        this.httpd = httpd == null ? "" : httpd;
        this.ssid = ssid == null ? "" : ssid;
        this.passwd = passwd == null ? "" : passwd;
        this.ip = ip == null ? "" : ip;
    }

    public static RecordWifiStatus empty() {
        return new RecordWifiStatus("", "", "", "", "", "", "");
    }

    public String mode() {
        return mode;
    }

    public String status() {
        return status;
    }

    public String cause() {
        return cause;
    }

    public String httpd() {
        return httpd;
    }

    public String ssid() {
        return ssid;
    }

    public String passwd() {
        return passwd;
    }

    public String ip() {
        return ip;
    }
}
