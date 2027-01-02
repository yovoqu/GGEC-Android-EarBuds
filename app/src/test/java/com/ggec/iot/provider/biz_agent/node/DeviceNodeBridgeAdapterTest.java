package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolError;
import com.ggec.iot.domain.ai.model.AiToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.EndpointContracts;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class DeviceNodeBridgeAdapterTest {

    @Test
    public void publishesOnlineAndOfflineTopologyAndUpdatesSkillBeforeRegisterTools() {
        FakeExtensionApi extensions = new FakeExtensionApi();

        AiToolSpec photoSpec = new AiToolSpec(
                "pendant_take_photo",
                "Take a photo with pendant camera",
                AiToolSpec.EMPTY_OBJECT_SCHEMA,
                AiToolSpec.Category.MEDIA_PERCEPTION,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 12_000L, true,
                "拍摄照片",
                "{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}}}",
                false);
        DomainDeviceSkill pendantSkill = fakeSkill(
                "skill.pendant", "wearable", "AI 吊坠", "pendant-1",
                "Wearable camera & audio companion",
                "- AI 吊坠: pendant_take_photo (use when user asks to see surroundings)",
                "hash-pendant-1",
                List.of(photoSpec),
                (op, args, cb) -> cb.accept(AiToolResult.ok("{}")));

        AiToolSpec hsBatterySpec = new AiToolSpec(
                "hs_get_battery",
                "Read earbuds battery",
                AiToolSpec.EMPTY_OBJECT_SCHEMA,
                AiToolSpec.Category.ENDPOINT_TELEMETRY,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 6_000L, false,
                "查询耳机电量",
                "{\"type\":\"object\"}",
                true);
        DomainDeviceSkill headsetSkill = fakeSkill(
                "skill.headset", "earbuds", "AI 耳机", "hs02",
                "Smart Bluetooth earbuds",
                "- AI 耳机: hs_get_battery",
                "hash-hs-1",
                List.of(hsBatterySpec),
                (op, args, cb) -> cb.accept(AiToolResult.ok("{}")));

        StubEndpoint pendant = new StubEndpoint(
                "endpoint.pendant", AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                true, false, pendantSkill);
        StubEndpoint headset = new StubEndpoint(
                "endpoint.headset", AgentEndpointPort.EndpointKind.AUDIO_EARBUDS,
                false, false, headsetSkill);

        DeviceNodeBridgeAdapter bridge = new DeviceNodeBridgeAdapter(extensions, List.of(pendant, headset));

        // 初始均离线：拓扑资源必须显式列出两台已知离线设备与防幻觉指令
        String initialTopology = extensions.readSkillsResource();
        assertTrue(initialTopology.contains("None currently connected"));
        assertTrue(initialTopology.contains("AI 吊坠"));
        assertTrue(initialTopology.contains("AI 耳机"));
        assertTrue(initialTopology.contains("Currently DISCONNECTED"));

        // 校验竞态修复：在 registerTools 回调瞬间读取 resource://endpoint/skills 与已注册技能，必须已是最新在线态
        AtomicReference<String> topologyDuringRegisterTools = new AtomicReference<>();
        AtomicReference<Boolean> skillAlreadyRegisteredDuringRegisterTools = new AtomicReference<>(false);
        extensions.onRegisterToolsCallback = ownerId -> {
            topologyDuringRegisterTools.set(extensions.readSkillsResource());
            skillAlreadyRegisteredDuringRegisterTools.set(extensions.registeredSkillsByOwner.containsKey(ownerId));
        };

        pendant.connected = true;
        bridge.syncEndpoint(pendant);

        assertTrue("registerSkill(ownerId, ...) 必须早于 registerTools 调用",
                Boolean.TRUE.equals(skillAlreadyRegisteredDuringRegisterTools.get()));
        String during = topologyDuringRegisterTools.get();
        assertNotNull(during);
        assertTrue("在线设备工具名已规范化对齐", during.contains("ep__endpoint.pendant__pendant_take_photo"));
        assertTrue("未连接的耳机仍显式列为离线不可用", during.contains("AI 耳机"));
        assertTrue(during.contains("Currently DISCONNECTED"));

        // 吊坠断连后立即回到离线清单，同时注销工具与技能
        pendant.connected = false;
        bridge.clearEndpoint(pendant.endpointId());
        assertFalse(extensions.registeredToolsByOwner.containsKey(pendant.endpointId()));
        assertFalse(extensions.registeredSkillsByOwner.containsKey(pendant.endpointId()));
        String afterDisconnect = extensions.readSkillsResource();
        assertTrue(afterDisconnect.contains("None currently connected"));
        assertTrue(afterDisconnect.contains("AI 吊坠"));
        assertTrue(afterDisconnect.contains("Currently DISCONNECTED"));
    }

    @Test
    public void propagatesFullToolSpecFullQualityMediaGuidanceAndStructuredErrors() {
        FakeExtensionApi extensions = new FakeExtensionApi();
        byte[] rawHighResJpeg = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};

        AiToolSpec photoSpec = new AiToolSpec(
                "pendant_take_photo",
                "Capture a photo",
                AiToolSpec.EMPTY_OBJECT_SCHEMA,
                AiToolSpec.Category.MEDIA_PERCEPTION,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 15_000L, true,
                "拍摄照片",
                "{\"type\":\"object\",\"properties\":{\"captured\":{\"type\":\"boolean\"}}}",
                false);

        AtomicReference<AiToolResult> nextResult = new AtomicReference<>(
                AiToolResult.okWithAttachments(
                        "{\"captured\":true}",
                        List.of(new AiToolMediaAttachment("image/jpeg", rawHighResJpeg, 999L, true, "desk")),
                        "Describe only what is clearly visible in the photo.",
                        "已拍摄照片"));

        DomainDeviceSkill skill = fakeSkill(
                "skill.pendant", "wearable", "AI 吊坠", "p1", "Camera wearable",
                "- AI 吊坠: pendant_take_photo", "hash-1",
                List.of(photoSpec),
                (op, args, cb) -> cb.accept(nextResult.get()));
        StubEndpoint endpoint = new StubEndpoint(
                "endpoint.pendant", AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                true, true, skill);

        DeviceNodeBridgeAdapter bridge = new DeviceNodeBridgeAdapter(extensions, List.of(endpoint));
        bridge.syncEndpoint(endpoint);

        List<ToolExecutor> executors = extensions.registeredToolsByOwner.get(endpoint.endpointId());
        assertNotNull(executors);
        assertEquals(1, executors.size());

        ToolExecutor executor = executors.get(0);
        ToolSpec sdkSpec = executor.spec();
        assertEquals("拍摄照片", sdkSpec.displayName());
        assertEquals("{\"type\":\"object\",\"properties\":{\"captured\":{\"type\":\"boolean\"}}}",
                sdkSpec.outputSchemaJson());
        assertFalse(sdkSpec.retryableOnTransient());

        ToolInvocationContext ctx = new ToolInvocationContext("tr1", "s1", "agent.test", "call1", null);
        AtomicReference<ToolOutcome> capturedOutcome = new AtomicReference<>();
        executor.execute(ctx, "{}", capturedOutcome::set);

        assertTrue(capturedOutcome.get() instanceof ToolOutcome.Respond);
        ToolOutcome.Respond respond = (ToolOutcome.Respond) capturedOutcome.get();
        assertEquals("{\"captured\":true}", respond.resultJson());
        assertEquals("Describe only what is clearly visible in the photo.", respond.modelGuidance());
        assertEquals("已拍摄照片", respond.displaySummary());
        assertEquals(1, respond.attachments().size());
        ContentPart.Image img = (ContentPart.Image) respond.attachments().get(0);
        assertArrayEquals("桥接层不得预先有损压缩原始图像", rawHighResJpeg, img.data());
        assertEquals(999L, img.capturedAtMs());

        // 结构化前置条件错误不得触发熔断器
        nextResult.set(AiToolResult.error(new AiToolError(
                "CAMERA_COVERED",
                AiToolError.Category.PRECONDITION,
                false,
                "Camera shutter is closed",
                "Ask the user to open the camera cover.")));
        executor.execute(ctx, "{}", capturedOutcome::set);
        ToolOutcome.Failure precondFailure = (ToolOutcome.Failure) capturedOutcome.get();
        assertEquals(ToolError.Category.PRECONDITION, precondFailure.error().category());
        assertFalse(precondFailure.retryable());
        assertFalse(precondFailure.tripsCircuitBreaker());
        assertEquals("Ask the user to open the camera cover.", precondFailure.recoveryGuidance());

        // 瞬态故障应触发熔断计次并保留可重试标记
        nextResult.set(AiToolResult.error(new AiToolError(
                "TIMEOUT",
                AiToolError.Category.TRANSIENT,
                true,
                "BLE read timed out",
                "Retry once.")));
        executor.execute(ctx, "{}", capturedOutcome::set);
        ToolOutcome.Failure transientFailure = (ToolOutcome.Failure) capturedOutcome.get();
        assertEquals(ToolError.Category.TRANSIENT, transientFailure.error().category());
        assertTrue(transientFailure.retryable());
        assertTrue(transientFailure.tripsCircuitBreaker());
    }

    @Test
    public void connectedZeroToolFallbackEndpointIsNotMisclassifiedAsDisconnected() {
        FakeExtensionApi extensions = new FakeExtensionApi();
        StubEndpoint zeroToolConnected = new StubEndpoint(
                "endpoint.basic_earbuds",
                AgentEndpointPort.EndpointKind.AUDIO_EARBUDS,
                false,
                true,
                null);
        StubEndpoint disconnectedWearable = new StubEndpoint(
                "endpoint.offline_wearable",
                AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                true,
                false,
                null);

        DeviceNodeBridgeAdapter bridge = new DeviceNodeBridgeAdapter(
                extensions, List.of(zeroToolConnected, disconnectedWearable));
        bridge.syncEndpoint(zeroToolConnected);

        String topology = extensions.readSkillsResource();
        assertTrue("Offline wearable should still appear under disconnected section",
                topology.contains("Known Disconnected / Offline Hardware Endpoints"));
        assertTrue(topology.contains("endpoint.offline_wearable"));
        assertFalse("Connected zero-tool endpoint must NOT be misclassified as disconnected",
                topology.contains("endpoint.basic_earbuds"));

        // Once disconnected and cleared, it should appear under known disconnected endpoints
        zeroToolConnected.connected = false;
        bridge.clearEndpoint(zeroToolConnected.endpointId());
        String afterDisconnect = extensions.readSkillsResource();
        assertTrue(afterDisconnect.contains("Known Disconnected / Offline Hardware Endpoints"));
        assertTrue(afterDisconnect.contains("endpoint.basic_earbuds"));
    }

    @Test
    public void registersAcquiredCameraMediaInSessionImageRefRegistry() {
        FakeExtensionApi extensions = new FakeExtensionApi();
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        byte[] frame1 = new byte[]{11, 22, 33};
        byte[] frame2 = new byte[]{44, 55, 66, 77};

        AiToolSpec cameraSpec = new AiToolSpec(
                "get_camera_image",
                "Acquire a live camera frame",
                AiToolSpec.EMPTY_OBJECT_SCHEMA,
                AiToolSpec.Category.MEDIA_PERCEPTION,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 12_000L, true,
                "获取摄像头画面",
                "{\"type\":\"object\"}",
                false);

        AtomicReference<AiToolResult> nextResult = new AtomicReference<>(
                AiToolResult.okWithAttachments(
                        "{\"image_ref_id\":\"img_cam_01\",\"saved_to_album\":false}",
                        List.of(new AiToolMediaAttachment("image/jpeg", frame1, 1234L, false, null)),
                        "Describe only what is visible.",
                        "已获取当前画面"));

        DomainDeviceSkill skill = fakeSkill(
                "skill.pendant", "wearable", "AI 吊坠", "cg01", "Camera wearable",
                "- AI 吊坠: get_camera_image", "hash-cam-1",
                List.of(cameraSpec),
                (op, args, cb) -> cb.accept(nextResult.get()));
        StubEndpoint endpoint = new StubEndpoint(
                "endpoint.pendant", AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                true, true, skill);

        DeviceNodeBridgeAdapter bridge = new DeviceNodeBridgeAdapter(extensions, List.of(endpoint), registry);
        bridge.syncEndpoint(endpoint);

        ToolExecutor executor = extensions.registeredToolsByOwner.get(endpoint.endpointId()).get(0);
        ToolInvocationContext ctx = new ToolInvocationContext("tr2", "s2", "agent.test", "call2", null);

        executor.execute(ctx, "{}", outcome -> {
        });
        SessionImageRefRegistry.Entry first = registry.get("s2", "img_cam_01");
        assertNotNull(first);
        assertArrayEquals(frame1, first.bytes());
        assertEquals(1234L, first.capturedAtMs());
        assertNull("Image must stay isolated to session s2", registry.get("s_other", "img_cam_01"));

        // When outputJson lacks image_ref_id, bridge generates a fallback ID and updates latest(sessionId)
        nextResult.set(AiToolResult.okWithAttachments(
                "{\"ok\":true}",
                List.of(new AiToolMediaAttachment("image/jpeg", frame2, 5678L, false, null)),
                null,
                null));
        executor.execute(ctx, "{}", outcome -> {
        });
        SessionImageRefRegistry.Entry latest = registry.latest("s2");
        assertNotNull(latest);
        assertTrue(latest.imageRefId().startsWith("img_turn_"));
        assertArrayEquals(frame2, latest.bytes());
        assertNull(registry.latest("s_other"));
    }

    @Test
    public void prefersStructuredMediaRefIdAndSkipsNonImageAttachments() {
        FakeExtensionApi extensions = new FakeExtensionApi();
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        byte[] imageBytes = new byte[]{10, 20, 30};
        byte[] audioBytes = new byte[]{99, 98, 97};

        AiToolSpec cameraSpec = new AiToolSpec(
                "get_camera_image",
                "Acquire a live camera frame",
                AiToolSpec.EMPTY_OBJECT_SCHEMA,
                AiToolSpec.Category.MEDIA_PERCEPTION,
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                AiToolSpec.RiskTier.READ_ONLY,
                true, false, false, 12_000L, true,
                "获取摄像头画面",
                "{\"type\":\"object\"}",
                false);

        AiToolResult result = AiToolResult.okWithAttachments(
                "{\"image_ref_id\":\"legacy_json_id\"}",
                List.of(
                        new AiToolMediaAttachment("audio/wav", audioBytes, 1000L, false, "clip", "aud_01"),
                        new AiToolMediaAttachment("image/jpeg", imageBytes, 2000L, false, "frame", "structured_ref_99")),
                null,
                null);

        DomainDeviceSkill skill = fakeSkill(
                "skill.pendant", "wearable", "AI 吊坠", "cg01", "Camera wearable",
                "- AI 吊坠: get_camera_image", "hash-cam-structured",
                List.of(cameraSpec),
                (op, args, cb) -> cb.accept(result));
        StubEndpoint endpoint = new StubEndpoint(
                "endpoint.pendant", AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE,
                true, true, skill);

        DeviceNodeBridgeAdapter bridge = new DeviceNodeBridgeAdapter(extensions, List.of(endpoint), registry);
        bridge.syncEndpoint(endpoint);

        ToolExecutor executor = extensions.registeredToolsByOwner.get(endpoint.endpointId()).get(0);
        ToolInvocationContext ctx = new ToolInvocationContext("tr3", "s3", "agent", "call3", null);
        AtomicReference<ToolOutcome> outcomeRef = new AtomicReference<>();
        executor.execute(ctx, "{}", outcomeRef::set);

        ToolOutcome.Respond respond = (ToolOutcome.Respond) outcomeRef.get();
        assertEquals("Only image/* attachment may be wrapped as ContentPart.Image", 1, respond.attachments().size());
        assertArrayEquals(imageBytes, ((ContentPart.Image) respond.attachments().get(0)).data());
        assertNotNull("Structured mediaRefId must take precedence over JSON fallback",
                registry.get("s3", "structured_ref_99"));
        assertNull(registry.get("s3", "legacy_json_id"));
        assertNull("Non-image attachment must not be registered in SessionImageRefRegistry",
                registry.get("s3", "aud_01"));
    }

    @FunctionalInterface
    private interface SkillHandler {
        void handle(String op, String args, Consumer<AiToolResult> cb);
    }

    private static DomainDeviceSkill fakeSkill(
            String skillId,
            String category,
            String displayName,
            String modelId,
            String summary,
            String compactSummary,
            String hash,
            List<AiToolSpec> ops,
            SkillHandler handler) {
        DomainDeviceSkill.Snapshot snapshot = new DomainDeviceSkill.Snapshot(
                skillId, category, displayName, modelId, summary,
                "# " + displayName + "\n" + compactSummary,
                compactSummary, hash, ops);
        return new DomainDeviceSkill() {
            @NonNull
            @Override
            public Snapshot describe() {
                return snapshot;
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public void execute(
                    @NonNull String operationName,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<AiToolResult> callback) {
                handler.handle(operationName, argumentsJson, callback);
            }
        };
    }

    private static final class StubEndpoint implements AgentEndpointPort {
        final String id;
        final EndpointKind kind;
        final boolean vision;
        boolean connected;
        final DomainDeviceSkill skill;

        StubEndpoint(String id, EndpointKind kind, boolean vision, boolean connected, DomainDeviceSkill skill) {
            this.id = id;
            this.kind = kind;
            this.vision = vision;
            this.connected = connected;
            this.skill = skill;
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
            return AiAudioTransportMode.SYSTEM_COMMUNICATION;
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        @Override
        public boolean supportsVision() {
            return vision;
        }

        @Nullable
        @Override
        public DomainDeviceSkill deviceSkill() {
            return skill;
        }

        @NonNull
        @Override
        public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
            return () -> {
            };
        }
    }

    private static final class FakeExtensionApi implements ExtensionApi {
        final Map<String, List<ToolExecutor>> registeredToolsByOwner = new LinkedHashMap<>();
        final Map<String, SkillDescriptor> registeredSkillsByOwner = new LinkedHashMap<>();
        final List<ResourceProvider> resources = new ArrayList<>();
        Consumer<String> onRegisterToolsCallback;

        @NonNull
        @Override
        public AgentSubscription registerTool(@NonNull ToolExecutor tool) {
            return () -> {
            };
        }

        @NonNull
        @Override
        public AgentSubscription registerTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
            registeredToolsByOwner.put(ownerId, List.copyOf(tools));
            if (onRegisterToolsCallback != null) {
                onRegisterToolsCallback.accept(ownerId);
            }
            return () -> registeredToolsByOwner.remove(ownerId);
        }

        @Override
        public void unregisterToolsByOwner(@NonNull String ownerId) {
            registeredToolsByOwner.remove(ownerId);
        }

        @NonNull
        @Override
        public String canonicalToolName(@NonNull String ownerId, @NonNull String originalToolName) {
            return "ep__" + ownerId + "__" + originalToolName;
        }

        @NonNull
        @Override
        public AgentSubscription registerResource(@NonNull ResourceProvider resource) {
            resources.add(resource);
            return () -> resources.remove(resource);
        }

        @NonNull
        @Override
        public AgentSubscription registerSkill(@NonNull SkillDescriptor skill, @NonNull String bodyMarkdown) {
            return () -> {
            };
        }

        @NonNull
        @Override
        public AgentSubscription registerSkill(
                @NonNull String ownerId,
                @NonNull SkillDescriptor skill,
                @NonNull String bodyMarkdown) {
            registeredSkillsByOwner.put(ownerId, skill);
            return () -> registeredSkillsByOwner.remove(ownerId);
        }

        @Override
        public void unregisterSkillsByOwner(@NonNull String ownerId) {
            registeredSkillsByOwner.remove(ownerId);
        }

        @NonNull
        @Override
        public AgentSubscription registerGuardrail(@NonNull Guardrail guardrail) {
            return () -> {
            };
        }

        @NonNull
        String readSkillsResource() {
            AtomicReference<String> text = new AtomicReference<>("");
            for (ResourceProvider provider : resources) {
                provider.read(EndpointContracts.SKILLS_RESOURCE_URI, new ResourceProvider.ResourceCallback() {
                    @Override
                    public void onResult(@NonNull List<ContentPart> content) {
                        for (ContentPart part : content) {
                            if (part instanceof ContentPart.Text t) {
                                text.set(t.text());
                            }
                        }
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        throw new AssertionError("Unexpected resource error: " + message);
                    }
                });
            }
            return text.get();
        }
    }
}
