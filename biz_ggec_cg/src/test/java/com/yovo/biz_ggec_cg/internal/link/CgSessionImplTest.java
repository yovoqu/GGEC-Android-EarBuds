package com.yovo.biz_ggec_cg.internal.link;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.internal.center.catalog.CgCatalogImpl;
import com.yovo.biz_ggec_cg.internal.center.port.CgClassicRadio;
import com.yovo.biz_ggec_cg.internal.center.port.CgCommandLink;
import com.yovo.biz_ggec_cg.internal.center.port.CgScheduler;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfCodec;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFlags;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class CgSessionImplTest {

    private static final class FakeLink implements CgCommandLink {
        final List<byte[]> written = new ArrayList<>();
        Listener listener;
        String openedMac;

        @Override
        public void open(String macAddress) {
            openedMac = macAddress;
        }

        @Override
        public void close() {
        }

        @Override
        public void release() {
        }

        @Override
        public boolean write(byte[] payload) {
            written.add(payload);
            return true;
        }

        @Override
        public void setListener(Listener listener) {
            this.listener = listener;
        }
    }

    /** Runs scheduled tasks immediately (used for queue pump / excluding explicit timeouts). */
    private static final class ImmediatePumpScheduler implements CgScheduler {
        @Override
        public Cancellable postDelayed(Runnable task, long delayMs) {
            if (delayMs <= 500L) {
                task.run();
            }
            return () -> {
            };
        }
    }

    private static final class FakeClassic implements CgClassicRadio {
        @Override
        public void open(String classicAddress) {
        }

        @Override
        public void close() {
        }

        @Override
        public boolean isReady() {
            return false;
        }
    }

    @Test
    public void readyTriggersVersionThenBaselineAndNotifiesSnapshot() {
        FakeLink link = new FakeLink();
        CgSessionImpl session = new CgSessionImpl(link, new ImmediatePumpScheduler(), new FakeClassic(),
                new CgCatalogImpl(), CgCatalogImpl.MODEL_CG01);
        AtomicInteger snapshotEvents = new AtomicInteger();
        session.observe(new CgControl.Listener() {
            @Override
            public void onStateChanged(CgControl.State state) {
            }

            @Override
            public void onSnapshotChanged(CgDevice.Snapshot snapshot) {
                snapshotEvents.incrementAndGet();
            }
        });

        session.connect("AA:BB:CC:DD:EE:FF", "");
        assertEquals("AA:BB:CC:DD:EE:FF", link.openedMac);

        link.listener.onReady(true);
        assertEquals(CgControl.State.READY, session.snapshot().connection());
        assertEquals(1, link.written.size()); // Version handshake sent first
        assertEquals(0, BfCodec.decode(link.written.get(0)).bizCmd);

        // ACK Version -> pumps Info
        link.listener.onInbound(BfCodec.encode(BfFrame.build(0, 0).cmdType(BfFlags.CMD_TYPE_ACK).build()));
        assertEquals(2, link.written.size());

        String json = "{\"battery\":77,\"charger\":1,\"firmware\":\"9.9.9\",\"model\":\"CG01\","
                + "\"sn\":\"SN9\",\"bt_addr\":\"11:22:33:44:55:66\",\"bt_name\":\"CG01\","
                + "\"time\":1763000000000}";
        byte[] response = BfCodec.encode(BfFrame.build(1, 0)
                .cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_JSON)
                .data(json.getBytes(StandardCharsets.UTF_8))
                .build());
        link.listener.onInbound(response);

        CgDevice.Snapshot snapshot = session.snapshot();
        assertEquals("9.9.9", snapshot.deviceInfo().firmware());
        assertEquals("CG01", snapshot.deviceInfo().model());
        assertEquals(77, snapshot.battery().level());
        assertEquals(1, snapshot.battery().chargerState());
        assertTrue(snapshotEvents.get() >= 1);
    }

    @Test
    public void disconnectResetsSnapshotAndGoesIdle() {
        FakeLink link = new FakeLink();
        CgSessionImpl session = new CgSessionImpl(link, new ImmediatePumpScheduler(), new FakeClassic(),
                new CgCatalogImpl(), CgCatalogImpl.MODEL_CG01);
        session.connect("AA:BB:CC:DD:EE:FF", "");
        link.listener.onReady(true);
        link.listener.onInbound(BfCodec.encode(BfFrame.build(0, 0).cmdType(BfFlags.CMD_TYPE_ACK).build()));
        String json = "{\"battery\":77,\"charger\":1,\"firmware\":\"9.9.9\",\"model\":\"CG01\"}";
        link.listener.onInbound(BfCodec.encode(BfFrame.build(1, 0)
                .cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_JSON)
                .data(json.getBytes(StandardCharsets.UTF_8))
                .build()));
        assertEquals(77, session.snapshot().battery().level());

        session.disconnect();
        assertEquals(CgControl.State.IDLE, session.snapshot().connection());
        assertEquals(CgDevice.Battery.UNKNOWN_LEVEL, session.snapshot().battery().level());
        assertEquals("", session.snapshot().deviceInfo().firmware());
    }

    @Test
    public void indicationUpdatesSnapshotWithoutCompletingInFlightRequest() {
        FakeLink link = new FakeLink();
        CgSessionImpl session = new CgSessionImpl(link, new ImmediatePumpScheduler(), new FakeClassic(),
                new CgCatalogImpl(), CgCatalogImpl.MODEL_CG01);
        session.connect("AA:BB:CC:DD:EE:FF", "");
        link.listener.onReady(true);

        // Version REQ is in-flight; send a Battery IND (biz=1, cmd=4) and a Version IND (biz=0, cmd=0)
        link.listener.onInbound(BfCodec.encode(BfFrame.build(1, 4)
                .cmdType(BfFlags.CMD_TYPE_IND)
                .dataType(BfFlags.DATA_TYPE_U8)
                .data((byte) 88).build()));
        assertEquals(88, session.snapshot().battery().level());

        // Version IND must NOT complete the in-flight Version REQ (so Info is not pumped yet)
        link.listener.onInbound(BfCodec.encode(BfFrame.build(0, 0).cmdType(BfFlags.CMD_TYPE_IND).build()));
        assertEquals(1, link.written.size());

        // Real Version ACK completes Version REQ and pumps Info
        link.listener.onInbound(BfCodec.encode(BfFrame.build(0, 0).cmdType(BfFlags.CMD_TYPE_ACK).build()));
        assertEquals(2, link.written.size());
    }
}
