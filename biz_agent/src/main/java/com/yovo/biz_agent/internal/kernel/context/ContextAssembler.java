package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.ContextBudgetReport;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentSpec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Context Engine 核心总编排器（实现 {@link ContextPort}）：
 * <ol>
 *   <li>通过 {@link PromptComposer} 构建严格三分区（Zone A / B / C）结构化 {@link PromptBlock} 与精确 KV Cache 断点；</li>
 *   <li>驱动四态压力有限状态机（{@code HEALTHY_GREEN} → {@code CLEARED_YELLOW} → {@code COMPACTED_ORANGE} → {@code EMERGENCY_RED}）；</li>
 *   <li>绿/黄区严格复用持久化 {@link CompactionCheckpoint} 零重算；橙区触发双轨增量压缩；红区按 {@link AtomicTurnGroup} 安全硬裁剪；</li>
 *   <li>支持 {@link #forkForSubAgent(SubAgentForkRequest)} 生成零主会话历史污染的隔离 Sub-Agent 上下文视图；</li>
 *   <li>保留旧版 {@link #assemble(AgentSpec, Set, Integer, String, String, List, Map)} 重载以保障平滑过渡。</li>
 * </ol>
 */
public final class ContextAssembler implements ContextPort {

    static final double GREEN_MAX_RATIO = 0.65;
    static final double YELLOW_POST_CLEAR_TARGET_RATIO = 0.75;
    static final double ORANGE_TRIGGER_RATIO = 0.80;
    static final double RED_TRIGGER_RATIO = 0.85;

    private static final int REALTIME_TOTAL_BUDGET_TOKENS = 4_000;
    private static final int DEFAULT_CHAT_BUDGET_TOKENS = 16_000;
    private static final long RESOURCE_READ_TIMEOUT_MS = 250L;

    /** 向后兼容旧版返回载体（供尚未迁移至 {@link ContextPort} 的调用方使用）。 */
    public record AssembledContext(
            @NonNull String systemPrompt,
            @NonNull List<AgentMessage> trimmedWorkingTurns,
            int estimatedTokens) {
    }

    private final MemoryService memoryService;
    private final ResourceRegistry resourceRegistry;
    @Nullable
    private final SkillRegistry legacySkillRegistry;
    @Nullable
    private final SkillPort skillPort;
    private final HostPersonaOverride defaultHostPersona;
    private final Supplier<WorkingBeliefSnapshot> beliefSupplier;
    private final CalibratedTokenMeter tokenMeter;
    private final ToolResultCleaner toolResultCleaner;
    private final ConversationCompactor compactor;
    private final AgentClock clock;

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry,
            @NonNull HostPersonaOverride hostPersona) {
        this(memoryService, resourceRegistry, skillRegistry, hostPersona, () -> WorkingBeliefSnapshot.EMPTY);
    }

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Supplier<WorkingBeliefSnapshot> beliefSupplier) {
        this(
                memoryService,
                resourceRegistry,
                skillRegistry,
                null,
                hostPersona,
                beliefSupplier,
                new CalibratedTokenMeter(),
                ToolResultCleaner.Config.DEFAULT,
                CompactionCheckpointStore.inMemory(),
                null,
                System::currentTimeMillis);
    }

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @Nullable SkillRegistry legacySkillRegistry,
            @Nullable SkillPort skillPort,
            @NonNull HostPersonaOverride defaultHostPersona,
            @NonNull Supplier<WorkingBeliefSnapshot> beliefSupplier,
            @NonNull CalibratedTokenMeter tokenMeter,
            @NonNull ToolResultCleaner.Config cleanerConfig,
            @NonNull CompactionCheckpointStore checkpointStore,
            @Nullable ConversationCompactor.LlmSummaryInvoker llmSummaryInvoker,
            @NonNull AgentClock clock) {
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.legacySkillRegistry = legacySkillRegistry;
        this.skillPort = skillPort;
        this.defaultHostPersona = Objects.requireNonNull(defaultHostPersona, "defaultHostPersona");
        this.beliefSupplier = Objects.requireNonNull(beliefSupplier, "beliefSupplier");
        this.tokenMeter = Objects.requireNonNull(tokenMeter, "tokenMeter");
        this.toolResultCleaner = new ToolResultCleaner(
                Objects.requireNonNull(cleanerConfig, "cleanerConfig"), this.tokenMeter);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.compactor = new ConversationCompactor(
                Objects.requireNonNull(checkpointStore, "checkpointStore"),
                this.tokenMeter,
                llmSummaryInvoker,
                this.clock);
    }

    @NonNull
    public static Builder builder(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry) {
        return new Builder(memoryService, resourceRegistry);
    }

    public static final class Builder {
        private final MemoryService memoryService;
        private final ResourceRegistry resourceRegistry;
        @Nullable
        private SkillRegistry legacySkillRegistry;
        @Nullable
        private SkillPort skillPort;
        private HostPersonaOverride hostPersona = HostPersonaOverride.NONE;
        private Supplier<WorkingBeliefSnapshot> beliefSupplier = () -> WorkingBeliefSnapshot.EMPTY;
        @Nullable
        private CalibratedTokenMeter tokenMeter;
        @Nullable
        private TokenCounterPort tokenCounterPort;
        private ToolResultCleaner.Config cleanerConfig = ToolResultCleaner.Config.DEFAULT;
        private CompactionCheckpointStore checkpointStore = CompactionCheckpointStore.inMemory();
        @Nullable
        private ConversationCompactor.LlmSummaryInvoker llmSummaryInvoker;
        private AgentClock clock = System::currentTimeMillis;

        private Builder(
                @NonNull MemoryService memoryService,
                @NonNull ResourceRegistry resourceRegistry) {
            this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
            this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        }

        @NonNull
        public Builder legacySkillRegistry(@Nullable SkillRegistry registry) {
            this.legacySkillRegistry = registry;
            return this;
        }

        @NonNull
        public Builder skillPort(@Nullable SkillPort skillPort) {
            this.skillPort = skillPort;
            return this;
        }

        @NonNull
        public Builder hostPersona(@NonNull HostPersonaOverride hostPersona) {
            this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
            return this;
        }

        @NonNull
        public Builder beliefSupplier(@NonNull Supplier<WorkingBeliefSnapshot> beliefSupplier) {
            this.beliefSupplier = Objects.requireNonNull(beliefSupplier, "beliefSupplier");
            return this;
        }

        @NonNull
        public Builder tokenMeter(@NonNull CalibratedTokenMeter tokenMeter) {
            this.tokenMeter = Objects.requireNonNull(tokenMeter, "tokenMeter");
            return this;
        }

        @NonNull
        public Builder tokenCounterPort(@Nullable TokenCounterPort tokenCounterPort) {
            this.tokenCounterPort = tokenCounterPort;
            return this;
        }

        @NonNull
        public Builder cleanerConfig(@NonNull ToolResultCleaner.Config cleanerConfig) {
            this.cleanerConfig = Objects.requireNonNull(cleanerConfig, "cleanerConfig");
            return this;
        }

        @NonNull
        public Builder checkpointStore(@NonNull CompactionCheckpointStore checkpointStore) {
            this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
            return this;
        }

        @NonNull
        public Builder llmSummaryInvoker(@Nullable ConversationCompactor.LlmSummaryInvoker invoker) {
            this.llmSummaryInvoker = invoker;
            return this;
        }

        @NonNull
        public Builder clock(@NonNull AgentClock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        @NonNull
        public ContextAssembler build() {
            CalibratedTokenMeter effectiveMeter = tokenMeter != null
                    ? tokenMeter
                    : new CalibratedTokenMeter(tokenCounterPort);
            return new ContextAssembler(
                    memoryService,
                    resourceRegistry,
                    legacySkillRegistry,
                    skillPort,
                    hostPersona,
                    beliefSupplier,
                    effectiveMeter,
                    cleanerConfig,
                    checkpointStore,
                    llmSummaryInvoker,
                    clock);
        }
    }

    @NonNull
    public CalibratedTokenMeter tokenMeter() {
        return tokenMeter;
    }

    @NonNull
    @Override
    public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
        Objects.requireNonNull(request, "request");
        AgentSpec spec = request.agentSpec();
        boolean isRealtime = spec.descriptor().archetype() == AgentArchetype.REALTIME_STREAM;

        int modelWindow = resolveModelWindow(request, isRealtime);
        int reservedOutput = resolveReservedOutput(request.reservedOutputTokens(), modelWindow, isRealtime);
        int targetBudget = Math.max(512, modelWindow - Math.min(reservedOutput, modelWindow / 2));

        Set<ModelCapability> activeCaps = request.activeEndpoint() != null
                ? request.activeEndpoint().descriptor().capabilities()
                : Set.of();
        HostPersonaOverride effectivePersona = selectEffectivePersona(request.hostPersona());
        String baseInstructions = resolveBaseInstructions(spec, activeCaps, effectivePersona);

        // 1. Zone A 技能 Level 1 发现目录（纯静态）
        String renderedSkillCatalog = null;
        List<SkillManifest> availableManifests = List.of();
        List<SkillDescriptor> legacySkills = List.of();
        if (skillPort != null) {
            Set<String> availableToolNames = extractToolNames(request.visibleTools());
            availableManifests = skillPort.listAvailableForAgent(spec.descriptor().id(), availableToolNames);
            renderedSkillCatalog = skillPort.renderLevel1CatalogPrompt(availableManifests);
        } else if (legacySkillRegistry != null) {
            legacySkills = legacySkillRegistry.listDescriptors();
        }

        // 2. Zone B 会话温区输入（Rules / Core Memory / Activated Skills / 持久化 CompactionCheckpoint）
        String rules = memoryService.isEnabled() ? memoryService.loadRules() : "";
        int coreBudgetChars = (isRealtime ? 500 : 800) * 3;
        List<CoreMemoryBlock> coreBlocks = loadBoundedCoreBlocks(spec.memoryPolicy(), coreBudgetChars);
        List<ActivatedSkillPayload> activatedSkills = skillPort != null
                ? skillPort.listActivatedInSession(request.sessionId())
                : List.of();

        ConversationCompactor.CheckpointSlice checkpointSlice =
                compactor.applyCheckpoint(request.sessionId(), request.fullHistory());
        CompactionCheckpoint activeCheckpoint = checkpointSlice.checkpoint();
        List<AgentMessage> workingMessages = checkpointSlice.activeMessages();

        // 3. Zone C 每轮动态输入（Runtime Context / Memory Recall / WorkingBelief / External Resources）
        int retrievedBudgetTokens = isRealtime ? 700 : 2_000;
        List<MemoryHit> retrieved = retrieveMemories(spec, request.latestUserText(), retrievedBudgetTokens);
        String beliefSection = resolveBeliefSection(request.beliefSummary());
        int resourceBudgetChars = (isRealtime ? 400 : 1_200) * 3;
        Map<String, String> resources = readBoundedResources(spec.resourceUris(), resourceBudgetChars);

        // 4. 初次三区装配并进入四态压力 FSM MEASURING
        List<PromptBlock> systemBlocks = buildPromptBlocks(
                baseInstructions,
                request.visibleTools(),
                renderedSkillCatalog,
                availableManifests,
                legacySkills,
                rules,
                null,
                coreBlocks,
                activatedSkills,
                Map.of(),
                null,
                activeCheckpoint,
                null,
                request.dynamicContextNote(),
                retrieved,
                beliefSection,
                resources);

        int systemTokens = tokenMeter.estimatePromptBlocks(systemBlocks);
        int historyTokens = tokenMeter.estimateMessages(workingMessages);
        int totalTokens = systemTokens + historyTokens;
        double ratio = (double) totalTokens / (double) targetBudget;

        int clearedToolResultsCount = 0;
        boolean compactedThisTurn = false;
        boolean usedLlmCompactor = false;
        boolean emergencyTrimmed = false;
        ContextBudgetReport.PressureZone pressureZone;

        double initialRatio = ratio;
        if (initialRatio <= GREEN_MAX_RATIO) {
            // ==================== 状态 1：HEALTHY_GREEN (<= 65%) ====================
            // 直接复用已有 CompactionCheckpoint，零清理、零重算、100% 保护 KV Cache
            pressureZone = ContextBudgetReport.PressureZone.HEALTHY_GREEN;
        } else {
            // ==================== 状态 2：CLEARING_TOOL_RESULTS (> 65%) ====================
            ToolResultCleaner.CleaningResult cleaning = toolResultCleaner.clean(workingMessages);
            if (cleaning.applied()) {
                workingMessages = cleaning.messages();
                clearedToolResultsCount = cleaning.clearedCount();
                historyTokens = tokenMeter.estimateMessages(workingMessages);
                totalTokens = systemTokens + historyTokens;
                ratio = (double) totalTokens / (double) targetBudget;
            }

            boolean staysYellow = (initialRatio <= ORANGE_TRIGGER_RATIO && ratio <= ORANGE_TRIGGER_RATIO)
                    || ratio <= YELLOW_POST_CLEAR_TARGET_RATIO;
            if (staysYellow) {
                // 黄区（65% < initialRatio <= 80%）或通过工具清理成功回落至 <= 75%：
                // 严格保护单调检查点不重算，进入 CLEARED_YELLOW
                pressureZone = ContextBudgetReport.PressureZone.CLEARED_YELLOW;
            } else {
                // ==================== 状态 3：COMPACTED_ORANGE (> 80%) ====================
                int targetHistoryAfterCompact = Math.max(
                        128, (int) (targetBudget * GREEN_MAX_RATIO) - systemTokens);
                ConversationCompactor.IncrementalCompactionResult compactResult =
                        compactor.compactIncremental(
                                request.sessionId(),
                                workingMessages,
                                activeCheckpoint,
                                targetHistoryAfterCompact);
                if (compactResult.compacted()) {
                    workingMessages = compactResult.remainingMessages();
                    activeCheckpoint = compactResult.checkpoint();
                    compactedThisTurn = true;
                    usedLlmCompactor = compactResult.usedLlm();

                    // 使用新落盘的 CompactionCheckpoint 重新组装 Zone B 末尾块
                    systemBlocks = buildPromptBlocks(
                            baseInstructions,
                            request.visibleTools(),
                            renderedSkillCatalog,
                            availableManifests,
                            legacySkills,
                            rules,
                            null,
                            coreBlocks,
                            activatedSkills,
                            Map.of(),
                            null,
                            activeCheckpoint,
                            null,
                            request.dynamicContextNote(),
                            retrieved,
                            beliefSection,
                            resources);
                    systemTokens = tokenMeter.estimatePromptBlocks(systemBlocks);
                    historyTokens = tokenMeter.estimateMessages(workingMessages);
                    totalTokens = systemTokens + historyTokens;
                    ratio = (double) totalTokens / (double) targetBudget;
                }
                pressureZone = ContextBudgetReport.PressureZone.COMPACTED_ORANGE;

                // ==================== 状态 4：EMERGENCY_RED (> 85%) ====================
                if (ratio > RED_TRIGGER_RATIO) {
                    int redMaxHistory = Math.max(
                            64, (int) (targetBudget * RED_TRIGGER_RATIO) - systemTokens);
                    ConversationCompactor.EmergencyTrimResult trimResult =
                            compactor.emergencyTrim(workingMessages, redMaxHistory);
                    workingMessages = trimResult.messages();
                    emergencyTrimmed = trimResult.trimmed() || ratio > RED_TRIGGER_RATIO;
                    historyTokens = tokenMeter.estimateMessages(workingMessages);
                    totalTokens = systemTokens + historyTokens;
                    pressureZone = ContextBudgetReport.PressureZone.EMERGENCY_RED;
                }
            }
        }

        ContextBudgetReport report = new ContextBudgetReport(
                modelWindow,
                targetBudget,
                systemTokens,
                historyTokens,
                totalTokens,
                clearedToolResultsCount,
                compactedThisTurn,
                usedLlmCompactor,
                emergencyTrimmed,
                pressureZone);

        String cacheKey = buildStableCacheKey(spec.descriptor().id(), request.sessionId(), systemBlocks);
        return new AssembledPrompt(systemBlocks, workingMessages, report, activeCheckpoint, cacheKey);
    }

    @NonNull
    @Override
    public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
        Objects.requireNonNull(request, "request");
        AgentSpec subSpec = request.subAgentSpec();
        int modelWindow = request.modelContextWindowTokens() > 0
                ? request.modelContextWindowTokens()
                : DEFAULT_CHAT_BUDGET_TOKENS;
        int reservedOutput = defaultReservedOutput(modelWindow, false);
        int targetBudget = Math.max(512, modelWindow - Math.min(reservedOutput, modelWindow / 2));

        HostPersonaOverride effectivePersona = selectEffectivePersona(request.hostPersona());
        String baseInstructions = resolveBaseInstructions(subSpec, Set.of(), effectivePersona);

        // 子 Agent 仅解析自身可发现的 Level 1 技能与子会话自身已激活技能，彻底隔离主会话状态
        String renderedSkillCatalog = null;
        List<SkillManifest> availableManifests = List.of();
        if (skillPort != null) {
            Set<String> visibleNames = extractToolNames(request.visibleTools());
            availableManifests = skillPort.listAvailableForAgent(subSpec.descriptor().id(), visibleNames);
            renderedSkillCatalog = skillPort.renderLevel1CatalogPrompt(availableManifests);
        }
        List<ActivatedSkillPayload> childActivatedSkills = skillPort != null
                ? skillPort.listActivatedInSession(request.childSessionId())
                : List.of();

        // 仅在子 Agent 策略显式允许时读取有界 CoreMemory，绝不注入主会话历史、主检查点与主信念板
        List<CoreMemoryBlock> coreBlocks = loadBoundedCoreBlocks(subSpec.memoryPolicy(), 1_600);

        List<PromptBlock> systemBlocks = buildPromptBlocks(
                baseInstructions,
                request.visibleTools(),
                renderedSkillCatalog,
                availableManifests,
                List.of(),
                null,
                null,
                coreBlocks,
                childActivatedSkills,
                Map.of(),
                request.sharedContextExcerpt(),
                null,
                null,
                null,
                List.of(),
                null,
                Map.of());

        long now = clock.nowMs();
        AgentMessage taskMessage = new AgentMessage(
                "subagent_task_" + request.childSessionId(),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(request.taskBrief())),
                AgentMessage.Status.COMPLETE,
                subSpec.descriptor().id(),
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);
        List<AgentMessage> childMessages = List.of(taskMessage);

        int systemTokens = tokenMeter.estimatePromptBlocks(systemBlocks);
        int historyTokens = tokenMeter.estimateMessages(childMessages);
        int totalTokens = systemTokens + historyTokens;
        ContextBudgetReport.PressureZone zone = ((double) totalTokens / targetBudget) > RED_TRIGGER_RATIO
                ? ContextBudgetReport.PressureZone.EMERGENCY_RED
                : ContextBudgetReport.PressureZone.HEALTHY_GREEN;

        ContextBudgetReport report = new ContextBudgetReport(
                modelWindow,
                targetBudget,
                systemTokens,
                historyTokens,
                totalTokens,
                0,
                false,
                false,
                false,
                zone);
        String cacheKey = buildStableCacheKey(subSpec.descriptor().id(), request.childSessionId(), systemBlocks);
        return new AssembledPrompt(systemBlocks, childMessages, report, null, cacheKey);
    }

    @Override
    public void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
        tokenMeter.recordActualUsage(estimatedInputTokens, actualUsage);
    }

    @Nullable
    @Override
    public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
        return compactor.getCheckpoint(sessionId);
    }

    @Override
    public void clearSession(@NonNull String sessionId) {
        compactor.clearSession(sessionId);
    }

    /**
     * 向后兼容旧版装配接口（供 {@code TurnExecutionLoop} / {@code RealtimeRunner} 及历史测试零修改编译通过）。
     */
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

        String baseInstructions = resolveBaseInstructions(spec, activeModelCapabilities, defaultHostPersona);
        String rules = memoryService.isEnabled() ? memoryService.loadRules() : "";
        List<CoreMemoryBlock> coreBlocks = loadBoundedCoreBlocks(spec.memoryPolicy(), coreBudgetChars);
        List<MemoryHit> retrieved = retrieveMemories(spec, currentQueryText, retrievedBudgetTokens);
        Map<String, String> resources = readBoundedResources(spec.resourceUris(), resourceBudgetChars);
        String beliefSection = resolveBeliefSection(null);

        List<SkillDescriptor> legacySkills = legacySkillRegistry != null
                ? legacySkillRegistry.listDescriptors()
                : List.of();
        String renderedSkillCatalog = null;
        List<SkillManifest> availableManifests = List.of();
        if (skillPort != null) {
            availableManifests = skillPort.listAvailableForAgent(spec.descriptor().id(), Set.of());
            renderedSkillCatalog = skillPort.renderLevel1CatalogPrompt(availableManifests);
        }

        List<PromptBlock> prelimBlocks = buildPromptBlocks(
                baseInstructions,
                List.of(),
                renderedSkillCatalog,
                availableManifests,
                legacySkills,
                rules,
                userCustomInstructions,
                coreBlocks,
                List.of(),
                activatedSkills,
                null,
                null,
                null,
                null,
                retrieved,
                beliefSection,
                resources);

        int prelimSystemTokens = tokenMeter.estimatePromptBlocks(prelimBlocks);
        int historyBudget = Math.max(400, totalBudget - prelimSystemTokens - 320);

        ConversationCompactor.CompactedHistory compacted =
                ConversationCompactor.compact(fullHistory, historyBudget);

        List<PromptBlock> finalBlocks = compacted.rollingSummary() != null
                ? buildPromptBlocks(
                baseInstructions,
                List.of(),
                renderedSkillCatalog,
                availableManifests,
                legacySkills,
                rules,
                userCustomInstructions,
                coreBlocks,
                List.of(),
                activatedSkills,
                null,
                null,
                compacted.rollingSummary(),
                null,
                retrieved,
                beliefSection,
                resources)
                : prelimBlocks;

        String finalSystem = PromptComposer.flatten(finalBlocks);
        int totalEstimated = tokenMeter.estimatePromptBlocks(finalBlocks)
                + tokenMeter.estimateMessages(compacted.keptMessages());
        return new AssembledContext(finalSystem, compacted.keptMessages(), totalEstimated);
    }

    /** 静态兼容估算入口（内部已升级为 {@link CalibratedTokenMeter#estimateBaseTextTokens(String)}）。 */
    public static int estimateTokens(@Nullable String text) {
        return CalibratedTokenMeter.estimateBaseTextTokens(text);
    }

    @NonNull
    private List<PromptBlock> buildPromptBlocks(
            @NonNull String baseInstructions,
            @NonNull List<ToolSpec> visibleTools,
            @Nullable String renderedSkillCatalog,
            @NonNull List<SkillManifest> availableManifests,
            @NonNull List<SkillDescriptor> legacySkills,
            @Nullable String rules,
            @Nullable String userCustomInstructions,
            @NonNull List<CoreMemoryBlock> coreBlocks,
            @NonNull List<ActivatedSkillPayload> activatedSkills,
            @NonNull Map<String, String> legacyActivatedBodies,
            @Nullable String sharedContextExcerpt,
            @Nullable CompactionCheckpoint checkpoint,
            @Nullable String legacyCompactedSummary,
            @Nullable String dynamicContextNote,
            @NonNull List<MemoryHit> retrieved,
            @Nullable String beliefSection,
            @NonNull Map<String, String> resources) {
        PromptComposer.CompositionInput input = PromptComposer.CompositionInput.builder(baseInstructions)
                .visibleTools(visibleTools)
                .renderedSkillCatalog(renderedSkillCatalog)
                .discoverableSkillManifests(availableManifests)
                .legacyDiscoverableSkills(legacySkills)
                .userRulesMarkdown(rules)
                .userCustomInstructions(userCustomInstructions)
                .coreBlocks(coreBlocks)
                .activatedSkills(activatedSkills)
                .legacyActivatedSkillBodies(legacyActivatedBodies)
                .sharedContextExcerpt(sharedContextExcerpt)
                .compactionCheckpoint(checkpoint)
                .legacyCompactedSummary(legacyCompactedSummary)
                .dynamicContextNote(dynamicContextNote)
                .retrievedMemories(retrieved)
                .workingBeliefSection(beliefSection)
                .resourcePayloads(resources)
                .build();
        return PromptComposer.composeBlocks(input);
    }

    private int resolveModelWindow(@NonNull AssemblyRequest request, boolean isRealtime) {
        if (request.modelContextWindowTokens() > 0) {
            return request.modelContextWindowTokens();
        }
        if (request.activeEndpoint() != null
                && request.activeEndpoint().descriptor().contextWindow() != null
                && request.activeEndpoint().descriptor().contextWindow() > 0) {
            return request.activeEndpoint().descriptor().contextWindow();
        }
        return isRealtime ? REALTIME_TOTAL_BUDGET_TOKENS : DEFAULT_CHAT_BUDGET_TOKENS;
    }

    private int resolveReservedOutput(int requestedReserved, int modelWindow, boolean isRealtime) {
        if (requestedReserved > 0) {
            return requestedReserved;
        }
        return defaultReservedOutput(modelWindow, isRealtime);
    }

    private static int defaultReservedOutput(int modelWindow, boolean isRealtime) {
        if (isRealtime) {
            return Math.min(512, modelWindow / 4);
        }
        return Math.min(2_048, modelWindow / 4);
    }

    @NonNull
    private HostPersonaOverride selectEffectivePersona(@Nullable HostPersonaOverride requestPersona) {
        if (requestPersona != null && (requestPersona.hasDisplayName() || requestPersona.hasPersonaDirective())) {
            return requestPersona;
        }
        return defaultHostPersona;
    }

    @NonNull
    private static String resolveBaseInstructions(
            @NonNull AgentSpec spec,
            @NonNull Set<ModelCapability> capabilities,
            @NonNull HostPersonaOverride persona) {
        String baseInstructions = spec.instructions().resolve(capabilities);
        if (!persona.hasDisplayName() && !persona.hasPersonaDirective()) {
            return baseInstructions;
        }
        StringBuilder overrideSb = new StringBuilder(baseInstructions);
        if (persona.hasDisplayName()) {
            overrideSb.append("\n\nHost Branding Identity: When addressing or introducing yourself to the user, always refer to yourself as \"")
                    .append(persona.displayName().trim())
                    .append("\".");
        }
        if (persona.hasPersonaDirective()) {
            overrideSb.append('\n').append(persona.personaDirective().trim());
        }
        return overrideSb.toString();
    }

    @NonNull
    private static Set<String> extractToolNames(@NonNull List<ToolSpec> tools) {
        if (tools.isEmpty()) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>(tools.size());
        for (ToolSpec tool : tools) {
            names.add(tool.name());
        }
        return Set.copyOf(names);
    }

    @NonNull
    private List<CoreMemoryBlock> loadBoundedCoreBlocks(@NonNull MemoryPolicy policy, int coreBudgetChars) {
        List<CoreMemoryBlock> coreBlocks = new ArrayList<>();
        if (!memoryService.isEnabled() || !policy.readCoreBlocks()) {
            return coreBlocks;
        }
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
        return coreBlocks;
    }

    @NonNull
    private List<MemoryHit> retrieveMemories(
            @NonNull AgentSpec spec,
            @Nullable String queryText,
            int retrievedBudgetTokens) {
        List<MemoryHit> retrieved = new ArrayList<>();
        MemoryPolicy memPolicy = spec.memoryPolicy();
        if (!memoryService.isEnabled()
                || !memPolicy.retrieveOnTurn()
                || queryText == null
                || queryText.isBlank()
                || memPolicy.topK() <= 0) {
            return retrieved;
        }
        Set<MemoryScope> scopes = new LinkedHashSet<>();
        scopes.add(MemoryScope.GLOBAL);
        scopes.add(MemoryScope.agentPrivate(spec.descriptor().id()));
        int tokenLimit = Math.min(retrievedBudgetTokens, Math.max(128, memPolicy.maxMemoryTokens()));
        int usedTokens = 0;
        for (MemoryHit hit : memoryService.retrieve(
                new MemoryQuery(queryText, null, scopes, memPolicy.topK(), true))) {
            int est = tokenMeter.estimateText(hit.fact().title() + hit.fact().content());
            if (usedTokens + est > tokenLimit) {
                break;
            }
            retrieved.add(hit);
            usedTokens += est;
        }
        return retrieved;
    }

    @NonNull
    private String resolveBeliefSection(@Nullable String explicitBeliefSummary) {
        if (explicitBeliefSummary != null && !explicitBeliefSummary.isBlank()) {
            return explicitBeliefSummary.trim();
        }
        WorkingBeliefSnapshot snap = beliefSupplier.get();
        return PromptComposer.renderWorkingBelief(snap);
    }

    @NonNull
    private Map<String, String> readBoundedResources(@NonNull List<String> resourceUris, int resourceBudgetChars) {
        Map<String, String> resources = new LinkedHashMap<>();
        int resourceChars = 0;
        for (String uri : resourceUris) {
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
        return resources;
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

    /**
     * 基于静态/温区前缀（Zone A + Zone B）生成确定性 Prompt Cache Key；
     * Zone C 每轮变动不影响缓存路由键。
     */
    @NonNull
    private static String buildStableCacheKey(
            @NonNull String agentId,
            @NonNull String sessionId,
            @NonNull List<PromptBlock> blocks) {
        StringBuilder prefix = new StringBuilder(256);
        for (PromptBlock block : blocks) {
            if (block.zone() == PromptZone.ZONE_A_STATIC || block.zone() == PromptZone.ZONE_B_SESSION_WARM) {
                prefix.append(block.blockId()).append('\n').append(block.text()).append('\0');
            }
        }
        return agentId + ":" + sessionId + ":" + shortSha256(prefix.toString());
    }

    @NonNull
    private static String shortSha256(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                hex.append(String.format("%02x", digest[i] & 0xFF));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
