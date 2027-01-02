package com.yovo.biz_agent.internal.kernel.wakeup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;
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
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public final class ProactiveInterventionComposerTest {

    @Test
    public void composesConciseLocalizedMessageUsingRecalledMemoriesAndEnforcesChannelCap() {
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(
                new ModelDescriptor(
                        new ModelRef("openai", "gpt-4o-mini"),
                        "Fast Utility",
                        "Utility",
                        ModelTransportKind.HTTP_CHAT,
                        ModelTier.FAST,
                        Set.of(ModelCapability.TEXT_STREAM),
                        128_000,
                        4_096,
                        true),
                "https://api.example.com",
                "key",
                "openai_chat",
                null);
        AtomicReference<ModelGatewayPort.ChatRequest> capturedReq = new AtomicReference<>();
        ModelGatewayPort gateway = new StubGateway(
                "“前面的燕麦奶好像已经过保质期了，冲咖啡前记得看一眼日期哦。”",
                null,
                capturedReq);
        MemoryService memory = new StubMemoryService(List.of(
                new MemoryHit(
                        new MemoryFact(
                                "f1", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                                "Coffee Habit", "User drinks oat milk latte every morning.",
                                List.of("coffee"), List.of(), 0.9, 0.8, 1, 100L,
                                null, null, null, MemoryStatus.ACTIVE, 100L, 100L),
                        0.9, "bm25")));

        ProactiveInterventionComposer composer = new ProactiveInterventionComposer(
                new StubRouter(endpoint),
                gateway,
                memory,
                HostPersonaOverride.named("YoBot"),
                () -> 1_000L,
                AgentLogger.SILENT);

        ProactiveDeliveryEvent raw = new ProactiveDeliveryEvent(
                "pro_1",
                ProactiveHelpDomain.SAFETY_ERROR,
                7,
                "expired_milk",
                "User is about to pour expired oat milk.",
                "Remind the user to check the oat milk expiration date.",
                Set.of(ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE, ProactiveDeliveryChannel.VOICE_WHISPER),
                null,
                null,
                1_000L);
        assertEquals("Backward-compatible 10-arg constructor defaults composedMessage to helpIntent",
                raw.helpIntent(), raw.composedMessage());

        ProactiveDeliveryEvent enriched = composer.enrich(raw);
        assertNotNull(capturedReq.get());
        String sentPrompt = capturedReq.get().messages().get(0).plainText();
        assertTrue(sentPrompt.contains("<trigger_context>"));
        assertTrue(sentPrompt.contains("<user_memory>"));
        assertTrue(sentPrompt.contains("oat milk latte"));
        assertTrue(sentPrompt.contains("YoBot"));

        assertFalse(enriched.composedMessage().contains("“"));
        assertTrue(enriched.composedMessage().contains("燕麦奶"));
        assertTrue("Bubble/notification cap must keep message <= 35 chars",
                enriched.composedMessage().length() <= 35);
    }

    @Test
    public void fallsBackToCleanLocalizedTemplatesWhenModelUnavailableOrOutputLeaksInternalTerms() {
        ProactiveDeliveryEvent raw = new ProactiveDeliveryEvent(
                "pro_2",
                ProactiveHelpDomain.ENVIRONMENT_OBJECT,
                6,
                "foreign_menu",
                "User is reading a Japanese menu.",
                "Offer to translate the Japanese menu.",
                Set.of(ProactiveDeliveryChannel.CHAT_TIMELINE_CARD),
                null,
                null,
                2_000L);

        // 1. Model unavailable -> deterministic Chinese fallback (never leaks raw English helpIntent)
        ProactiveInterventionComposer noModelComposer = new ProactiveInterventionComposer(
                new StubRouter(null),
                new StubGateway("", null, new AtomicReference<>()),
                null,
                HostPersonaOverride.NONE,
                () -> 2_000L,
                AgentLogger.SILENT);
        String fallback = noModelComposer.compose(raw);
        assertFalse(fallback.contains("Offer to translate"));
        assertFalse(fallback.toLowerCase().contains("json"));
        assertTrue(fallback.length() <= 35);

        // 2. LLM leaks JSON / internal terms -> sanitized and replaced by safe fallback
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(
                new ModelDescriptor(
                        new ModelRef("openai", "gpt-4o-mini"),
                        "Fast Utility",
                        "Utility",
                        ModelTransportKind.HTTP_CHAT,
                        ModelTier.FAST,
                        Set.of(ModelCapability.TEXT_STREAM),
                        128_000,
                        4_096,
                        true),
                "https://api.example.com",
                "key",
                "openai_chat",
                null);
        ProactiveInterventionComposer leakyComposer = new ProactiveInterventionComposer(
                new StubRouter(endpoint),
                new StubGateway("{\"message\":\"JSON camera frame\"}", null, new AtomicReference<>()),
                null,
                HostPersonaOverride.NONE,
                () -> 2_000L,
                AgentLogger.SILENT);
        String safe = leakyComposer.compose(raw);
        assertEquals(ProactiveInterventionComposer.fallbackMessage(ProactiveHelpDomain.ENVIRONMENT_OBJECT, 6), safe);

        // 3. Error from gateway -> deterministic fallback
        ProactiveInterventionComposer errComposer = new ProactiveInterventionComposer(
                new StubRouter(endpoint),
                new StubGateway("", AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "503"), new AtomicReference<>()),
                null,
                HostPersonaOverride.NONE,
                () -> 2_000L,
                AgentLogger.SILENT);
        String urgentSafety = errComposer.compose(new ProactiveDeliveryEvent(
                "pro_3", ProactiveHelpDomain.SAFETY_ERROR, 9, "hazard",
                "Obstacle ahead", "Warn user about obstacle",
                Set.of(ProactiveDeliveryChannel.VOICE_WHISPER), null, null, 3_000L));
        assertEquals(ProactiveInterventionComposer.fallbackMessage(ProactiveHelpDomain.SAFETY_ERROR, 9), urgentSafety);
    }

    @Test
    public void filtersLowRelevanceMemoriesAndTruncatesAtCleanSentenceBoundary() {
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(
                new ModelDescriptor(
                        new ModelRef("openai", "gpt-4o-mini"),
                        "Fast Utility",
                        "Utility",
                        ModelTransportKind.HTTP_CHAT,
                        ModelTier.FAST,
                        Set.of(ModelCapability.TEXT_STREAM),
                        128_000,
                        4_096,
                        true),
                "https://api.example.com",
                "key",
                "openai_chat",
                null);
        AtomicReference<ModelGatewayPort.ChatRequest> capturedReq = new AtomicReference<>();
        // First sentence fits cleanly within 35 chars; second sentence pushes over 35 chars
        ModelGatewayPort gateway = new StubGateway(
                "头顶空调线路外露，建议联系物业检修。另外提醒您航班CA1832马上登机。",
                null,
                capturedReq);
        MemoryService memory = new StubMemoryService(List.of(
                new MemoryHit(
                        new MemoryFact(
                                "f_flight", MemoryScope.GLOBAL, MemoryCategory.EVENT,
                                "Flight", "User has flight CA1832 at gate B14.",
                                List.of("flight"), List.of(), 0.9, 0.8, 1, 100L,
                                null, null, null, MemoryStatus.ACTIVE, 100L, 100L),
                        0.20, "fallback")));

        ProactiveInterventionComposer composer = new ProactiveInterventionComposer(
                new StubRouter(endpoint),
                gateway,
                memory,
                HostPersonaOverride.named("TestBot"),
                () -> 3_000L,
                AgentLogger.SILENT);

        ProactiveDeliveryEvent raw = new ProactiveDeliveryEvent(
                "pro_4",
                ProactiveHelpDomain.SAFETY_ERROR,
                7,
                "exposed_ac_wiring",
                "Ceiling AC unit has exposed wiring.",
                "Advise checking exposed ceiling AC wiring.",
                Set.of(ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE, ProactiveDeliveryChannel.VOICE_WHISPER),
                null,
                null,
                3_000L);

        ProactiveDeliveryEvent enriched = composer.enrich(raw);
        String sentPrompt = capturedReq.get().messages().get(0).plainText();
        assertFalse("Low-relevance flight memory (0.20) must be filtered out", sentPrompt.contains("CA1832"));
        assertTrue("Prompt must enforce strict grounding rule", sentPrompt.contains("STRICT GROUNDING"));
        assertEquals("Clean sentence boundary cut must preserve first complete sentence without ellipsis",
                "头顶空调线路外露，建议联系物业检修。", enriched.composedMessage());
    }

    private static final class StubRouter implements ModelRoutingPort {
        @Nullable
        private final ResolvedModelEndpoint endpoint;

        StubRouter(@Nullable ResolvedModelEndpoint endpoint) {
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
            return new ModelResolution.NotConfigured(null, "none");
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

    private static final class StubGateway implements ModelGatewayPort {
        private final String response;
        @Nullable
        private final AgentError error;
        private final AtomicReference<ChatRequest> captured;

        StubGateway(String response, @Nullable AgentError error, AtomicReference<ChatRequest> captured) {
            this.response = response;
            this.error = error;
            this.captured = captured;
        }

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            captured.set(request);
            if (error != null) {
                listener.onError(error);
            } else {
                listener.onTextDelta(response);
                listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
            }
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

    private static final class StubMemoryService implements MemoryService {
        private final List<MemoryHit> hits;

        StubMemoryService(List<MemoryHit> hits) {
            this.hits = hits;
        }

        @NonNull
        @Override
        public MemoryBackendMode mode() {
            return MemoryBackendMode.DOCUMENT_VAULT;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void setEnabled(boolean enabled) {
        }

        @NonNull
        @Override
        public String loadRules() {
            return "";
        }

        @Override
        public void saveRules(@NonNull String rulesMarkdown) {
        }

        @NonNull
        @Override
        public List<CoreMemoryBlock> listCoreBlocks() {
            return List.of();
        }

        @Override
        public void updateCoreBlock(@NonNull String key, @NonNull String content, int maxChars) {
        }

        @Override
        public void recordEpisode(@NonNull MemoryEpisode episode) {
        }

        @NonNull
        @Override
        public MemoryFact saveFact(
                @NonNull MemoryScope scope,
                @NonNull MemoryCategory category,
                @NonNull String title,
                @NonNull String content,
                @NonNull List<String> tags,
                @NonNull List<String> links,
                double importance,
                @Nullable String sourceEpisodeId) {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public List<MemoryHit> retrieve(@NonNull MemoryQuery query) {
            return hits;
        }

        @NonNull
        @Override
        public List<MemoryEpisode> recentEpisodes(int limit) {
            return List.of();
        }

        @Override
        public void upsertFact(@NonNull MemoryFact fact) {
        }

        @NonNull
        @Override
        public String exportMarkdownReport() {
            return "";
        }

        @NonNull
        @Override
        public List<MemoryFact> listActiveFacts(@Nullable MemoryScope scope) {
            return List.of();
        }

        @Override
        public void deleteFact(@NonNull String factId) {
        }

        @Override
        public void compact() {
        }

        @Override
        public void clearAll() {
        }
    }
}
