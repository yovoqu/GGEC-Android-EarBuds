package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.model.session.AgentError;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class DataSourceDecouplingAndRelayTest {

    @Test
    public void noOpInterceptorsPassFramesThroughWithoutMutation() {
        byte[] pcm = new byte[]{1, 2, 3, 4};
        List<byte[]> receivedPcm = new ArrayList<>();
        AtomicInteger receivedRate = new AtomicInteger();
        AtomicReference<Long> receivedAudioTs = new AtomicReference<>();

        AudioStreamInterceptor.InterceptedSink audioSink =
                AudioStreamInterceptor.NO_OP.attach("phone_mic", (bytes, rate, ts) -> {
                    receivedPcm.add(bytes);
                    receivedRate.set(rate);
                    receivedAudioTs.set(ts);
                });
        audioSink.onPcm16(pcm, 16_000, 1234L);
        audioSink.close();

        assertEquals(1, receivedPcm.size());
        assertSame(pcm, receivedPcm.get(0));
        assertEquals(16_000, receivedRate.get());
        assertEquals(Long.valueOf(1234L), receivedAudioTs.get());

        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 9, 8};
        List<byte[]> receivedJpeg = new ArrayList<>();
        AtomicReference<Long> receivedVisualTs = new AtomicReference<>();

        VisualFrameInterceptor.InterceptedSink visualSink =
                VisualFrameInterceptor.NO_OP.attach("ep.wearable:image", (bytes, ts) -> {
                    receivedJpeg.add(bytes);
                    receivedVisualTs.set(ts);
                });
        visualSink.onJpeg(jpeg, 5678L);
        visualSink.close();

        assertEquals(1, receivedJpeg.size());
        assertSame(jpeg, receivedJpeg.get(0));
        assertEquals(Long.valueOf(5678L), receivedVisualTs.get());
    }

    @Test
    public void endpointAudioStreamRelaySharesSingleSubscriptionAndPrioritizesRealtimeOverStandby() {
        FakeAudioEndpoint endpoint = new FakeAudioEndpoint("ep.pendant");
        RecordingAudioInterceptor interceptor = new RecordingAudioInterceptor();
        EndpointAudioStreamRelay relay = new EndpointAudioStreamRelay(endpoint, interceptor);

        List<byte[]> standbyFrames = new ArrayList<>();
        List<byte[]> realtimeFrames = new ArrayList<>();

        // 1. Standby consumer attaches -> single upstream subscription and single interceptor attachment.
        Subscription standbySub = relay.attachStandbyConsumer((pcm, rate) -> standbyFrames.add(pcm));
        assertEquals(1, endpoint.subscribeCount.get());
        assertEquals(1, interceptor.attachCount.get());
        assertEquals(List.of("ep.pendant:audio"), interceptor.attachedStreamIds);
        assertTrue(relay.isEndpointSubscribed());
        assertTrue(relay.hasActiveStandbyConsumer());
        assertFalse(relay.hasActiveRealtimeConsumer());

        endpoint.emitPcm(new byte[]{10, 11}, 16_000);
        assertEquals(1, standbyFrames.size());
        assertEquals(0, realtimeFrames.size());
        assertArrayEquals(new byte[]{10, 11}, standbyFrames.get(0));
        assertEquals(1, interceptor.seenFrames.get());

        // 2. Realtime consumer attaches -> reuses the SAME subscription and SAME interceptor attachment.
        AudioInputStream realtimeStream = relay.asRealtimeAudioInputStream();
        AgentSubscription realtimeSub = realtimeStream.open(new AudioInputStream.AudioFrameConsumer() {
            @Override
            public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                realtimeFrames.add(pcm16);
            }

            @Override
            public void onError(@NonNull AgentError error) {
            }
        });
        assertEquals("Realtime attach must reuse existing upstream subscription", 1, endpoint.subscribeCount.get());
        assertEquals("Realtime attach must apply AudioStreamInterceptor once", 1, interceptor.attachCount.get());
        assertTrue(relay.hasActiveRealtimeConsumer());

        // While realtime is attached, PCM routes EXCLUSIVELY to realtime (zero standby overlap).
        endpoint.emitPcm(new byte[]{20, 21}, 16_000);
        assertEquals(1, standbyFrames.size());
        assertEquals(1, realtimeFrames.size());
        assertArrayEquals(new byte[]{20, 21}, realtimeFrames.get(0));
        assertEquals(2, interceptor.seenFrames.get());

        // 3. Realtime detaches -> subscription stays alive for standby and routing falls back seamlessly.
        realtimeSub.cancel();
        assertFalse(relay.hasActiveRealtimeConsumer());
        assertTrue(relay.isEndpointSubscribed());
        assertEquals(0, endpoint.unsubscribeCount.get());
        assertEquals(0, interceptor.closeCount.get());

        endpoint.emitPcm(new byte[]{30, 31}, 16_000);
        assertEquals(2, standbyFrames.size());
        assertEquals(1, realtimeFrames.size());
        assertArrayEquals(new byte[]{30, 31}, standbyFrames.get(1));

        // 4. Standby detaches -> upstream unsubscribes and intercepted sink closes cleanly.
        standbySub.unsubscribe();
        assertFalse(relay.hasActiveStandbyConsumer());
        assertFalse(relay.isEndpointSubscribed());
        assertEquals(1, endpoint.unsubscribeCount.get());
        assertEquals(1, interceptor.closeCount.get());
    }

    @Test
    public void agentMediaAdapterUsesInjectedInterceptorAndClosesSinksOnCancel() {
        FakeAudioCapture phoneMic = new FakeAudioCapture();
        FakeAudioEndpoint endpoint = new FakeAudioEndpoint("ep.wearable");
        RecordingAudioInterceptor interceptor = new RecordingAudioInterceptor();
        EndpointMediaHub hub = new EndpointMediaHub(
                interceptor,
                VisualFrameInterceptor.NO_OP,
                () -> false,
                frame -> {
                });

        AgentMediaAdapter adapter = new AgentMediaAdapter(
                phoneMic,
                mediaUsage -> fakePlayback(),
                fakeAudioRoutePort(),
                interceptor,
                hub);

        // 1. Phone mic stream attaches "phone_mic" and closes sink on cancel().
        List<byte[]> phoneFrames = new ArrayList<>();
        AgentSubscription phoneSub = adapter.wrapPhoneMicStream().open(new AudioInputStream.AudioFrameConsumer() {
            @Override
            public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                phoneFrames.add(pcm16);
            }

            @Override
            public void onError(@NonNull AgentError error) {
            }
        });
        assertEquals(1, interceptor.attachCount.get());
        assertEquals("phone_mic", interceptor.attachedStreamIds.get(0));
        phoneMic.emitPcm(new byte[]{1, 2}, 16_000);
        assertEquals(1, phoneFrames.size());
        assertArrayEquals(new byte[]{1, 2}, phoneFrames.get(0));

        phoneSub.cancel();
        phoneSub.cancel(); // idempotent cancel
        assertEquals(1, phoneMic.stopCount.get());
        assertEquals(1, interceptor.closeCount.get());

        // 2. Endpoint stream delegates through EndpointMediaHub and shares single subscription with standby.
        List<byte[]> standbyFrames = new ArrayList<>();
        List<byte[]> endpointRtFrames = new ArrayList<>();
        Subscription standbySub = adapter.attachStandbyAudioConsumer(endpoint, (pcm, rate) -> standbyFrames.add(pcm));
        AgentSubscription endpointSub = adapter.wrapEndpointAudioStream(endpoint)
                .open(new AudioInputStream.AudioFrameConsumer() {
                    @Override
                    public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                        endpointRtFrames.add(pcm16);
                    }

                    @Override
                    public void onError(@NonNull AgentError error) {
                    }
                });

        assertEquals(1, endpoint.subscribeCount.get());
        assertEquals(2, interceptor.attachCount.get());
        assertEquals("ep.wearable:audio", interceptor.attachedStreamIds.get(1));

        endpoint.emitPcm(new byte[]{7, 8}, 16_000);
        assertEquals(0, standbyFrames.size());
        assertEquals(1, endpointRtFrames.size());

        endpointSub.cancel();
        standbySub.unsubscribe();
        assertEquals(1, endpoint.unsubscribeCount.get());
        assertEquals(2, interceptor.closeCount.get());

        // 3. Standalone AgentMediaAdapter without hub still intercepts endpoint audio and closes on cancel().
        FakeAudioEndpoint standaloneEndpoint = new FakeAudioEndpoint("ep.standalone");
        RecordingAudioInterceptor standaloneInterceptor = new RecordingAudioInterceptor();
        AgentMediaAdapter standaloneAdapter = new AgentMediaAdapter(
                phoneMic,
                mediaUsage -> fakePlayback(),
                fakeAudioRoutePort(),
                standaloneInterceptor);

        List<byte[]> standaloneFrames = new ArrayList<>();
        AgentSubscription standaloneSub = standaloneAdapter.wrapEndpointAudioStream(standaloneEndpoint)
                .open(new AudioInputStream.AudioFrameConsumer() {
                    @Override
                    public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                        standaloneFrames.add(pcm16);
                    }

                    @Override
                    public void onError(@NonNull AgentError error) {
                    }
                });
        assertEquals(1, standaloneInterceptor.attachCount.get());
        assertEquals(List.of("ep.standalone:audio"), standaloneInterceptor.attachedStreamIds);
        standaloneEndpoint.emitPcm(new byte[]{9, 9}, 16_000);
        assertEquals(1, standaloneFrames.size());

        standaloneSub.cancel();
        assertEquals(1, standaloneEndpoint.unsubscribeCount.get());
        assertEquals(1, standaloneInterceptor.closeCount.get());

        hub.closeAll();
    }

    private static final class RecordingAudioInterceptor implements AudioStreamInterceptor {
        final AtomicInteger attachCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();
        final AtomicInteger seenFrames = new AtomicInteger();
        final CopyOnWriteArrayList<String> attachedStreamIds = new CopyOnWriteArrayList<>();

        @NonNull
        @Override
        public InterceptedSink attach(@NonNull String streamId, @NonNull FrameSink downstream) {
            attachCount.incrementAndGet();
            attachedStreamIds.add(streamId);
            return new InterceptedSink() {
                @Override
                public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                    seenFrames.incrementAndGet();
                    downstream.onPcm16(pcm16, sampleRateHz, timestampMs);
                }

                @Override
                public void close() {
                    closeCount.incrementAndGet();
                }
            };
        }
    }

    private static final class FakeAudioCapture implements AiAudioCapture {
        private Listener listener;
        final AtomicInteger stopCount = new AtomicInteger();

        @Override
        public void start(@NonNull Listener listener) {
            this.listener = listener;
        }

        void emitPcm(@NonNull byte[] pcm16, int sampleRateHz) {
            Listener current = listener;
            if (current != null) {
                current.onPcm(pcm16, sampleRateHz);
            }
        }

        @Override
        public void stop() {
            listener = null;
            stopCount.incrementAndGet();
        }
    }

    private static final class FakeAudioEndpoint implements AgentEndpointPort {
        final String id;
        final AtomicInteger subscribeCount = new AtomicInteger();
        final AtomicInteger unsubscribeCount = new AtomicInteger();
        final CopyOnWriteArrayList<PcmConsumer> activeConsumers = new CopyOnWriteArrayList<>();

        FakeAudioEndpoint(@NonNull String id) {
            this.id = id;
        }

        void emitPcm(@NonNull byte[] pcm16, int sampleRateHz) {
            for (PcmConsumer consumer : activeConsumers) {
                consumer.onPcm16(pcm16, sampleRateHz);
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
            return true;
        }

        @Override
        public boolean supportsHardwareVad() {
            return true;
        }

        @NonNull
        @Override
        public Subscription subscribeAudioStream(@NonNull PcmConsumer consumer) {
            subscribeCount.incrementAndGet();
            activeConsumers.add(consumer);
            return () -> {
                if (activeConsumers.remove(consumer)) {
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

    @NonNull
    private static AiAudioPlayback fakePlayback() {
        return new AiAudioPlayback() {
            @Override public void start(int sampleRateHz) {}
            @Override public void write(byte[] pcm16, String itemId, int contentIndex) {}
            @Override public void flush() {}
            @Override public int currentPlayedDurationMs() { return 0; }
            @Override public Heard captureHeard() { return null; }
            @Override public boolean isPlaying() { return false; }
            @Override public void stop() {}
        };
    }

    @NonNull
    private static AiAudioRoutePort fakeAudioRoutePort() {
        return (AiAudioRoutePort) Proxy.newProxyInstance(
                AiAudioRoutePort.class.getClassLoader(),
                new Class<?>[]{AiAudioRoutePort.class},
                (proxy, method, args) -> null);
    }
}
