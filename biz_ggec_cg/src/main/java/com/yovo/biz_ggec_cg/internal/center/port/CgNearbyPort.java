package com.yovo.biz_ggec_cg.internal.center.port;

import com.yovo.biz_ggec_cg.api.CgScan;

/** Nearby scan port. Implemented by provider/lib_bluetooth over YoBleClient.subscribeScan. */
public interface CgNearbyPort {

    void start(CgScan.Listener listener);

    void stop();

    boolean isScanning();
}
