package com.ggec.iot.data.ai.voice;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiRealtimeInput;
import com.ggec.iot.domain.ai.port.AiRealtimeLink;
import com.ggec.iot.domain.ai.port.AiRealtimeOutput;
import com.ggec.iot.domain.ai.port.AiToolRuntime;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.testing.ai.FakeAudioCapture;
import com.ggec.iot.testing.ai.FakeAudioPlayback;
import com.ggec.iot.testing.ai.FakeAudioRoutePort;
import com.ggec.iot.testing.ai.FakeCredentialStore;
import com.ggec.iot.testing.ai.ManualClock;
import com.ggec.iot.testing.ai.MemorySettingsRepository;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

/**
 * 验证实时会话 Function Calling（含图片注入）闭环与设备私有音频流采集器。
 */
public final class RealtimeToolCallAndDeviceAudioTest {

    private ScheduledExecutorService timer;

    @Before
    public void setUp() {
        timer = Executors.newSingleThreadScheduledExecutor();
    }

    @After
    public void tearDown() {
        timer.shutdownNow();
    }

    @Test
    public void toolCallWithImageSendsImageThenToolOutputThenCreateResponse() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 0x11, 0x22, (byte) 0xFF, (byte) 0xD9};
        AiToolSpec takePhoto = new AiToolSpec("take_photo", "Take latest photo", AiToolSpec.EMPTY_OBJECT_SCHEMA);
        AiToolRuntime runtime = new AiToolRuntime() {
            @NonNull
            @Override
            public List<AiToolSpec> tools() {
                return List.of(takePhoto);
            }

            @Override
            public void execute(@NonNull String name, @NonNull String argumentsJson,
                                @NonNull Consumer<AiToolResult> callback) {
                assertEquals("take_photo", name);
                callback.accept(AiToolResult.okWithImage("{\"ok\":true}", jpeg, "image/jpeg"));
            }
        };

        List<AiRealtimeInput> sent = new ArrayList<>();
        AiRealtimeLink.Config[] openedConfig = new AiRealtimeLink.Config[1];
        AiRealtimeLink.Listener[] listenerRef = new AiRealtimeLink.Listener[1];
        AiRealtimeLink recordingLink = new AiRealtimeLink() {
            @Override
            public void open(@NonNull Config config, @NonNull Listener listener) {
                openedConfig[0] = config;
                listenerRef[0] = listener;
                listener.onOutput(new AiRealtimeOutput.Opened(16_000, 24_000, false));
            }

            @Override
            public void send(@NonNull AiRealtimeInput input) {
                sent.add(input);
            }

            @Override
            public void close() {
            }
        };

        MemorySettingsRepository settings = new MemorySettingsRepository(
                AiFixtures.settings(null, AiFixtures.voice(AiVoiceModel.QWEN, "sk-test")));
        FakeAudioRoutePort routePort = new FakeAudioRoutePort();
        RealtimeVoiceSession session = new RealtimeVoiceSession(
                settings,
                new FakeCredentialStore().withVoiceKey(AiVoiceModel.QWEN, "sk-test"),
                new FakeAudioCapture(16_000),
                routePort,
                new FakeAudioPlayback(),
                recordingLink,
                runtime,
                false,
                new ManualClock(),
                Runnable::run,
                timer,
                VoiceDuplex.HALF_DUPLEX);

        session.start(snapshot -> {});
        assertEquals(1, openedConfig[0].tools().size());
        assertEquals("take_photo", openedConfig[0].tools().get(0).name());
        assertEquals(0, routePort.activates);

        listenerRef[0].onOutput(new AiRealtimeOutput.ToolCall("call_1", "take_photo", "{}"));

        assertEquals(3, sent.size());
        assertTrue(sent.get(0) instanceof AiRealtimeInput.ToolOutput);
        assertEquals("call_1", ((AiRealtimeInput.ToolOutput) sent.get(0)).callId());
        assertTrue(sent.get(1) instanceof AiRealtimeInput.Image);
        assertArrayEquals(jpeg, ((AiRealtimeInput.Image) sent.get(1)).data());
        assertTrue(sent.get(2) instanceof AiRealtimeInput.CreateResponse);

        session.stop();
        assertEquals(0, routePort.releases);
    }

    @Test
    public void deviceStreamAudioCaptureForwardsPcmDisconnectAndUnsubscribesOnStop() {
        DeviceAiPort.PcmConsumer[] activeConsumer = new DeviceAiPort.PcmConsumer[1];
        Consumer<DeviceAiPort.SessionEvent>[] sessionConsumer = new Consumer[1];
        boolean[] unsubscribed = {false};
        boolean[] sessionUnsubscribed = {false};
        DeviceAiPort fakePort = new DeviceAiPort() {
            @NonNull @Override public AiAudioTransportMode audioTransportMode() {
                return AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            }
            @Override public boolean isConnected() { return true; }
            @NonNull @Override public List<AiToolSpec> tools() { return List.of(); }
            @Override public void executeTool(@NonNull String name, @NonNull String argumentsJson,
                                              @NonNull Consumer<AiToolResult> callback) {}
            @NonNull @Override public Subscription subscribeAudioStream(@NonNull PcmConsumer consumer) {
                activeConsumer[0] = consumer;
                return () -> {
                    activeConsumer[0] = null;
                    unsubscribed[0] = true;
                };
            }
            @NonNull @Override public Subscription observeSessionEvents(@NonNull Consumer<SessionEvent> listener) {
                sessionConsumer[0] = listener;
                return () -> {
                    sessionConsumer[0] = null;
                    sessionUnsubscribed[0] = true;
                };
            }
            @Override public void setManualOpenReply(boolean manual) {}
            @Override public void acceptSessionOpen() {}
            @Override public void rejectSessionOpen(int errorCode) {}
            @Override public void endSession() {}
            @Override public void notifyNetworkState(boolean online) {}
        };

        DeviceStreamAudioCapture capture = new DeviceStreamAudioCapture(fakePort);
        List<byte[]> received = new ArrayList<>();
        List<AiFailureKind> failures = new ArrayList<>();
        capture.start(new AiAudioCapture.Listener() {
            @Override public void onPcm(@NonNull byte[] pcm16, int sampleRateHz) {
                assertEquals(16_000, sampleRateHz);
                received.add(pcm16);
            }
            @Override public void onFailure(@NonNull AiFailureKind kind, @NonNull String detail) {
                failures.add(kind);
            }
        });

        byte[] frame = {1, 2, 3, 4};
        activeConsumer[0].onPcm16(frame, 16_000);
        assertEquals(1, received.size());
        assertArrayEquals(frame, received.get(0));

        sessionConsumer[0].accept(new DeviceAiPort.SessionEvent.Disconnected());
        assertEquals(List.of(AiFailureKind.NETWORK), failures);

        capture.stop();
        assertTrue(unsubscribed[0]);
        assertTrue(sessionUnsubscribed[0]);
    }
}
