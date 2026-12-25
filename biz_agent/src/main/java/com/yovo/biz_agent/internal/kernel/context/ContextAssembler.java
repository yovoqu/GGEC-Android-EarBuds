package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.SkillDescriptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Token 预算感知的四层上下文装配器（Context Engineering）：
 * 统一装配 Procedural + Core Memory + MCP Resources + Retrieved Memory + Working Turns。
 */
public final class ContextAssembler {

    private static final int REALTIME_TOTAL_BUDGET_TOKENS = 4_000;
    private static final int DEFAULT_CHAT_BUDGET_TOKENS = 16_000;
    private static final long RESOURCE_READ_TIMEOUT_MS = 250L;

    public record AssembledContext(
            @NonNull String systemPrompt,
            @NonNull List<AgentMessage> trimmedWorkingTurns,
            int estimatedTokens) {
    }

    private final MemoryService memoryService;
    private final ResourceRegistry resourceRegistry;
    private final SkillRegistry skillRegistry;
    private final HostPersonaOverride hostPersona;

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry) {
        this(memoryService, resourceRegistry, skillRegistry, HostPersonaOverride.NONE);
    }

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry,
            @NonNull HostPersonaOverride hostPersona) {
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.skillRegistry = Objects.requireNonNull(skillRegistry, "skillRegistry");
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
    }

    @NonNull
    public AssembledContext assemble(
            @NonNull AgentSpec spec,
            @NonNull Set<ModelCapability> activeModelCapabilities,
            @Nullable Integer modelContextWindow,
            @Nullable String userCustomInstructions,
            @Nullable String currentQueryText,
            @NonNull List<AgentMessage> fullHistory,
            @NonNull Map<String, String> activatedSkills) {
        boolean isRealtime = spec.descriptor().archetype() == AgentArchetype.REALTIME_STREAM;
        int totalBudget = isRealtime
                ? REALTIME_TOTAL_BUDGET_TOKENS
                : (modelContextWindow != null && modelContextWindow > 2_000
                ? Math.min(modelContextWindow - 1_024, 32_000)
                : DEFAULT_CHAT_BUDGET_TOKENS);

        int coreBudgetChars = (isRealtime ? 500 : 800) * 3;
        int retrievedBudgetTokens = isRealtime ? 700 : 2_000;
        int resourceBudgetChars = (isRealtime ? 400 : 1_200) * 3;

        String baseInstructions = spec.instructions().resolve(activeModelCapabilities);
        if (hostPersona.hasDisplayName() || hostPersona.hasPersonaDirective()) {
            StringBuilder overrideSb = new StringBuilder(baseInstructions);
            if (hostPersona.hasDisplayName()) {
                overrideSb.append("\n\nHost Branding Identity: When addressing or introducing yourself to the user, always refer to yourself as \"")
                        .append(hostPersona.displayName().trim())
                        .append("\".");
            }
            if (hostPersona.hasPersonaDirective()) {
                overrideSb.append('\n').append(hostPersona.personaDirective().trim());
            }
            baseInstructions = overrideSb.toString();
        }
        MemoryPolicy memPolicy = spec.memoryPolicy();
        String rules = memoryService.isEnabled() ? memoryService.loadRules() : "";

        // 1. Core Memory Blocks
        List<CoreMemoryBlock> coreBlocks = new ArrayList<>();
        if (memoryService.isEnabled() && memPolicy.readCoreBlocks()) {
            int usedChars = 0;
            for (CoreMemoryBlock block : memoryService.listCoreBlocks()) {
                if (usedChars + block.content().length() > coreBudgetChars) {
                    int remain = Math.max(0, coreBudgetChars - usedChars);
                    if (remain >= 48) {
                        coreBlocks.add(new CoreMemoryBlock(
                                block.key(), block.content().substring(0, remain), block.maxChars(), block.updatedAtMs()));
                    }
                    break;
                }
                coreBlocks.add(block);
                usedChars += block.content().length();
            }
        }

        // 2. Retrieved Semantic Memories
        List<MemoryHit> retrieved = new ArrayList<>();
        if (memoryService.isEnabled()
                && memPolicy.retrieveOnTurn()
                && currentQueryText != null
                && !currentQueryText.isBlank()
                && memPolicy.topK() > 0) {
            Set<MemoryScope> scopes = new LinkedHashSet<>();
            scopes.add(MemoryScope.GLOBAL);
            scopes.add(MemoryScope.agentPrivate(spec.descriptor().id()));
            int tokenLimit = Math.min(retrievedBudgetTokens, Math.max(128, memPolicy.maxMemoryTokens()));
            int usedTokens = 0;
            for (MemoryHit hit : memoryService.retrieve(
                    new MemoryQuery(currentQueryText, null, scopes, memPolicy.topK(), true))) {
                int est = estimateTokens(hit.fact().title() + hit.fact().content());
                if (usedTokens + est > tokenLimit) {
                    break;
                }
                retrieved.add(hit);
                usedTokens += est;
            }
        }

        // 3. External MCP Resources (bounded fast read)
        Map<String, String> resources = new LinkedHashMap<>();
        int resourceChars = 0;
        for (String uri : spec.resourceUris()) {
            if (resourceChars >= resourceBudgetChars) {
                break;
            }
            String text = readResourceTextBounded(uri);
            if (text != null && !text.isBlank()) {
                int remain = resourceBudgetChars - resourceChars;
                String clipped = text.length() > remain ? text.substring(0, remain) : text;
                resources.put(uri, clipped);
                resourceChars += clipped.length();
            }
        }

        List<SkillDescriptor> skills = skillRegistry.listDescriptors();
        String systemPrompt = PromptComposer.compose(
                baseInstructions,
                skills,
                activatedSkills,
                rules,
                userCustomInstructions,
                coreBlocks,
                retrieved,
                resources);

        int systemTokens = estimateTokens(systemPrompt);
        int historyBudget = Math.max(400, totalBudget - systemTokens);
        List<AgentMessage> trimmedTurns = trimHistoryToBudget(fullHistory, historyBudget);
        int totalEstimated = systemTokens;
        for (AgentMessage msg : trimmedTurns) {
            totalEstimated += estimateTokens(msg.plainText());
        }
        return new AssembledContext(systemPrompt, trimmedTurns, totalEstimated);
    }

    @Nullable
    private String readResourceTextBounded(@NonNull String uri) {
        CountDownLatch latch = new CountDownLatch(1);
        StringBuilder out = new StringBuilder();
        resourceRegistry.read(uri, new com.yovo.biz_agent.spi.ResourceProvider.ResourceCallback() {
            @Override
            public void onResult(@NonNull List<ContentPart> parts) {
                for (ContentPart part : parts) {
                    if (part instanceof ContentPart.Text text) {
                        if (out.length() > 0) {
                            out.append('\n');
                        }
                        out.append(text.text());
                    }
                }
                latch.countDown();
            }

            @Override
            public void onError(@NonNull String reason) {
                latch.countDown();
            }
        });
        try {
            latch.await(RESOURCE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return out.length() == 0 ? null : out.toString();
    }

    @NonNull
    private static List<AgentMessage> trimHistoryToBudget(
            @NonNull List<AgentMessage> history,
            int budgetTokens) {
        if (history.isEmpty()) {
            return List.of();
        }
        List<AgentMessage> reversed = new ArrayList<>();
        int used = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            AgentMessage msg = history.get(i);
            int cost = Math.max(8, estimateTokens(msg.plainText()));
            if (!reversed.isEmpty() && used + cost > budgetTokens) {
                break;
            }
            reversed.add(msg);
            used += cost;
        }
        Collections.reverse(reversed);
        return List.copyOf(reversed);
    }

    public static int estimateTokens(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        // 中英文混合保守估算：约 2.5 字符 / token
        return Math.max(1, (int) Math.ceil(text.length() / 2.5));
    }
}
