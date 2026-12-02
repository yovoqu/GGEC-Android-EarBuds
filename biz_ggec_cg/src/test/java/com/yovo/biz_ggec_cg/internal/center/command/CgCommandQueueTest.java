package com.yovo.biz_ggec_cg.internal.center.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_cg.api.CgControl.CommandCallback;
import com.yovo.biz_ggec_cg.api.CgControl.ResultCode;
import com.yovo.biz_ggec_cg.internal.center.port.CgScheduler;
import com.yovo.biz_ggec_cg.internal.center.port.CgTransportPort;
import com.yovo.biz_ggec_cg.internal.center.protocol.devcmd.DevCommandCodec;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class CgCommandQueueTest {

    private static final class ManualScheduler implements CgScheduler {
        private final List<Task> tasks = new ArrayList<>();
        private long now = 0L;

        private final class Task implements Cancellable {
            long due;
            Runnable runnable;
            boolean cancelled;

            @Override
            public void cancel() {
                cancelled = true;
            }
        }

        @Override
        public Cancellable postDelayed(Runnable task, long delayMs) {
            Task t = new Task();
            t.due = now + delayMs;
            t.runnable = task;
            tasks.add(t);
            return t;
        }

        void advance(long ms) {
            now += ms;
            boolean ran = true;
            while (ran) {
                ran = false;
                for (Task t : new ArrayList<>(tasks)) {
                    if (!t.cancelled && t.due <= now) {
                        tasks.remove(t);
                        t.runnable.run();
                        ran = true;
                    }
                }
            }
        }
    }

    private static final class RecordingTransport implements CgTransportPort {
        final List<byte[]> sent = new ArrayList<>();
        boolean result = true;

        @Override
        public boolean send(byte[] data) {
            sent.add(data);
            return result;
        }
    }

    private static final class Holder implements CommandCallback {
        int calls;
        ResultCode code;
        Object data;

        @Override
        public void onCompleted(ResultCode code, Object data, String message) {
            this.calls++;
            this.code = code;
            this.data = data;
        }
    }

    @Test
    public void sendsAndCompletesOnMatchingInbound() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        queue.setReady(true);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h));
        assertEquals(1, transport.sent.size());
        assertEquals(1, queue.pendingCount());
        assertFalse(queue.onInbound(0x20, 0x21, "WRONG_SID"));
        assertTrue(queue.onInbound(0x20, 0x20, "PARSED"));
        assertEquals(1, h.calls);
        assertEquals(ResultCode.SUCCESS, h.code);
        assertEquals("PARSED", h.data);
        assertEquals(0, queue.pendingCount());
    }

    @Test
    public void timesOutWhenNoResponse() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        queue.setReady(true);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h).timeoutMs(100L));
        scheduler.advance(100L);
        assertEquals(1, h.calls);
        assertEquals(ResultCode.TIMEOUT, h.code);
        assertEquals(0, queue.pendingCount());
    }

    @Test
    public void ignoresEnqueueWhenNotReady() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h));
        assertEquals(0, transport.sent.size());
    }

    @Test
    public void mismatchedInboundIsNotHandled() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        queue.setReady(true);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h));
        assertFalse(queue.onInbound(0x21, 0x21, "OTHER"));
        assertEquals(0, h.calls);
        assertEquals(1, queue.pendingCount());
    }

    @Test
    public void noResponseCompletesAfterDelay() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        queue.setReady(true);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h).needResponse(false));
        assertEquals(1, transport.sent.size());
        scheduler.advance(50L);
        assertEquals(1, h.calls);
        assertEquals(ResultCode.SUCCESS, h.code);
    }

    @Test
    public void nckFailsInFlight() {
        ManualScheduler scheduler = new ManualScheduler();
        RecordingTransport transport = new RecordingTransport();
        CgCommandQueue queue = new CgCommandQueue(transport, scheduler);
        queue.setReady(true);
        Holder h = new Holder();
        queue.enqueue(new CgCommand(DevCommandCodec.info(), h));
        assertTrue(queue.onNck(0x20, 0x20, 11));
        assertEquals(1, h.calls);
        assertEquals(ResultCode.FAILED, h.code);
    }
}
