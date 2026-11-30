package com.yovo.biz_ggec_cg.internal.center.port;

/** Classic (A2DP/SPP) radio side, used for audio path readiness. Minimal by design. */
public interface CgClassicRadio {

    void open(String classicAddress);

    void close();

    boolean isReady();
}
