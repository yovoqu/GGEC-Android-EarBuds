package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class EndpointVisualStreamRelayTest {

    @Test
    public void singleSubscriptionCompressesOnceAndAtomicallyRoutesBetweenAmbientAndRealtime() {
        FakeVisionEndpoint endpoint = new FakeVisionEndpoint("endpoint.pendant", true);
        AtomicBoolean globalEnabled = new AtomicBoolean(true);
        AtomicInteger compressCount = new AtomicInteger();
        List<MediaFrame> ambientFrames = new ArrayList<>();
        List<MediaFrame> realtimeFrames = new ArrayList<>();

        Executor directExecutor = Runnable::run;
        EndpointVisualStreamRelay relay = new EndpointVisualStreamRelay(
                endpoint,
                globalEnabled::get,
                ambientFrames::add,
                (sourceId, jpeg, ts) -> {
                    compressCount.incrementAndGet();
                    return new MediaFrame(
                            sourceId, MediaModality.IMAGE, "image/jpeg", jpeg, ts, 640, 480, 0L,
                            Map.of(MediaFrame.META_VISUAL_DHASH64, "0123456789abcdef"));
                },
                directExecutor);

        // 1. Start ambient perception -> exactly 1 endpoint subscription
        relay.ensureAmbientSubscribed();
        assertEquals(1, endpoint.subscribeCount.get());
        assertEquals(1, endpoint.activeImageConsumers.size());

        endpoint.emitFrame(new byte[]{1, 1}, 100L);
        assertEquals(1, compressCount.get());
        assertEquals(1, ambientFrames.size());
        assertEquals(0, realtimeFrames.size());
        assertArrayEquals(new byte[]{1, 1}, ambientFrames.get(0).payload());

        // 2. Attach realtime MediaInputSource -> reuses the SAME single subscription (zero double subscription)
        MediaInputSource rtSource = relay.asRealtimeMediaInputSource();
        AgentSubscription rtSub = rtSource.open(realtimeFrames::add, err -> {
        });
        assertEquals("Realtime attach must NOT open a second subscribeImageStream()",
                1, endpoint.subscribeCount.get());
        assertEquals(1, endpoint.activeImageConsumers.size());
        assertTrue(relay.hasActiveRealtimeConsumer());

        // Frame while realtime is attached -> compressed ONCE, routed ONLY to realtime (never ambient)
        endpoint.emitFrame(new byte[]{2, 2}, 200L);
        assertEquals("Frame must be compressed exactly once", 2, compressCount.get());
        assertEquals("Ambient must not receive frames while realtime consumer is attached", 1, ambientFrames.size());
        assertEquals(1, realtimeFrames.size());
        assertArrayEquals(new byte[]{2, 2}, realtimeFrames.get(0).payload());

        // 3. Detach realtime -> subscription remains active for ambient, routing seamlessly returns to ambient
        rtSub.cancel();
        assertFalse(relay.hasActiveRealtimeConsumer());
        assertEquals(1, endpoint.activeImageConsumers.size());
        assertEquals(0, endpoint.unsubscribeCount.get());

        endpoint.emitFrame(new byte[]{3, 3}, 300L);
        assertEquals(3, compressCount.get());
        assertEquals(2, ambientFrames.size());
        assertEquals(1, realtimeFrames.size());
        assertArrayEquals(new byte[]{3, 3}, ambientFrames.get(1).payload());

        // 4. Disconnect unsubscribes; reconnect subscribes once again
        endpoint.connected = false;
        relay.onEndpointDisconnected();
        assertEquals(0, endpoint.activeImageConsumers.size());
        assertEquals(1, endpoint.unsubscribeCount.get());

        endpoint.connected = true;
        relay.ensureAmbientSubscribed();
        assertEquals(2, endpoint.subscribeCount.get());
        assertEquals(1, endpoint.activeImageConsumers.size());

        relay.close();
        assertEquals(0, endpoint.activeImageConsumers.size());
    }

    @Test
    public void runsCompressionOffBleTapThreadAndDropsOldestPendingFramesWhenWorkerBusy() throws Exception {
        FakeVisionEndpoint endpoint = new FakeVisionEndpoint("endpoint.pendant", true);
        String bleTapThreadName = Thread.currentThread().getName();
        AtomicReference<String> workerThreadName = new AtomicReference<>();

        CountDownLatch frame1Entered = new CountDownLatch(1);
        CountDownLatch releaseFrame1 = new CountDownLatch(1);
        CountDownLatch twoProcessed = new CountDownLatch(2);
        List<Long> processedTimestamps = new CopyOnWriteArrayList<>();

        // Use real single-thread worker via default executor? Construct with dedicated worker via relay constructor
        // by exercising the real background thread pattern:
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "TestVisualWorker");
            t.setDaemon(true);
            return t;
        });
        EndpointVisualStreamRelay relay = new EndpointVisualStreamRelay(
                endpoint,
                () -> true,
                frame -> {
                    processedTimestamps.add(frame.timestampMs());
                    twoProcessed.countDown();
                },
                (sourceId, jpeg, ts) -> {
                    workerThreadName.set(Thread.currentThread().getName());
                    if (ts == 100L) {
                        frame1Entered.countDown();
                        try {
                            releaseFrame1.await(3, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return MediaFrame.image(sourceId, jpeg, "image/jpeg", ts);
                },
                worker);
        try {
            relay.ensureAmbientSubscribed();

            // Emit frame 1 and wait until worker thread is busy inside compressor
            endpoint.emitFrame(new byte[]{1}, 100L);
            assertTrue("Worker should begin processing frame 1", frame1Entered.await(3, TimeUnit.SECONDS));

            // While worker is busy on frame 1, burst frames 2, 3, 4 on BLE tap thread -> non-blocking drop-oldest!
            endpoint.emitFrame(new byte[]{2}, 200L);
            endpoint.emitFrame(new byte[]{3}, 300L);
            endpoint.emitFrame(new byte[]{4}, 400L);

            releaseFrame1.countDown();
            assertTrue("Worker should process frame 1 and latest frame 4", twoProcessed.await(3, TimeUnit.SECONDS));

            assertNotEquals("Compression must run off BLE tap thread", bleTapThreadName, workerThreadName.get());
            assertEquals("Intermediate frames 200 and 300 must be dropped while busy",
                    List.of(100L, 400L), List.copyOf(processedTimestamps));
        } finally {
            relay.close();
            worker.shutdownNow();
        }
    }

    private static final class FakeVisionEndpoint implements AgentEndpointPort {
        final String id;
        volatile boolean connected;
        final AtomicInteger subscribeCount = new AtomicInteger();
        final AtomicInteger unsubscribeCount = new AtomicInteger();
        final CopyOnWriteArrayList<ImageConsumer> activeImageConsumers = new CopyOnWriteArrayList<>();

        FakeVisionEndpoint(String id, boolean connected) {
            this.id = id;
            this.connected = connected;
        }

        void emitFrame(byte[] jpeg, long ts) {
            for (ImageConsumer c : activeImageConsumers) {
                c.onJpeg(jpeg, ts);
            }
        }

        @NonNull
        @Override
        public String endpointId() {
            return id;
        }

        @NonNull
        @Override
        public EndpointKind kind() {
            return EndpointKind.MULTIMODAL_WEARABLE;
        }

        @NonNull
        @Override
        public AiAudioTransportMode audioTransportMode() {
            return AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        @Override
        public boolean supportsVision() {
            return true;
        }

        @NonNull
        @Override
        public Subscription subscribeImageStream(@NonNull ImageConsumer consumer) {
            subscribeCount.incrementAndGet();
            activeImageConsumers.add(consumer);
            return () -> {
                if (activeImageConsumers.remove(consumer)) {
                    unsubscribeCount.incrementAndGet();
                }
            };
        }

        @NonNull
        @Override
        public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
            return () -> {
            };
        }
    }
}
