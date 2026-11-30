package com.yovo.biz_ggec_cg.internal.center.port;

/** Sends raw bytes onto the device link. Implemented by provider/lib_bluetooth. */
public interface CgTransportPort {

    boolean send(byte[] data);
}
