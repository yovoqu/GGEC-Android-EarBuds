package com.yovo.biz_agent.internal.kernel.perception;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.perception.ProactiveCandidate;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.model.wakeup.ProactiveSensitivityLevel;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class ContinuousPerceptionPipelineTest {

    @Test
    public void frameChangeGateFiltersQualityDuplicatesInFlightAndAllowsDeltaOrHeartbeat() {
        FrameChangeGate gate = new FrameChangeGate(64, 1_000L, 60_000L);

        // 1. Rejects empty / tiny payloads and uniform low-quality payloads
        assertEquals(FrameChangeGate.Reason.EMPTY_OR_TOO_SMALL,
                gate.evaluateAndAcquire(new byte[16], 1_000L, 0.22f).reason());
        assertEquals(FrameChangeGate.Reason.LOW_QUALITY_UNIFORM,
                gate.evaluateAndAcquire(new byte[256], 1_000L, 0.22f).reason());

        // 2. First valid frame accepted with deltaScore = 1.0 and acquires in-flight slot
        byte[] frameA = patternBytes(1024, 17);
        FrameChangeGate.Decision d1 = gate.evaluateAndAcquire(frameA, 10_000L, 0.22f);
        assertTrue(d1.accepted());
        assertEquals(1.0f, d1.deltaScore(), 0.001f);
        assertEquals(FrameChangeGate.Reason.FIRST_FRAME, d1.reason());
        assertTrue(gate.isInFlight());

        // 3. maxInFlight = 1 blocks concurrent frame until released
        byte[] frameB = patternBytes(1024, 91);
        FrameChangeGate.Decision dBusy = gate.evaluateAndAcquire(frameB, 15_000L, 0.22f);
        assertFalse(dBusy.accepted());
        assertEquals(FrameChangeGate.Reason.IN_FLIGHT_THROTTLED, dBusy.reason());

        gate.releaseInFlight();
        assertFalse(gate.isInFlight());

        // 4. Min interval throttle (< 1s)
        FrameChangeGate.Decision dFast = gate.evaluateAndAcquire(frameB, 10_500L, 0.22f);
        assertFalse(dFast.accepted());
        assertEquals(FrameChangeGate.Reason.MIN_INTERVAL_THROTTLED, dFast.reason());

        // 5. Identical frame after interval is filtered (0.0 delta)
        FrameChangeGate.Decision dSame = gate.evaluateAndAcquire(frameA.clone(), 15_000L, 0.22f);
        assertFalse(dSame.accepted());
        assertEquals(0.0f, dSame.deltaScore(), 0.001f);
        assertEquals(FrameChangeGate.Reason.BELOW_DELTA_THRESHOLD, dSame.reason());

        // 6. Small localized change (1 block of 32) stays below BALANCED threshold (0.22)
        byte[] slightChange = frameA.clone();
        slightChange[10] = (byte) (slightChange[10] ^ 0x55);
        FrameChangeGate.Decision dSlight = gate.evaluateAndAcquire(slightChange, 20_000L, 0.22f);
        assertFalse(dSlight.accepted());
        assertTrue(dSlight.deltaScore() > 0.0f && dSlight.deltaScore() < 0.22f);
        assertEquals(FrameChangeGate.Reason.BELOW_DELTA_THRESHOLD, dSlight.reason());

        // 7. Static heartbeat fallback triggers after 60s even on identical frame
        FrameChangeGate.Decision dHeartbeat = gate.evaluateAndAcquire(frameA.clone(), 70_000L, 0.22f);
        assertTrue(dHeartbeat.accepted());
        assertEquals(FrameChangeGate.Reason.HEARTBEAT_FALLBACK, dHeartbeat.reason());
        gate.releaseInFlight();

        // 8. Major scene change exceeds threshold immediately
        FrameChangeGate.Decision dMajor = gate.evaluateAndAcquire(frameB, 75_000L, 0.35f);
        assertTrue(dMajor.accepted());
        assertTrue(dMajor.deltaScore() >= 0.35f);
        assertEquals(FrameChangeGate.Reason.SCENE_DELTA, dMajor.reason());
        gate.releaseInFlight();
    }

    @Test
    public void rollingSceneBufferEnforcesTtlMaxCapacityAndPrivacyShield() {
        AtomicLong now = new AtomicLong(1_000_000L);
        RollingSceneBuffer buffer = new RollingSceneBuffer(now::get, 15L * 60_000L, 3);

        assertEquals("", buffer.snapshot().toPromptXml());

        // Privacy-sensitive frame MUST be shielded and never retained
        SceneObservation privateObs = new SceneObservation(
                now.get(), "desk", "entering_password", List.of("laptop"), List.of("123456"),
                "minor", true, "User is typing a password.", ProactiveCandidate.NONE);
        assertFalse(buffer.record(privateObs));
        assertEquals(0, buffer.size());
        assertEquals("", buffer.snapshot().toPromptXml());

        // Non-private observations up to max capacity 3
        for (int i = 1; i <= 4; i++) {
            now.addAndGet(10_000L);
            SceneObservation obs = new SceneObservation(
                    now.get(),
                    "room_" + i,
                    "activity_" + i,
                    List.of("obj_" + i),
                    List.of("SIGN_" + i),
                    "moderate",
                    false,
                    "Scene summary " + i,
                    ProactiveCandidate.NONE);
            assertTrue(buffer.record(obs));
        }

        assertEquals(3, buffer.size());
        RollingSceneSnapshot snap = buffer.snapshot();
        assertEquals("room_2", snap.observations().get(0).environment());
        assertEquals("room_4", snap.latest().environment());
        String xml = snap.toPromptXml();
        assertTrue(xml.startsWith("<rolling_scene_context trust=\"data_only\">"));
        assertTrue(xml.contains("Scene summary 4"));
        assertTrue(xml.contains("SIGN_4"));
        assertTrue(xml.contains("Scene summary 2"));
        assertFalse(xml.contains("Scene summary 1"));
        assertTrue(xml.endsWith("</rolling_scene_context>"));

        // Advance clock past 15-minute TTL -> everything expires cleanly
        now.addAndGet(16L * 60_000L);
        assertEquals(0, buffer.size());
        assertEquals("", buffer.snapshot().toPromptXml());
    }

    @Test
    public void visualObserverPromptParsesValidFencedJsonAndEnforcesPrivacyShield() {
        String userPrompt = VisualObserverPrompt.buildUserPrompt(
                RollingSceneSnapshot.EMPTY, CompanionPreferences.DEFAULT, 0.42f);
        assertTrue(userPrompt.contains("<active_proactive_config>"));
        assertTrue(userPrompt.contains("BALANCED"));
        assertTrue(userPrompt.contains("<previous_scene_context>"));

        String fencedJson = "```json\n"
                + "{\n"
                + "  \"environment\": \"indoor_kitchen\",\n"
                + "  \"user_activity\": \"preparing_coffee\",\n"
                + "  \"key_objects\": [\"espresso_machine\", \"milk_carton\"],\n"
                + "  \"visible_text\": [\"OAT MILK - Best Before 2026-12-30\"],\n"
                + "  \"scene_change\": \"moderate\",\n"
                + "  \"privacy_sensitive\": false,\n"
                + "  \"scene_summary\": \"User is making coffee next to an expired oat milk carton.\",\n"
                + "  \"proactive_candidate\": {\n"
                + "    \"should_consider\": true,\n"
                + "    \"domain\": \"SAFETY_ERROR\",\n"
                + "    \"urgency\": 7,\n"
                + "    \"topic_key\": \"expired_oat_milk\",\n"
                + "    \"reason\": \"Expiration date has passed.\",\n"
                + "    \"suggested_help_intent\": \"Remind the user to check the oat milk expiration date.\"\n"
                + "  }\n"
                + "}\n```";

        SceneObservation parsed = VisualObserverPrompt.parseObservation(fencedJson, 5_000L);
        assertNotNull(parsed);
        assertEquals(5_000L, parsed.observedAtMs());
        assertEquals("indoor_kitchen", parsed.environment());
        assertEquals("preparing_coffee", parsed.userActivity());
        assertEquals(List.of("espresso_machine", "milk_carton"), parsed.keyObjects());
        assertEquals(List.of("OAT MILK - Best Before 2026-12-30"), parsed.visibleText());
        assertEquals("moderate", parsed.sceneChange());
        assertFalse(parsed.privacySensitive());
        assertTrue(parsed.proactiveCandidate().shouldConsider());
        assertEquals(ProactiveHelpDomain.SAFETY_ERROR, parsed.proactiveCandidate().domain());
        assertEquals(7, parsed.proactiveCandidate().urgency());
        assertEquals("expired_oat_milk", parsed.proactiveCandidate().topicKey());

        // Privacy shield: sensitive frame strips visible_text and forces ProactiveCandidate.NONE
        String sensitiveJson = "{\n"
                + "  \"environment\": \"office_desk\",\n"
                + "  \"user_activity\": \"banking_login\",\n"
                + "  \"visible_text\": [\"OTP 982341\"],\n"
                + "  \"scene_change\": \"minor\",\n"
                + "  \"privacy_sensitive\": true,\n"
                + "  \"scene_summary\": \"User is viewing a login screen.\",\n"
                + "  \"proactive_candidate\": {\n"
                + "    \"should_consider\": true,\n"
                + "    \"domain\": \"SAFETY_ERROR\",\n"
                + "    \"urgency\": 9,\n"
                + "    \"topic_key\": \"otp\",\n"
                + "    \"reason\": \"Sensitive\",\n"
                + "    \"suggested_help_intent\": \"Should never trigger\"\n"
                + "  }\n"
                + "}";
        SceneObservation privateParsed = VisualObserverPrompt.parseObservation(sensitiveJson, 6_000L);
        assertNotNull(privateParsed);
        assertTrue(privateParsed.privacySensitive());
        assertTrue(privateParsed.visibleText().isEmpty());
        assertFalse(privateParsed.proactiveCandidate().shouldConsider());
        assertEquals(ProactiveHelpDomain.NONE, privateParsed.proactiveCandidate().domain());

        // Malformed or empty JSON returns null cleanly
        assertNull(VisualObserverPrompt.parseObservation("not json", 7_000L));
        assertNull(VisualObserverPrompt.parseObservation("{}", 7_000L));
    }

    @Test
    public void continuousVisualObserverWiresPipelineAndAsyncVlmHandlesMissingAndAvailableModels() {
        AtomicLong now = new AtomicLong(50_000L);
        FrameChangeGate gate = new FrameChangeGate(64, 500L, 60_000L);
        RollingSceneBuffer buffer = new RollingSceneBuffer(now::get);
        List<SceneObservation> observed = new ArrayList<>();
        List<SceneObservation> episodes = new ArrayList<>();

        // 1. Safe fallback when no vision utility model is configured
        ModelRoutingPort emptyRouter = new StubModelRouter(null);
        ModelGatewayPort unusedGateway = new StubVisionGateway("{}");
        AsyncVlmVisualStrategy noModelStrategy = new AsyncVlmVisualStrategy(
                emptyRouter, unusedGateway, now::get, AgentLogger.SILENT);
        assertEquals(VisualUnderstandingStrategy.Mode.HYBRID_DUAL_TRACK, noModelStrategy.mode());

        ContinuousVisualObserver observer = new ContinuousVisualObserver(
                gate, buffer, noModelStrategy, now::get, AgentLogger.SILENT,
                Runnable::run, () -> true, (obs, frame) -> observed.add(obs), episodes::add);

        PerceivedMediaFrame frame1 = new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 3), now.get(), null, Map.of());
        observer.onFrame(frame1);
        assertFalse("In-flight slot must be released even when no model is available", gate.isInFlight());
        assertTrue(observed.isEmpty());

        // 2. With a vision utility model configured, emits SceneObservation -> buffer + callbacks
        ResolvedModelEndpoint visionEndpoint = new ResolvedModelEndpoint(
                new ModelDescriptor(
                        new ModelRef("openai", "gpt-4o-mini"),
                        "Fast Vision",
                        "Utility vision model",
                        ModelTransportKind.HTTP_CHAT,
                        ModelTier.FAST,
                        Set.of(ModelCapability.TEXT_STREAM, ModelCapability.VISION_IMAGE, ModelCapability.JSON_SCHEMA),
                        128_000,
                        4_096,
                        true),
                "https://api.example.com/v1",
                "test-key",
                "openai_chat",
                null);
        String responseJson = "{\"environment\":\"cafe\",\"user_activity\":\"reading_menu\","
                + "\"key_objects\":[\"menu\"],\"visible_text\":[\"抹茶拿铁\"],"
                + "\"scene_change\":\"major\",\"privacy_sensitive\":false,"
                + "\"scene_summary\":\"User is looking at a cafe menu.\","
                + "\"proactive_candidate\":{\"should_consider\":true,\"domain\":\"ENVIRONMENT_OBJECT\","
                + "\"urgency\":6,\"topic_key\":\"cafe_menu\",\"reason\":\"Foreign menu visible\","
                + "\"suggested_help_intent\":\"Offer to translate the cafe menu.\"}}";
        AsyncVlmVisualStrategy liveStrategy = new AsyncVlmVisualStrategy(
                new StubModelRouter(visionEndpoint),
                new StubVisionGateway(responseJson),
                now::get,
                AgentLogger.SILENT,
                VisualUnderstandingStrategy.Mode.ASYNC_VLM_OBSERVER,
                5_000L);
        observer.setStrategy(liveStrategy);
        now.addAndGet(6_000L);
        PerceivedMediaFrame frame2 = new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 77), now.get(), null, Map.of());
        observer.onFrame(frame2);

        assertFalse(gate.isInFlight());
        assertEquals(1, observed.size());
        assertEquals(1, episodes.size());
        assertEquals(1, buffer.size());
        assertTrue(buffer.snapshot().toPromptXml().contains("User is looking at a cafe menu."));

        // 3. OFF sensitivity throttles short intervals, then runs passive scene caching at >= 15s & delta >= 0.35
        //    into RollingSceneBuffer while skipping proactive observationConsumer completely (zero interruptions)
        AtomicInteger customCalls = new AtomicInteger();
        observer.setStrategy(new VisualUnderstandingStrategy() {
            @NonNull
            @Override
            public Mode mode() {
                return Mode.ASYNC_VLM_OBSERVER;
            }

            @Override
            public void onCandidateFrame(
                    @NonNull PerceivedMediaFrame frame,
                    float deltaScore,
                    @NonNull RollingSceneSnapshot sceneContext,
                    @NonNull CompanionPreferences preferences,
                    @NonNull java.util.function.Consumer<SceneObservation> sink) {
                customCalls.incrementAndGet();
                sink.accept(new SceneObservation(
                        frame.capturedAtMs(), "street", "walking", List.of("sign"), List.of("Exit"),
                        "major", false, "Passive cached street scene.",
                        new ProactiveCandidate(true, ProactiveHelpDomain.ENVIRONMENT_OBJECT, 7,
                                "street_sign", "Sign visible", "Offer translation")));
            }
        });
        observer.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.OFF, true, 23, 7,
                ProactiveHelpDomain.allActive(), CompanionPreferences.DEFAULT.enabledDeliveryChannels()));
        now.addAndGet(6_000L);
        observer.onFrame(new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 123), now.get(), null, Map.of()));
        assertEquals("OFF passive cadence must stay throttled under 15s", 0, customCalls.get());

        now.addAndGet(15_000L);
        observer.onFrame(new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 211), now.get(), null, Map.of()));
        assertEquals("OFF mode must run passive scene caching when >= 15s & major delta", 1, customCalls.get());
        assertEquals("OFF mode must never invoke proactive observationConsumer", 1, observed.size());
        assertEquals("OFF passive caching must still populate RollingSceneBuffer", 2, buffer.size());
        assertTrue(buffer.snapshot().toPromptXml().contains("Passive cached street scene."));
    }

    @Test
    public void frameChangeGateUsesPixelDhashAndLumaMetadataAndObserverRespectsHybridRealtimeCalmCadence() {
        FrameChangeGate gate = new FrameChangeGate(64, 1_000L, 60_000L);
        byte[] dummyJpeg = patternBytes(256, 5);

        // 1. Occluded / pitch-black frame rejected via luma metadata
        FrameChangeGate.Decision occluded = gate.evaluateAndAcquire(
                dummyJpeg,
                Map.of(FrameChangeGate.META_VISUAL_LUMA_MEAN, "9.5",
                        FrameChangeGate.META_VISUAL_LUMA_STD, "3.2",
                        FrameChangeGate.META_VISUAL_DHASH64, "0000000000000000"),
                1_000L, 0.22f, 1_000L, 60_000L);
        assertFalse(occluded.accepted());
        assertEquals(FrameChangeGate.Reason.LOW_QUALITY_UNIFORM, occluded.reason());

        // 2. Pure uniform glare rejected via luma_std < 2.5
        FrameChangeGate.Decision glare = gate.evaluateAndAcquire(
                dummyJpeg,
                Map.of(FrameChangeGate.META_VISUAL_LUMA_MEAN, "245.0",
                        FrameChangeGate.META_VISUAL_LUMA_STD, "1.8",
                        FrameChangeGate.META_VISUAL_DHASH64, "ffffffffffffffff"),
                2_000L, 0.22f, 1_000L, 60_000L);
        assertFalse(glare.accepted());
        assertEquals(FrameChangeGate.Reason.LOW_QUALITY_UNIFORM, glare.reason());

        // 3. Valid contrast frame accepted with dHash 0x0000000000000000
        FrameChangeGate.Decision first = gate.evaluateAndAcquire(
                dummyJpeg,
                Map.of(FrameChangeGate.META_VISUAL_LUMA_MEAN, "120.0",
                        FrameChangeGate.META_VISUAL_LUMA_STD, "32.0",
                        FrameChangeGate.META_VISUAL_DHASH64, "0000000000000000"),
                10_000L, 0.22f, 5_000L, 60_000L);
        assertTrue(first.accepted());
        gate.releaseInFlight();

        // 4. 8 bits differing -> exact delta 8/64 = 0.125 (< 0.22 threshold -> rejected)
        FrameChangeGate.Decision smallDelta = gate.evaluateAndAcquire(
                dummyJpeg,
                Map.of(FrameChangeGate.META_VISUAL_LUMA_MEAN, "122.0",
                        FrameChangeGate.META_VISUAL_LUMA_STD, "31.0",
                        FrameChangeGate.META_VISUAL_DHASH64, "00000000000000ff"),
                16_000L, 0.22f, 5_000L, 60_000L);
        assertFalse(smallDelta.accepted());
        assertEquals(8.0f / 64.0f, smallDelta.deltaScore(), 0.0001f);
        assertEquals(FrameChangeGate.Reason.BELOW_DELTA_THRESHOLD, smallDelta.reason());

        // 5. 16 bits differing -> exact delta 16/64 = 0.25 (>= 0.22 threshold -> accepted even with identical payload bytes!)
        FrameChangeGate.Decision exactDhashDelta = gate.evaluateAndAcquire(
                dummyJpeg,
                Map.of(FrameChangeGate.META_VISUAL_LUMA_MEAN, "125.0",
                        FrameChangeGate.META_VISUAL_LUMA_STD, "34.0",
                        FrameChangeGate.META_VISUAL_DHASH64, "000000000000ffff"),
                17_000L, 0.22f, 5_000L, 60_000L);
        assertTrue(exactDhashDelta.accepted());
        assertEquals(0.25f, exactDhashDelta.deltaScore(), 0.0001f);
        assertEquals(FrameChangeGate.Reason.SCENE_DELTA, exactDhashDelta.reason());
        gate.releaseInFlight();

        // 6. HYBRID_DUAL_TRACK with active realtime VISION_IMAGE uplink raises interval to calm cadence (>= 15s)
        AtomicLong now = new AtomicLong(100_000L);
        AtomicInteger hybridCalls = new AtomicInteger();
        ContinuousVisualObserver hybridObserver = new ContinuousVisualObserver(
                new FrameChangeGate(),
                new RollingSceneBuffer(now::get),
                new VisualUnderstandingStrategy() {
                    @NonNull
                    @Override
                    public Mode mode() {
                        return Mode.HYBRID_DUAL_TRACK;
                    }

                    @Override
                    public void onCandidateFrame(
                            @NonNull PerceivedMediaFrame frame,
                            float deltaScore,
                            @NonNull RollingSceneSnapshot sceneContext,
                            @NonNull CompanionPreferences preferences,
                            @NonNull java.util.function.Consumer<SceneObservation> sink) {
                        hybridCalls.incrementAndGet();
                    }
                },
                now::get,
                AgentLogger.SILENT,
                Runnable::run,
                () -> true,
                () -> true,
                null,
                null);
        hybridObserver.setPreferences(CompanionPreferences.DEFAULT); // BALANCED + HYBRID_DUAL_TRACK -> 8s min interval
        hybridObserver.onFrame(new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 1), now.get(), null, Map.of()));
        assertEquals(1, hybridCalls.get());

        // +6s would pass normal 5s BALANCED cadence, but HYBRID_DUAL_TRACK + active realtime vision throttles to >= 8s
        now.addAndGet(6_000L);
        hybridObserver.onFrame(new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 99), now.get(), null, Map.of()));
        assertEquals(1, hybridCalls.get());

        // +9s from first frame -> calm cadence accepts major scene change
        now.addAndGet(3_000L);
        hybridObserver.onFrame(new PerceivedMediaFrame(
                "cam_1", MediaModality.IMAGE, "image/jpeg", patternBytes(512, 180), now.get(), null, Map.of()));
        assertEquals(2, hybridCalls.get());
    }

    private static byte[] patternBytes(int len, int seed) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) ((i * 31 + seed * 17) & 0xFF);
        }
        return out;
    }

    private static final class StubModelRouter implements ModelRoutingPort {
        @Nullable
        private final ResolvedModelEndpoint endpoint;

        StubModelRouter(@Nullable ResolvedModelEndpoint endpoint) {
            this.endpoint = endpoint;
        }

        @NonNull
        @Override
        public ModelResolution resolve(
                @NonNull String agentId,
                @NonNull ModelRequirement requirement,
                @Nullable ModelRef invocationOverride) {
            return resolveForRole(ModelRole.UTILITY_FAST, requirement);
        }

        @NonNull
        @Override
        public ModelResolution resolveForRole(
                @NonNull ModelRole role,
                @NonNull ModelRequirement requirement) {
            if (endpoint != null) {
                return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }
            return new ModelResolution.MissingCapability(requirement.requiredCapabilities(), "none");
        }

        @NonNull
        @Override
        public ModelResolution resolveForRole(
                @NonNull String agentId,
                @NonNull ModelRole role,
                @NonNull ModelRequirement requirement,
                @Nullable ModelRef invocationOverride) {
            return resolveForRole(role, requirement);
        }

        @NonNull
        @Override
        public List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement requirement) {
            return endpoint != null ? List.of(endpoint) : List.of();
        }

        @NonNull
        @Override
        public List<ResolvedModelEndpoint> resolveCandidates(
                @Nullable String agentId,
                @Nullable ModelRole role,
                @NonNull ModelRequirement requirement,
                @Nullable ModelRef invocationOverride) {
            return resolveCandidates(requirement);
        }

        @NonNull
        @Override
        public List<ModelCandidate> compatibleModelsFor(
                @NonNull String agentId,
                @NonNull ModelRequirement requirement) {
            return List.of();
        }

        @Override
        public void recordSuccess(@NonNull ModelRef ref) {
        }

        @Override
        public void recordFailure(@NonNull ModelRef ref) {
        }

        @Override
        public void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs) {
        }

        @Override
        public void recordRateLimit(@NonNull String endpointKey, long retryAfterMs) {
        }
    }

    private static final class StubVisionGateway implements ModelGatewayPort {
        private final String responseText;

        StubVisionGateway(String responseText) {
            this.responseText = responseText;
        }

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            listener.onTextDelta(responseText);
            listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
            return () -> {
            };
        }

        @NonNull
        @Override
        public RealtimeChannel openRealtime(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull RealtimeOpenRequest request,
                @NonNull RealtimeListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
