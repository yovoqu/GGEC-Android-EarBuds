package com.yovo.biz_agent.internal.kernel.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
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

    @Test
    public void allSixRolesDefaultReasonerAndResolveVsCandidatesParity() {
        AtomicLong now = new AtomicLong(50_000L);
        ModelRef primaryChat = new ModelRef("openai", "gpt-4.1");
        ModelRef reasoner = new ModelRef("deepseek", "deepseek-reasoner");
        ModelRef fastUtility = new ModelRef("gemini", "gemini-2.5-flash-lite");
        ModelRef extractor = new ModelRef("anthropic", "claude-sonnet-4-5");
        ModelRef embedder = new ModelRef("openai", "text-embedding-3-small");
        ModelRef reranker = new ModelRef("qwen", "gte-rerank");

        ModelDescriptor primaryDesc = new ModelDescriptor(
                primaryChat, "OpenAI", "gpt-4.1",
                ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING),
                128_000, 4096, true);
        ModelDescriptor reasonerDesc = new ModelDescriptor(
                reasoner, "DeepSeek", "deepseek-reasoner",
                ModelTransportKind.HTTP_CHAT, ModelTier.REASONING,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING, ModelCapability.REASONING),
                128_000, 8192, true);
        ModelDescriptor fastDesc = new ModelDescriptor(
                fastUtility, "Gemini", "gemini-2.5-flash-lite",
                ModelTransportKind.HTTP_CHAT, ModelTier.ULTRA_FAST,
                Set.of(ModelCapability.TEXT_STREAM),
                128_000, 4096, true);
        ModelDescriptor extractorDesc = new ModelDescriptor(
                extractor, "Anthropic", "claude-sonnet-4-5",
                ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.JSON_SCHEMA),
                200_000, 4096, true);
        ModelDescriptor embedDesc = new ModelDescriptor(
                embedder, "OpenAI", "text-embedding-3-small",
                ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.EMBEDDING),
                8192, null, true);
        ModelDescriptor rerankDesc = new ModelDescriptor(
                reranker, "Qwen", "gte-rerank",
                ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.RERANK),
                8192, null, true);

        Map<ModelCapabilitySlot, ModelRef> defaults = new HashMap<>();
        defaults.put(ModelCapabilitySlot.DEFAULT_CHAT, primaryChat);
        defaults.put(ModelCapabilitySlot.DEFAULT_REASONER, reasoner);
        defaults.put(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, fastUtility);
        defaults.put(ModelCapabilitySlot.DEFAULT_EMBEDDING, embedder);

        List<ModelDescriptor> catalog = List.of(
                primaryDesc, reasonerDesc, fastDesc, extractorDesc, embedDesc, rerankDesc);
        ModelPoolPort pool = testPool(catalog, defaults, Map.of());
        ModelRoutingPort router = new ModelRouter(pool, new EndpointCircuitBreaker(now::get, 3, 30_000L));

        // 1. PRIMARY -> DEFAULT_CHAT
        ModelRequirement primaryReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM), Set.of(), ModelTier.BALANCED, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.PRIMARY, primaryReq, primaryChat,
                ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);

        // 2. REASONER -> explicit DEFAULT_REASONER slot (even if requirement.defaultSlot is DEFAULT_CHAT)
        ModelRequirement reasonerReqWithChatSlot = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.REASONING), ModelTier.REASONING, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.REASONER, reasonerReqWithChatSlot, reasoner,
                ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);

        // 3. UTILITY_FAST -> DEFAULT_FAST_UTILITY slot
        ModelRequirement fastReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM), Set.of(), ModelTier.ULTRA_FAST, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.UTILITY_FAST, fastReq, fastUtility,
                ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);

        // 4. EXTRACTION -> skips DEFAULT_CHAT (no JSON_SCHEMA) and picks extractor via L4 in BOTH resolveForRole & resolveCandidates
        ModelRequirement extractionReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.JSON_SCHEMA), ModelTier.FAST, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.EXTRACTION, extractionReq, extractor,
                ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);

        // 5. EMBEDDING -> DEFAULT_EMBEDDING slot
        ModelRequirement embedReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_EMBEDDING, Set.of(ModelCapability.EMBEDDING), Set.of(), ModelTier.FAST, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.EMBEDDING, embedReq, embedder,
                ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);

        // 6. RERANK -> picks reranker in BOTH resolveForRole & resolveCandidates
        ModelRequirement rerankReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.RERANK), Set.of(), ModelTier.FAST, 0);
        assertRoleAndCandidatesAgree(router, ModelRole.RERANK, rerankReq, reranker,
                ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);

        // 7. When DEFAULT_REASONER is unset and DEFAULT_CHAT does NOT match REASONER preference,
        //    BOTH resolveForRole and resolveCandidates skip DEFAULT_CHAT at L3 and pick reasoner at L4!
        defaults.remove(ModelCapabilitySlot.DEFAULT_REASONER);
        assertRoleAndCandidatesAgree(router, ModelRole.REASONER, reasonerReqWithChatSlot, reasoner,
                ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);

        // 8. When DEFAULT_REASONER is unset and DEFAULT_CHAT DOES support REASONING,
        //    BOTH resolveForRole and resolveCandidates fall back to requirement.defaultSlot() at L3!
        defaults.put(ModelCapabilitySlot.DEFAULT_CHAT, reasoner);
        assertRoleAndCandidatesAgree(router, ModelRole.REASONER, reasonerReqWithChatSlot, reasoner,
                ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
    }

    @Test
    public void circuitBreakerIsolates429From5xxAndHalfOpenReTripsOnSingleFailure() {
        AtomicLong now = new AtomicLong(100_000L);
        ModelRef ref = new ModelRef("openai", "gpt-5");
        EndpointCircuitBreaker breaker = new EndpointCircuitBreaker(now::get, 3, 30_000L);

        // 429 rate limits must NEVER increment 5xx failure count or open the 5xx circuit breaker
        breaker.recordRateLimit(ref, 5_000L);
        breaker.recordRateLimit(ref, 10_000L);
        breaker.recordRateLimit(ref, 12_000L);
        assertTrue(breaker.isRateLimited(ref));
        assertFalse(breaker.isOpen(ref));
        assertTrue(breaker.isUnavailable(ref));
        assertEquals(12_000L, breaker.remainingCooldownMs(ref));

        // After 429 cooldown expires, endpoint is healthy and still requires full 3 failures to trip 5xx breaker
        now.addAndGet(12_001L);
        assertFalse(breaker.isRateLimited(ref));
        assertFalse(breaker.isUnavailable(ref));

        breaker.recordFailure(ref);
        breaker.recordFailure(ref);
        assertFalse(breaker.isOpen(ref));
        assertFalse(breaker.isRateLimited(ref));

        // 3rd failure trips circuit to OPEN for 30s
        breaker.recordFailure(ref);
        assertTrue(breaker.isOpen(ref));
        assertFalse(breaker.isRateLimited(ref));
        assertEquals(30_000L, breaker.remainingCooldownMs(ref));

        // Advance past cooldown -> transitions to HALF_OPEN (allows single probe)
        now.addAndGet(30_001L);
        assertFalse(breaker.isOpen(ref));
        assertFalse(breaker.isUnavailable(ref));

        // A SINGLE failure in HALF_OPEN must immediately re-trip to OPEN
        breaker.recordFailure(ref);
        assertTrue(breaker.isOpen(ref));
        assertEquals(30_000L, breaker.remainingCooldownMs(ref));

        // Advance past cooldown again and recordSuccess -> resets consecutive failures to 0
        now.addAndGet(30_001L);
        assertFalse(breaker.isOpen(ref));
        breaker.recordSuccess(ref);
        breaker.recordFailure(ref);
        assertFalse(breaker.isOpen(ref));
    }

    private static void assertRoleAndCandidatesAgree(
            @NonNull ModelRoutingPort router,
            @NonNull ModelRole role,
            @NonNull ModelRequirement req,
            @NonNull ModelRef expectedRef,
            @NonNull ModelResolution.ResolutionSource expectedSource) {
        ModelResolution res = router.resolveForRole(role, req);
        assertTrue("Expected Resolved for role " + role, res instanceof ModelResolution.Resolved);
        ModelResolution.Resolved resolved = (ModelResolution.Resolved) res;
        assertEquals("resolveForRole ref mismatch for " + role, expectedRef, resolved.endpoint().descriptor().ref());
        assertEquals("resolveForRole source mismatch for " + role, expectedSource, resolved.source());

        List<ResolvedModelEndpoint> candidates = router.resolveCandidates(null, role, req, null);
        assertFalse("Expected non-empty candidates for role " + role, candidates.isEmpty());
        assertEquals("resolveCandidates primary disagrees with resolveForRole for " + role,
                expectedRef, candidates.get(0).descriptor().ref());
    }

    @NonNull
    private static ModelPoolPort testPool(
            @NonNull List<ModelDescriptor> models,
            @NonNull Map<ModelCapabilitySlot, ModelRef> defaults,
            @NonNull Map<String, ModelRef> bindings) {
        return new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return models;
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return defaults;
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return bindings;
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                for (ModelDescriptor d : models) {
                    if (d.ref().equals(ref)) {
                        return new ResolvedModelEndpoint(d, "https://example.com", "sk-test-secret",
                                d.ref().providerId() + "|chat_completions", null);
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
                return true;
            }
        };
    }
}
