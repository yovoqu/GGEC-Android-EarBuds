package com.ggec.iot.provider.biz_ggec_record.device;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.biz_ggec_record.api.RecordConnectionObserver;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordNearbyObserver;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.RecordSessionObserver;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.api.YoRecordNearby;
import com.yovo.biz_ggec_record.model.RecordAudioCodec;
import com.yovo.biz_ggec_record.model.RecordAvParams;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillResult;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class RecordAgentEndpointTest {

    @Test
    public void emitsConnectedAndDisconnectedEventsWithoutPushingDeviceAvParamsFromAgentLayer() {
        FakeClient client = new FakeClient(false, RecordAvParams.empty());
        RecordAgentEndpoint endpoint = createEndpoint(client);
        List<AgentEndpointPort.EndpointEvent> events = new ArrayList<>();
        endpoint.observeEvents(events::add);

        client.setReady(true);
        client.emitConnection(RecordControl.State.READY);
        assertEquals(1, events.size());
        assertTrue(events.get(0) instanceof AgentEndpointPort.EndpointEvent.Connected);
        assertEquals("Agent endpoint bridge must never mutate device AV params on connect",
                0, client.avParamsCallCount);

        // Repeated READY does not emit duplicate Connected
        client.emitConnection(RecordControl.State.READY);
        assertEquals(1, events.size());

        // Disconnect emits Disconnected cleanly
        client.setReady(false);
        client.emitConnection(RecordControl.State.DISCONNECTED);
        assertEquals(2, events.size());
        assertTrue(events.get(1) instanceof AgentEndpointPort.EndpointEvent.Disconnected);

        endpoint.close();
    }

    @Test
    public void ambientAndVisualStreamActiveDelegateToContinuousAvStreamActive() {
        FakeClient client = new FakeClient(true, RecordAvParams.empty());
        client.avStatus = new RecordAvStatus(1, 0, 0);
        client.continuousAvStreamActive = false;

        RecordAgentEndpoint endpoint = createEndpoint(client);
        try {
            assertFalse("Transient camera capture suppression must keep ambient stream false",
                    endpoint.isAmbientStreamActive());
            assertFalse("Transient camera capture suppression must keep visual stream false",
                    endpoint.isVisualStreamActive());

            client.continuousAvStreamActive = true;
            assertTrue(endpoint.isAmbientStreamActive());
            assertTrue(endpoint.isVisualStreamActive());

            // Audio-only continuous stream (avType=1) -> ambient true, visual false
            client.avStatus = new RecordAvStatus(1, 1, 0);
            assertTrue(endpoint.isAmbientStreamActive());
            assertFalse(endpoint.isVisualStreamActive());
        } finally {
            endpoint.close();
        }
    }

    private static RecordAgentEndpoint createEndpoint(FakeClient client) {
        YoRecordNearby noopNearby = new YoRecordNearby() {
            @Override public void filterModels(@NonNull Set<String> modelIds) {}
            @Override public void start(@Nullable RecordNearbyObserver observer) {}
            @Override public void stop() {}
            @Override public boolean isScanning() { return false; }
        };
        DeviceSkill noopSkill = new DeviceSkill() {
            @NonNull
            @Override
            public DeviceSkillDescriptor describe() {
                return new DeviceSkillDescriptor(
                        "device-ai-pendant", "wearable", "AI Pendant", "CG01",
                        "summary", List.of(), List.of(), List.of());
            }

            @Override
            public boolean isAvailable() {
                return client.isReady();
            }

            @Override
            public void execute(
                    @NonNull String operationName,
                    String argumentsJson,
                    @NonNull Consumer<DeviceSkillResult> callback) {
            }
        };
        DomainDeviceSkill domainSkill = new DomainDeviceSkill() {
            @NonNull
            @Override
            public Snapshot describe() {
                return new Snapshot(
                        "device-ai-pendant", "wearable", "AI Pendant", "CG01",
                        "summary", "# AI Pendant", "compact", "hash", List.of());
            }

            @Override
            public boolean isAvailable() {
                return client.isReady();
            }

            @Override
            public void execute(
                    @NonNull String operationName,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<AiToolResult> callback) {
            }
        };
        RecordRuntime runtime = new RecordRuntime(noopNearby, client, noopSkill);
        return new RecordAgentEndpoint(runtime, domainSkill);
    }

    private static final class FakeClient implements YoRecordClient {
        private volatile boolean ready;
        private final RecordAvParams avParams;
        volatile RecordAvStatus avStatus = RecordAvStatus.empty();
        volatile boolean continuousAvStreamActive;
        int avParamsCallCount;
        private final CopyOnWriteArrayList<RecordControl.Listener> listeners = new CopyOnWriteArrayList<>();

        FakeClient(boolean ready, RecordAvParams avParams) {
            this.ready = ready;
            this.avParams = avParams;
        }

        void setReady(boolean ready) {
            this.ready = ready;
        }

        void emitConnection(@NonNull RecordControl.State state) {
            for (RecordControl.Listener listener : listeners) {
                listener.onConnectionChanged(state, null);
            }
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @NonNull
        @Override
        public RecordAvParams avParams() {
            return avParams;
        }

        @NonNull
        @Override
        public RecordAvStatus avStatus() {
            return avStatus;
        }

        @Override
        public boolean isContinuousAvStreamActive() {
            return continuousAvStreamActive;
        }

        @Override
        public void setAvParams(int audioRateKbps, double videoFps) {
            avParamsCallCount++;
        }

        @Override
        public void watch(@NonNull RecordControl.Listener listener) {
            listeners.addIfAbsent(listener);
        }

        @Override
        public void unwatch(@NonNull RecordControl.Listener listener) {
            listeners.remove(listener);
        }

        @Override public void connect(@NonNull String macAddress, String deviceCode) {}
        @Override public void disconnect() {}
        @Override public void close() {}
        @Override public void setConnectionObserver(RecordConnectionObserver observer) {}
        @Override public void setSessionObserver(RecordSessionObserver observer) {}
        @Override public void setVideoSurface(android.view.Surface surface) {}
        @Override public void startRtspPreview(@NonNull String rtspUrl) {}
        @Override public void setVideoCodec(@NonNull RecordVideoCodec codec) {}
        @Override public void setAudioConfig(@NonNull RecordAudioCodec codec, int sampleRateHz, int channelCount) {}
        @Override public void setMuted(boolean muted) {}
        @Override public void sendText(@NonNull String text) {}
        @Override public void previewRtsp(@NonNull String url) {}
        @Override public void startRecording() {}
        @Override public void startRecording(@NonNull String absolutePath) {}
        @Override public void stopRecording() {}
        @Override public boolean isRecording() { return false; }
    }
}
