package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed WIFI (biz 3) response & indication models (immutable). */
public final class RecordWifiModels {

    private RecordWifiModels() {
    }

    /** CmdStatus JSON（mode/status/cause/httpd/ssid/passwd/ip）。 */
    public record WifiStatus(
            String mode,
            String status,
            String cause,
            String httpd,
            String ssid,
            String passwd,
            String ip) {
    }

    /** CmdStart ACK JSON（mac/ssid/passwd）。 */
    public record WifiStartAck(String mac, String ssid, String passwd) {
    }
}
