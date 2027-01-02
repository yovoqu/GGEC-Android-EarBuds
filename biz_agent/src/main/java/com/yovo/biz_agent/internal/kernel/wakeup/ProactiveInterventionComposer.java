package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java proactive intervention message composer turning permitted English {@link ProactiveDeliveryEvent}
 * triggers and recalled personal memories into a calm, concise user-language message via
 * {@link ModelCapabilitySlot#DEFAULT_FAST_UTILITY}, with deterministic localized fallback templates
 * so raw internal English {@code helpIntent} or technical terms are never leaked to end users.
 */
public final class ProactiveInterventionComposer {

    private static final String TAG = "ProactiveInterventionComposer";
    private static final String DEFAULT_ASSISTANT_NAME = "Personal AI Companion";
    private static final String DEFAULT_USER_LANGUAGE = "Simplified Chinese";
    private static final long DEFAULT_TIMEOUT_MS = 8_000L;
    private static final int MAX_MEMORY_HITS = 3;
    private static final double MIN_MEMORY_RELEVANCE_SCORE = 0.45;
    private static final int MAX_COMPACT_CHARS = 35;
    private static final int MAX_VOICE_CHARS = 55;

    public static final ModelRequirement COMPOSER_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
            Set.of(ModelCapability.TEXT_STREAM),
            Set.of(),
            ModelTier.FAST,
            0);

    private final ModelRoutingPort modelRouter;
    private final ModelGatewayPort modelGateway;
    @Nullable
    private final MemoryService memoryService;
    private final HostPersonaOverride hostPersona;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final String userLanguage;
    private final long timeoutMs;

    public ProactiveInterventionComposer(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @Nullable MemoryService memoryService,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(modelRouter, modelGateway, memoryService, hostPersona, clock, logger,
                DEFAULT_USER_LANGUAGE, DEFAULT_TIMEOUT_MS);
    }

    public ProactiveInterventionComposer(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @Nullable MemoryService memoryService,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull String userLanguage,
            long timeoutMs) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.memoryService = memoryService;
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.userLanguage = userLanguage.isBlank() ? DEFAULT_USER_LANGUAGE : userLanguage.trim();
        this.timeoutMs = Math.max(500L, timeoutMs);
    }

    /** Composes a calm user-facing message and returns a new enriched {@link ProactiveDeliveryEvent}. */
    @NonNull
    public ProactiveDeliveryEvent enrich(@NonNull ProactiveDeliveryEvent event) {
        Objects.requireNonNull(event, "event");
        return event.withComposedMessage(compose(event));
    }

    /** Composes a calm user-facing message for the given permitted {@link ProactiveDeliveryEvent}. */
    @NonNull
    public String compose(@NonNull ProactiveDeliveryEvent event) {
        Objects.requireNonNull(event, "event");
        int charCap = resolveCharCap(event.targetChannels());
        ModelResolution resolution = modelRouter.resolveForRole(ModelRole.UTILITY_FAST, COMPOSER_REQUIREMENT);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            return fallbackMessage(event.domain(), event.urgency());
        }
        ResolvedModelEndpoint endpoint = resolved.endpoint();
        String memoryBlock = recallRelevantMemories(event);
        String prompt = buildPrompt(event, memoryBlock);

        long now = clock.nowMs();
        AgentMessage userMsg = new AgentMessage(
                "pro_comp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(prompt)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);
        ModelGatewayPort.ChatRequest request = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock(
                        "proactive_composer.system",
                        PromptZone.ZONE_A_STATIC,
                        true,
                        "Return ONLY the final user-facing proactive companion message text. "
                                + "Do not include quotes, Markdown, JSON, labels, or explanations.")),
                List.of(userMsg),
                List.of(),
                0.3,
                160,
                ModelGatewayPort.ReasoningConfig.DISABLED,
                null,
                null);

        CountDownLatch latch = new CountDownLatch(1);
        StringBuilder output = new StringBuilder(160);
        AtomicReference<AgentError> errorRef = new AtomicReference<>();

        AgentSubscription sub = modelGateway.streamChat(endpoint, request, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                output.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                latch.countDown();
            }

            @Override
            public void onError(@NonNull AgentError error) {
                errorRef.set(error);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                sub.cancel();
                modelRouter.recordFailure(endpoint.descriptor().ref());
                logger.w(TAG, "Proactive composer timed out after " + timeoutMs + "ms; using fallback");
                return fallbackMessage(event.domain(), event.urgency());
            }
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            return fallbackMessage(event.domain(), event.urgency());
        }

        AgentError err = errorRef.get();
        if (err != null) {
            if (err.kind() == AgentError.Kind.RATE_LIMITED) {
                long cooldown = err.retryAfterMs() > 0L ? err.retryAfterMs() : 30_000L;
                modelRouter.recordRateLimit(endpoint.descriptor().ref(), cooldown);
            } else {
                modelRouter.recordFailure(endpoint.descriptor().ref());
            }
            logger.w(TAG, "Proactive composer error: " + err.code() + "; using fallback");
            return fallbackMessage(event.domain(), event.urgency());
        }

        modelRouter.recordSuccess(endpoint.descriptor().ref());
        String sanitized = sanitizeOutput(output.toString(), charCap);
        if (sanitized == null) {
            return fallbackMessage(event.domain(), event.urgency());
        }
        return sanitized;
    }

    @NonNull
    String buildPrompt(@NonNull ProactiveDeliveryEvent event, @NonNull String relevantEnglishMemories) {
        String assistantName = hostPersona.hasDisplayName()
                ? hostPersona.displayName().trim()
                : DEFAULT_ASSISTANT_NAME;
        String deliveryChannel = formatDeliveryChannels(event.targetChannels());
        String memContent = relevantEnglishMemories.isBlank() ? "(none)" : relevantEnglishMemories.trim();
        return "You are " + assistantName + " delivering a permitted proactive companion message to the user.\n"
                + "- Respond in the user's preferred language (" + userLanguage + ", default Simplified Chinese).\n"
                + "- Tone: calm, respectful, helpful, never alarmist (unless urgency >= 9) and never preachy.\n"
                + "- Length: ONE complete, natural sentence that fits cleanly under 35 Chinese characters for "
                + "ambient micro-card / notification or under 55 Chinese characters for Voice Whisper. Never leave a sentence cut off.\n"
                + "- STRICT GROUNDING: Describe ONLY the current scene in <trigger_context>. Mention an item from "
                + "<user_memory> ONLY if it has a direct, obvious causal link to the exact object or hazard visible in "
                + "<trigger_context> (for example, a food allergy matching an ingredient on the visible menu). "
                + "NEVER mix in unrelated past memories (such as unrelated flights, earlier scenes, or separate errands).\n"
                + "- Do not mention \"camera frames\", \"JSON\", \"urgency scores\", or internal system terms.\n\n"
                + "<trigger_context>\n"
                + "Domain: " + event.domain().name() + "\n"
                + "Urgency: " + event.urgency() + "\n"
                + "Channel: " + deliveryChannel + "\n"
                + "Observation: " + event.sceneSummary().trim() + "\n"
                + "Help Intent: " + event.helpIntent().trim() + "\n"
                + "</trigger_context>\n\n"
                + "<user_memory>\n"
                + memContent + "\n"
                + "</user_memory>";
    }

    @NonNull
    public static String fallbackMessage(@NonNull ProactiveHelpDomain domain, int urgency) {
        return switch (domain) {
            case SAFETY_ERROR -> urgency >= 9
                    ? "请注意周围安全，确认一下眼前情况。"
                    : "留意一下眼前细节，避免遗漏或出错。";
            case ENVIRONMENT_OBJECT -> "看到面前有值得留意的内容，需要帮你看看或翻译吗？";
            case LIFE_EFFICIENCY -> "眼前有可顺手处理的事项，需要帮你记一下吗？";
            case EMOTIONAL_COMPANION -> "我一直在这儿陪着你，有需要随时叫我。";
            case NONE -> "有需要帮忙的地方随时告诉我。";
        };
    }

    @NonNull
    private String recallRelevantMemories(@NonNull ProactiveDeliveryEvent event) {
        if (memoryService == null || !memoryService.isEnabled()) {
            return "";
        }
        String queryText = (event.sceneSummary() + " " + event.helpIntent()).trim();
        if (queryText.isEmpty()) {
            return "";
        }
        try {
            MemoryQuery query = new MemoryQuery(
                    queryText,
                    null,
                    Set.of(MemoryScope.GLOBAL),
                    MAX_MEMORY_HITS,
                    true).withLiveEmbeddingPolicy(false, null);
            List<MemoryHit> hits = memoryService.retrieve(query);
            if (hits.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(256);
            for (MemoryHit hit : hits) {
                if (hit.score() < MIN_MEMORY_RELEVANCE_SCORE) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append("- ").append(hit.fact().title()).append(": ").append(hit.fact().content().trim());
            }
            return sb.toString();
        } catch (RuntimeException ex) {
            logger.w(TAG, "Proactive composer memory recall failed: " + ex.getMessage());
            return "";
        }
    }

    @NonNull
    private static String formatDeliveryChannels(@NonNull Set<ProactiveDeliveryChannel> channels) {
        if (channels.isEmpty()) {
            return "AMBIENT_MICRO_BUBBLE";
        }
        List<String> names = new ArrayList<>(channels.size());
        for (ProactiveDeliveryChannel ch : channels) {
            names.add(ch.name());
        }
        names.sort(String::compareTo);
        return String.join(", ", names);
    }

    private static int resolveCharCap(@NonNull Set<ProactiveDeliveryChannel> channels) {
        boolean hasCompactChannel = channels.contains(ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE)
                || channels.contains(ProactiveDeliveryChannel.SYSTEM_NOTIFICATION);
        return hasCompactChannel ? MAX_COMPACT_CHARS : MAX_VOICE_CHARS;
    }

    @Nullable
    static String sanitizeOutput(@Nullable String raw, int maxChars) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline >= 0) {
                cleaned = cleaned.substring(firstNewline + 1);
            }
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3);
            }
            cleaned = cleaned.trim();
        }
        cleaned = cleaned.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        while (cleaned.length() >= 2
                && ((cleaned.startsWith("\"") && cleaned.endsWith("\""))
                || (cleaned.startsWith("「") && cleaned.endsWith("」"))
                || (cleaned.startsWith("“") && cleaned.endsWith("”")))) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        if (lower.startsWith("{")
                || lower.contains("json")
                || lower.contains("<trigger_context>")
                || lower.contains("urgency_score")
                || lower.contains("camera frame")) {
            return null;
        }
        if (cleaned.length() > maxChars) {
            int sentenceCut = findCleanSentenceCut(cleaned, maxChars);
            if (sentenceCut > 0) {
                cleaned = cleaned.substring(0, sentenceCut).trim();
            } else {
                int cut = Math.max(1, maxChars - 1);
                cleaned = cleaned.substring(0, cut).trim() + "…";
            }
        }
        return cleaned;
    }

    private static int findCleanSentenceCut(@NonNull String text, int maxChars) {
        int minAcceptable = Math.max(8, maxChars / 2);
        int limit = Math.min(maxChars, text.length());
        for (int i = limit - 1; i >= minAcceptable; i--) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '.' || c == '!' || c == '?') {
                return i + 1;
            }
        }
        return -1;
    }
}
