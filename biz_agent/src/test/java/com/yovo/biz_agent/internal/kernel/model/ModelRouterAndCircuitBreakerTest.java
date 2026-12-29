package com.yovo.biz_agent.internal.kernel.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class ModelRouterAndCircuitBreakerTest {

    @Test
    public void fourLevelResolutionAndCircuitBreakerFallbackWorkDeterministically() {
        AtomicLong now = new AtomicLong(10_000L);
        ModelRef gptRealtime = new ModelRef("openai_rt", "gpt-live-1.1");
        ModelRef qwenRealtime = new ModelRef("qwen_rt", "qwen3.8-omni-flash-realtime");
        ModelRef chatOnly = new ModelRef("deepseek", "deepseek-chat");

        ModelDescriptor gptDesc = new ModelDescriptor(
                gptRealtime, "ChatGPT", "gpt-live-1.1",
                ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING, ModelCapability.SEMANTIC_VAD,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                null, null, true);
        ModelDescriptor qwenDesc = new ModelDescriptor(
                qwenRealtime, "Qwen", "qwen3.8-omni-flash-realtime",
                ModelTransportKind.WEBSOCKET_REALTIME, ModelTier.REALTIME_OMNI,
                Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE),
                null, null, true);
        ModelDescriptor chatDesc = new ModelDescriptor(
                chatOnly, "DeepSeek", "deepseek-chat",
                ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.REASONING),
                128_000, 4096, true);

        Map<String, ModelRef> bindings = new HashMap<>();
        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(gptDesc, qwenDesc, chatDesc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(
                        ModelCapabilitySlot.DEFAULT_REALTIME, gptRealtime,
                        ModelCapabilitySlot.DEFAULT_CHAT, chatOnly);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.copyOf(bindings);
            }

            @Override
            public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef ref) {
                if (ref == null) {
                    bindings.remove(agentId);
                } else {
                    bindings.put(agentId, ref);
                }
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                for (ModelDescriptor d : listModels()) {
                    if (d.ref().equals(ref)) {
                        return new ResolvedModelEndpoint(d, "https://example.com", "sk-test-secret", "openai|OPENAI_CHAT", null);
                    }
                }
                return null;
            }

            @Nullable
            @Override
            public String userCustomInstructions() {
                return null;
            }

            @Override
            public boolean isMemoryEnabled() {
                return false;
            }
        };

        EndpointCircuitBreaker breaker = new EndpointCircuitBreaker(now::get, 2, 30_000L);
        ModelRouter router = new ModelRouter(pool, breaker);
        ModelRequirement rtReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.SEMANTIC_VAD),
                ModelTier.REALTIME_OMNI,
                0);

        // L3: Global Default
        ModelResolution r3 = router.resolve("agent.companion.proactive", rtReq, null);
        assertTrue(r3 instanceof ModelResolution.Resolved);
        assertEquals(gptRealtime, ((ModelResolution.Resolved) r3).endpoint().descriptor().ref());
        assertEquals(ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT, ((ModelResolution.Resolved) r3).source());

        // L2: Per-Agent Binding overrides Global Default
        bindings.put("agent.voice.dialog", qwenRealtime);
        ModelResolution r2 = router.resolve("agent.voice.dialog", rtReq, null);
        assertEquals(qwenRealtime, ((ModelResolution.Resolved) r2).endpoint().descriptor().ref());
        assertEquals(ModelResolution.ResolutionSource.L2_PER_AGENT_BINDING, ((ModelResolution.Resolved) r2).source());

        // L1: Per-Invocation Override overrides L2
        ModelResolution r1 = router.resolve("agent.voice.dialog", rtReq, gptRealtime);
        assertEquals(gptRealtime, ((ModelResolution.Resolved) r1).endpoint().descriptor().ref());
        assertEquals(ModelResolution.ResolutionSource.L1_INVOCATION_OVERRIDE, ((ModelResolution.Resolved) r1).source());

        // L4: Circuit breaker trips on gptRealtime -> auto-fallback to qwenRealtime
        router.recordFailure(gptRealtime);
        router.recordFailure(gptRealtime);
        assertTrue(breaker.isOpen(gptRealtime));
        ModelResolution r4 = router.resolve("agent.companion.proactive", rtReq, null);
        assertEquals(qwenRealtime, ((ModelResolution.Resolved) r4).endpoint().descriptor().ref());
        assertEquals(ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK, ((ModelResolution.Resolved) r4).source());

        // After cooldown -> HALF_OPEN allows gptRealtime again
        now.addAndGet(31_000L);
        assertFalse(breaker.isOpen(gptRealtime));
        ModelResolution recovered = router.resolve("agent.companion.proactive", rtReq, null);
        assertEquals(gptRealtime, ((ModelResolution.Resolved) recovered).endpoint().descriptor().ref());

        // compatibleModelsFor filters out chat-only model and ranks gpt higher due to preferred capabilities
        List<ModelCandidate> candidates = router.compatibleModelsFor("agent.companion.proactive", rtReq);
        assertEquals(2, candidates.size());
        assertEquals(gptRealtime, candidates.get(0).descriptor().ref());
        assertTrue(candidates.get(0).activeForAgent());

        // When ALL compatible endpoints are in cooldown, resolveCandidates falls back to the single shortest-cooldown endpoint
        router.recordRateLimit(gptRealtime, 1_500L);
        router.recordRateLimit(qwenRealtime, 8_000L);
        List<ResolvedModelEndpoint> fallbackCandidates = router.resolveCandidates(rtReq);
        assertEquals(1, fallbackCandidates.size());
        assertEquals(gptRealtime, fallbackCandidates.get(0).descriptor().ref());
    }
}
