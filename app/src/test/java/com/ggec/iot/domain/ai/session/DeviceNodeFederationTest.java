package com.ggec.iot.domain.ai.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;

import org.junit.Test;

import java.util.List;
import java.util.function.Consumer;

public final class DeviceNodeFederationTest {

    @Test
    public void arbitratesConcurrentNodesDeterministicallyAndHandsOffOnDisconnect() {
        StubNode earbuds = new StubNode("ep.earbuds", AgentEndpointPort.EndpointKind.AUDIO_EARBUDS,
                AiAudioTransportMode.SYSTEM_COMMUNICATION, false, false, true,
                List.of(tool("get_battery"), tool("set_anc")));
        StubNode pendant = new StubNode("ep.pendant", AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                AiAudioTransportMode.DEVICE_PRIVATE_STREAM, true, true, true,
                List.of(tool("get_battery"), tool("take_photo")));

        DeviceNodeFederation federation = new DeviceNodeFederation(List.of(earbuds, pendant));

        // 耳机通信音频优先于私有流穿戴设备；视觉优先于支持视觉的吊坠；控制优先支持设备开关的节点。
        assertEquals("ep.earbuds", federation.primaryAudioNode().endpointId());
        assertEquals("ep.pendant", federation.primaryVisionNode().endpointId());
        assertEquals("ep.pendant", federation.primaryControlNode().endpointId());

        // 工具并集去重
        List<String> toolNames = federation.connectedToolUnion().stream().map(AiToolSpec::name).toList();
        assertEquals(3, toolNames.size());
        assertTrue(toolNames.contains("get_battery"));
        assertTrue(toolNames.contains("set_anc"));
        assertTrue(toolNames.contains("take_photo"));

        // 用户显式选择吊坠覆盖默认优先级
        federation.selectUserNode("ep.pendant");
        assertEquals("ep.pendant", federation.primaryAudioNode().endpointId());

        // 吊坠断连后平滑交接回耳机，且清理视觉主节点
        pendant.connected = false;
        DeviceNodeFederation.NodeHandoff handoff = federation.onNodeDisconnected("ep.pendant");
        assertTrue(handoff.audioPrimaryChanged());
        assertEquals("ep.earbuds", handoff.nextPrimaryAudio().endpointId());
        assertNotNull(handoff.previousPrimaryVision());
        assertNull(handoff.nextPrimaryVision());
    }

    private static AiToolSpec tool(String name) {
        return new AiToolSpec(
                name, name, "{}",
                AiToolSpec.Category.ENDPOINT_TELEMETRY,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 3000L, false);
    }

    private static final class StubNode implements AgentEndpointPort {
        final String id;
        final EndpointKind kind;
        final AiAudioTransportMode transport;
        final boolean vision;
        final boolean aiSwitch;
        boolean connected;
        final List<AiToolSpec> tools;

        StubNode(String id, EndpointKind kind, AiAudioTransportMode transport,
                 boolean vision, boolean aiSwitch, boolean connected, List<AiToolSpec> tools) {
            this.id = id;
            this.kind = kind;
            this.transport = transport;
            this.vision = vision;
            this.aiSwitch = aiSwitch;
            this.connected = connected;
            this.tools = tools;
        }

        @NonNull
        @Override
        public String endpointId() {
            return id;
        }

        @NonNull
        @Override
        public EndpointKind kind() {
            return kind;
        }

        @NonNull
        @Override
        public AiAudioTransportMode audioTransportMode() {
            return transport;
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        @Override
        public boolean supportsVision() {
            return vision;
        }

        @Override
        public boolean supportsDeviceAiSwitch() {
            return aiSwitch;
        }

        @NonNull
        @Override
        public List<AiToolSpec> tools() {
            return tools;
        }

        @NonNull
        @Override
        public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
            return () -> {
            };
        }
    }
}
