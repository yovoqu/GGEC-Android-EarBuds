package com.yovo.biz_ggec_cg.internal.center.port;

/**
 * The single link the protocol layer sees. Carries raw bytes and readiness only; no GATT/UUID/scan
 * and no lib_bluetooth types leak in.
 */
public interface CgCommandLink {

    void open(String macAddress);

    void close();

    void release();

    boolean write(byte[] payload);

    void setListener(Listener listener);

    interface Listener {
        void onReady(boolean ready);

        void onInbound(byte[] value);

        void onLinkError(String message);

        /** Raw chunk from the BLE audio stream characteristic (separate from BF frames). */
        default void onAudioStream(byte[] value) {
        }

        /** Raw chunk from the BLE audio command characteristic. */
        default void onAudioCmd(byte[] value) {
        }
    }
}
