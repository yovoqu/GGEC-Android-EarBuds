package com.yovo.biz_ggec_record.model;

import androidx.annotation.NonNull;

/**
 * WIFI CmdStatus 快照：设备 STA/AP 连接与 HTTP 服务状态。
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
            @NonNull String mode,
            @NonNull String status,
            @NonNull String cause,
            @NonNull String httpd,
            @NonNull String ssid,
            @NonNull String passwd,
            @NonNull String ip) {
        this.mode = mode;
        this.status = status;
        this.cause = cause;
        this.httpd = httpd;
        this.ssid = ssid;
        this.passwd = passwd;
        this.ip = ip;
    }

    @NonNull
    public static RecordWifiStatus empty() {
        return new RecordWifiStatus("", "", "", "", "", "", "");
    }

    @NonNull
    public String mode() {
        return mode;
    }

    @NonNull
    public String status() {
        return status;
    }

    @NonNull
    public String cause() {
        return cause;
    }

    @NonNull
    public String httpd() {
        return httpd;
    }

    @NonNull
    public String ssid() {
        return ssid;
    }

    @NonNull
    public String passwd() {
        return passwd;
    }

    @NonNull
    public String ip() {
        return ip;
    }
}
