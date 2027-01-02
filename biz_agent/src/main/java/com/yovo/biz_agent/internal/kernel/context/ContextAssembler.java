package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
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
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.ResourceProvider;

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
 *   <li>单一规范装配入口 {@link #assemble(AssemblyRequest)}，通过 {@link PromptComposer} 构建严格三分区（Zone A / B / C）结构化 {@link PromptBlock}；</li>
 *   <li>技能发现与正文注入唯一数据源为 {@link SkillPort}（零双轨注册表）；</li>
 *   <li>按 {@link ContextPort.ChannelType} 精细应用分层 {@link HostPersonaOverride}（结构化后台任务零人格注入）；</li>
 *   <li>完整计入 {@code visibleTools} JSON Schema Token 成本，消除 EMA 校准系数系统性偏高；</li>
 *   <li>驱动四态压力有限状态机（{@code HEALTHY_GREEN} → {@code CLEARED_YELLOW} → {@code COMPACTED_ORANGE} → {@code EMERGENCY_RED}），
 *       配合缓存安全锚点清理、单组大工具输出卸载与原子回合组紧急裁剪，状态报告严格反映真实动作。</li>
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
    private static final long EXACT_TOKEN_COUNT_TIMEOUT_MS = 400L;
    private static final String CACHE_KEY_PREFIX = "pk_";

    private final MemoryService memoryService;
    private final ResourceRegistry resourceRegistry;
    @Nullable
    private final SkillPort skillPort;
    private final HostPersonaOverride defaultHostPersona;
    private final Supplier<WorkingBeliefSnapshot> beliefSupplier;
    private final Supplier<String> rollingSceneXmlSupplier;
    private final CalibratedTokenMeter tokenMeter;
    private final ToolResultCleaner toolResultCleaner;
    private final ConversationCompactor compactor;
    private final AgentClock clock;

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @Nullable SkillPort skillPort,
            @NonNull HostPersonaOverride defaultHostPersona,
            @NonNull Supplier<WorkingBeliefSnapshot> beliefSupplier,
            @NonNull CalibratedTokenMeter tokenMeter,
            @NonNull ToolResultCleaner.Config cleanerConfig,
            @NonNull CompactionCheckpointStore checkpointStore,
            @Nullable ConversationCompactor.LlmSummaryInvoker llmSummaryInvoker,
            @Nullable ArtifactSpillPort spillPort,
            @NonNull AgentClock clock) {
        this(memoryService, resourceRegistry, skillPort, defaultHostPersona, beliefSupplier,
                () -> "", tokenMeter, cleanerConfig, checkpointStore, llmSummaryInvoker, spillPort, clock);
    }

    public ContextAssembler(
            @NonNull MemoryService memoryService,
            @NonNull ResourceRegistry resourceRegistry,
            @Nullable SkillPort skillPort,
            @NonNull HostPersonaOverride defaultHostPersona,
            @NonNull Supplier<WorkingBeliefSnapshot> beliefSupplier,
            @NonNull Supplier<String> rollingSceneXmlSupplier,
            @NonNull CalibratedTokenMeter tokenMeter,
            @NonNull ToolResultCleaner.Config cleanerConfig,
            @NonNull CompactionCheckpointStore checkpointStore,
            @Nullable ConversationCompactor.LlmSummaryInvoker llmSummaryInvoker,
            @Nullable ArtifactSpillPort spillPort,
            @NonNull AgentClock clock) {
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.skillPort = skillPort;
        this.defaultHostPersona = Objects.requireNonNull(defaultHostPersona, "defaultHostPersona");
        this.beliefSupplier = Objects.requireNonNull(beliefSupplier, "beliefSupplier");
        this.rollingSceneXmlSupplier = Objects.requireNonNull(rollingSceneXmlSupplier, "rollingSceneXmlSupplier");
        this.tokenMeter = Objects.requireNonNull(tokenMeter, "tokenMeter");
        this.toolResultCleaner = new ToolResultCleaner(
                Objects.requireNonNull(cleanerConfig, "cleanerConfig"), this.tokenMeter);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.compactor = new ConversationCompactor(
                Objects.requireNonNull(checkpointStore, "checkpointStore"),
                this.tokenMeter,
                llmSummaryInvoker,
                spillPort,
                this.clock,
                ConversationCompactor.MAX_COMPACTION_SUMMARY_CHARS);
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
        private SkillPort skillPort;
        private HostPersonaOverride hostPersona = HostPersonaOverride.NONE;
        private Supplier<WorkingBeliefSnapshot> beliefSupplier = () -> WorkingBeliefSnapshot.EMPTY;
        private Supplier<String> rollingSceneXmlSupplier = () -> "";
        @Nullable
        private CalibratedTokenMeter tokenMeter;
        @Nullable
        private TokenCounterPort tokenCounterPort;
        private ToolResultCleaner.Config cleanerConfig = ToolResultCleaner.Config.DEFAULT;
        private CompactionCheckpointStore checkpointStore = CompactionCheckpointStore.inMemory();
        @Nullable
        private ConversationCompactor.LlmSummaryInvoker llmSummaryInvoker;
        @Nullable
        private ArtifactSpillPort spillPort;
        private AgentClock clock = System::currentTimeMillis;

        private Builder(
                @NonNull MemoryService memoryService,
                @NonNull ResourceRegistry resourceRegistry) {
            this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
            this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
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
        public Builder rollingSceneXmlSupplier(@NonNull Supplier<String> rollingSceneXmlSupplier) {
            this.rollingSceneXmlSupplier = Objects.requireNonNull(rollingSceneXmlSupplier, "rollingSceneXmlSupplier");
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
        public Builder spillPort(@Nullable ArtifactSpillPort spillPort) {
            this.spillPort = spillPort;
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
                    skillPort,
                    hostPersona,
                    beliefSupplier,
                    rollingSceneXmlSupplier,
                    effectiveMeter,
                    cleanerConfig,
                    checkpointStore,
                    llmSummaryInvoker,
                    spillPort,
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
        ChannelType channelType = request.channelType();
        boolean isRealtimeChannel = channelType == ChannelType.VOICE_REALTIME
                || channelType == ChannelType.AMBIENT_COMPANION;
        boolean isStructuredBackground = channelType == ChannelType.BACKGROUND_STRUCTURED;

        int modelWindow = resolveModelWindow(request, isRealtimeChannel);
        int reservedOutput = resolveReservedOutput(request.reservedOutputTokens(), modelWindow, isRealtimeChannel);
        int targetBudget = Math.max(512, modelWindow - Math.min(reservedOutput, modelWindow / 2));

        Set<ModelCapability> activeCaps = request.activeEndpoint() != null
                ? request.activeEndpoint().descriptor().capabilities()
                : Set.of();
        HostPersonaOverride effectivePersona = selectEffectivePersona(request.hostPersona());
        String baseInstructions = resolveBaseInstructions(
                spec, activeCaps, effectivePersona, channelType, request.extraStaticDirective());

        // 1. Zone A 技能 Level 1 发现目录（单一数据源：SkillPort；后台结构化任务不注入无关技能目录）
        String renderedSkillCatalog = null;
        List<SkillManifest> availableManifests = List.of();
        if (skillPort != null && !isStructuredBackground) {
            Set<String> availableToolNames = extractToolNames(request.visibleTools());
            availableManifests = skillPort.listAvailableForAgent(spec.descriptor().id(), availableToolNames);
            renderedSkillCatalog = skillPort.renderLevel1CatalogPrompt(availableManifests);
        }

        // 2. Zone B 会话温区输入（Rules / User Preferences / Core Memory / Activated Skills / 持久化 CompactionCheckpoint）
        String rules = (!isStructuredBackground && memoryService.isEnabled()) ? memoryService.loadRules() : "";
        String userCustomInstructions = isStructuredBackground ? null : request.userCustomInstructions();
        int coreBudgetChars = (isRealtimeChannel ? 500 : 800) * 3;
        List<CoreMemoryBlock> coreBlocks = isStructuredBackground
                ? List.of()
                : loadBoundedCoreBlocks(spec.memoryPolicy(), coreBudgetChars);
        List<ActivatedSkillPayload> activatedSkills = (!isStructuredBackground && skillPort != null)
                ? skillPort.listActivatedInSession(request.sessionId())
                : List.of();

        ConversationCompactor.CheckpointSlice checkpointSlice =
                compactor.applyCheckpoint(request.sessionId(), request.fullHistory());
        CompactionCheckpoint activeCheckpoint = checkpointSlice.checkpoint();
        List<AgentMessage> workingMessages = checkpointSlice.activeMessages();

        // 若存在已持久化的清理锚点，仅确定性重放锚点区（<= persistedAnchor）内的清理状态，
        // 绝不提前推进锚点或触碰锚点之后的新增工具输出，保障绿区零提前清理与前缀字节一致
        String persistedAnchor = activeCheckpoint != null ? activeCheckpoint.clearingAnchorMessageId() : null;
        int clearedToolResultsCount = 0;
        if (persistedAnchor != null) {
            ToolResultCleaner.CleaningResult replayed = toolResultCleaner.replayAnchoredOnly(
                    workingMessages, persistedAnchor);
            if (replayed.applied()) {
                workingMessages = replayed.messages();
                clearedToolResultsCount = replayed.clearedCount();
            }
        }

        // 3. Zone C 每轮动态输入（Runtime Context / Rolling Scene / Memory Recall / WorkingBelief / External Resources）
        String rollingSceneXml = isStructuredBackground ? null : resolveRollingSceneXml(isRealtimeChannel);
        int retrievedBudgetTokens = isRealtimeChannel ? 700 : 2_000;
        List<MemoryHit> retrieved = isStructuredBackground
                ? List.of()
                : retrieveMemories(spec, request.latestUserText(), retrievedBudgetTokens, isRealtimeChannel);
        String beliefSection = isStructuredBackground ? "" : resolveBeliefSection(request.beliefSummary());
        int resourceBudgetChars = (isRealtimeChannel ? 400 : 1_200) * 3;
        Map<String, String> resources = readBoundedResources(spec.resourceUris(), resourceBudgetChars);

        // 4. 初次三区装配并计入工具 Schema Token 成本
        List<PromptBlock> systemBlocks = buildPromptBlocks(
                baseInstructions,
                request.visibleTools(),
                renderedSkillCatalog,
                availableManifests,
                rules,
                userCustomInstructions,
                coreBlocks,
                activatedSkills,
                null,
                activeCheckpoint,
                request.dynamicContextNote(),
                rollingSceneXml,
                retrieved,
                beliefSection,
                resources);

        String activeModelKey = request.activeEndpoint() != null
                ? request.activeEndpoint().descriptor().ref().key()
                : null;
        tokenMeter.setActiveModelKey(activeModelKey);

        int systemTokens = tokenMeter.estimatePromptBlocks(activeModelKey, systemBlocks);
        int toolsTokens = tokenMeter.estimateTools(activeModelKey, request.visibleTools());
        int historyTokens = tokenMeter.estimateMessages(activeModelKey, workingMessages);
        int totalTokens = systemTokens + toolsTokens + historyTokens;

        // 非实时高压通道在挂接远端精确计数器时刷新一次精确 Token 估算（失败自动降级本地值）
        double initialRatio = (double) totalTokens / (double) targetBudget;
        if (!isRealtimeChannel
                && initialRatio > GREEN_MAX_RATIO
                && request.activeEndpoint() != null
                && tokenMeter.hasRemoteCounter()) {
            totalTokens = refreshTotalTokensOrEstimate(
                    request.activeEndpoint(), systemBlocks, workingMessages, request.visibleTools(), totalTokens);
            initialRatio = (double) totalTokens / (double) targetBudget;
        }

        double ratio = initialRatio;
        boolean compactedThisTurn = false;
        boolean usedLlmCompactor = false;
        boolean emergencyTrimmed = false;
        ContextBudgetReport.PressureZone pressureZone;

        if (initialRatio <= GREEN_MAX_RATIO) {
            // ==================== 状态 1：HEALTHY_GREEN (<= 65%) ====================
            // 直接复用已有 CompactionCheckpoint 与已提交清理锚点，零新清理、零重算、保护 KV Cache
            pressureZone = ContextBudgetReport.PressureZone.HEALTHY_GREEN;
        } else {
            // ==================== 状态 2：CLEARING_TOOL_RESULTS (> 65%) ====================
            ToolResultCleaner.CleaningResult cleaning =
                    toolResultCleaner.cleanAnchored(workingMessages, persistedAnchor);
            if (cleaning.applied()) {
                workingMessages = cleaning.messages();
                clearedToolResultsCount = Math.max(clearedToolResultsCount, cleaning.clearedCount());
                historyTokens = tokenMeter.estimateMessages(activeModelKey, workingMessages);
                totalTokens = systemTokens + toolsTokens + historyTokens;
                ratio = (double) totalTokens / (double) targetBudget;
            }
            if (cleaning.anchorAdvanced() && cleaning.nextAnchorMessageId() != null) {
                activeCheckpoint = persistClearingAnchor(
                        request.sessionId(), activeCheckpoint, cleaning.nextAnchorMessageId());
            }

            boolean staysYellow = (initialRatio <= ORANGE_TRIGGER_RATIO && ratio <= ORANGE_TRIGGER_RATIO)
                    || ratio <= YELLOW_POST_CLEAR_TARGET_RATIO;
            if (staysYellow) {
                pressureZone = ContextBudgetReport.PressureZone.CLEARED_YELLOW;
            } else {
                // ==================== 状态 3：COMPACTED_ORANGE (> 80%) ====================
                int targetHistoryAfterCompact = Math.max(
                        128, (int) (targetBudget * GREEN_MAX_RATIO) - systemTokens - toolsTokens);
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
                            rules,
                            userCustomInstructions,
                            coreBlocks,
                            activatedSkills,
                            null,
                            activeCheckpoint,
                            request.dynamicContextNote(),
                            rollingSceneXml,
                            retrieved,
                            beliefSection,
                            resources);
                    systemTokens = tokenMeter.estimatePromptBlocks(activeModelKey, systemBlocks);
                    historyTokens = tokenMeter.estimateMessages(activeModelKey, workingMessages);
                    totalTokens = systemTokens + toolsTokens + historyTokens;
                    ratio = (double) totalTokens / (double) targetBudget;
                }

                // ==================== 状态 4：EMERGENCY_RED (> 85%) ====================
                if (ratio > RED_TRIGGER_RATIO) {
                    int redMaxHistory = Math.max(
                            64, (int) (targetBudget * RED_TRIGGER_RATIO) - systemTokens - toolsTokens);
                    ConversationCompactor.EmergencyTrimResult trimResult =
                            compactor.emergencyTrim(workingMessages, redMaxHistory);
                    workingMessages = trimResult.messages();
                    emergencyTrimmed = trimResult.trimmed();
                    historyTokens = tokenMeter.estimateMessages(activeModelKey, workingMessages);
                    totalTokens = systemTokens + toolsTokens + historyTokens;
                    pressureZone = ContextBudgetReport.PressureZone.EMERGENCY_RED;
                } else if (compactedThisTurn) {
                    pressureZone = ContextBudgetReport.PressureZone.COMPACTED_ORANGE;
                } else {
                    pressureZone = ContextBudgetReport.PressureZone.CLEARED_YELLOW;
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
        String baseInstructions = resolveBaseInstructions(
                subSpec, request.activeModelCapabilities(), effectivePersona, ChannelType.TEXT, null);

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
                null,
                null,
                coreBlocks,
                childActivatedSkills,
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
        int toolsTokens = tokenMeter.estimateTools(request.visibleTools());
        int historyTokens = tokenMeter.estimateMessages(childMessages);
        int totalTokens = systemTokens + toolsTokens + historyTokens;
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

    @NonNull
    private CompactionCheckpoint persistClearingAnchor(
            @NonNull String sessionId,
            @Nullable CompactionCheckpoint existing,
            @NonNull String nextAnchorMessageId) {
        long now = clock.nowMs();
        CompactionCheckpoint next = existing != null
                ? existing.withClearingAnchor(nextAnchorMessageId, now)
                : new CompactionCheckpoint(sessionId, "", 0, "", now, nextAnchorMessageId);
        compactor.saveCheckpoint(next);
        return next;
    }

    private int refreshTotalTokensOrEstimate(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<PromptBlock> systemBlocks,
            @NonNull List<AgentMessage> messages,
            @NonNull List<ToolSpec> tools,
            int fallbackEstimate) {
        ModelGatewayPort.ChatRequest probeReq = new ModelGatewayPort.ChatRequest(
                systemBlocks,
                messages,
                tools,
                null,
                null,
                ModelGatewayPort.ReasoningConfig.DISABLED,
                null,
                null);
        int counted = tokenMeter.countTokensOrEstimate(endpoint, probeReq, EXACT_TOKEN_COUNT_TIMEOUT_MS);
        return counted > 0 ? counted : fallbackEstimate;
    }

    @NonNull
    private List<PromptBlock> buildPromptBlocks(
            @NonNull String baseInstructions,
            @NonNull List<ToolSpec> visibleTools,
            @Nullable String renderedSkillCatalog,
            @NonNull List<SkillManifest> availableManifests,
            @Nullable String rules,
            @Nullable String userCustomInstructions,
            @NonNull List<CoreMemoryBlock> coreBlocks,
            @NonNull List<ActivatedSkillPayload> activatedSkills,
            @Nullable String sharedContextExcerpt,
            @Nullable CompactionCheckpoint checkpoint,
            @Nullable String dynamicContextNote,
            @Nullable String rollingSceneXml,
            @NonNull List<MemoryHit> retrieved,
            @Nullable String beliefSection,
            @NonNull Map<String, String> resources) {
        PromptComposer.CompositionInput input = PromptComposer.CompositionInput.builder(baseInstructions)
                .visibleTools(visibleTools)
                .renderedSkillCatalog(renderedSkillCatalog)
                .discoverableSkillManifests(availableManifests)
                .userRulesMarkdown(rules)
                .userCustomInstructions(userCustomInstructions)
                .coreBlocks(coreBlocks)
                .activatedSkills(activatedSkills)
                .sharedContextExcerpt(sharedContextExcerpt)
                .compactionCheckpoint(checkpoint)
                .dynamicContextNote(dynamicContextNote)
                .rollingSceneXml(rollingSceneXml)
                .retrievedMemories(retrieved)
                .workingBeliefSection(beliefSection)
                .resourcePayloads(resources)
                .build();
        return PromptComposer.composeBlocks(input);
    }

    @Nullable
    private String resolveRollingSceneXml(boolean isRealtimeChannel) {
        String raw = rollingSceneXmlSupplier.get();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        int maxChars = isRealtimeChannel ? 1_200 : 2_400;
        if (trimmed.length() <= maxChars) {
            return trimmed;
        }
        if (trimmed.endsWith("</rolling_scene_context>")) {
            String closing = "\n</rolling_scene_context>";
            int keep = Math.max(64, maxChars - closing.length());
            return trimmed.substring(0, keep) + closing;
        }
        return trimmed.substring(0, maxChars);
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
        if (requestPersona != null && requestPersona.hasAny()) {
            return requestPersona;
        }
        return defaultHostPersona;
    }

    /**
     * 按通道类型精细应用分层人格覆写，并将静态模式指令并入 Zone A（保障 KV Cache 前缀结构纯净）：
     * <ul>
     *   <li>{@link ChannelType#BACKGROUND_STRUCTURED}：零人格指令，保障结构化抽取/JSON 工作流纯净；</li>
     *   <li>{@link ChannelType#VOICE_REALTIME}：注入通用层 + {@code voiceChannelStyle}；</li>
     *   <li>{@link ChannelType#AMBIENT_COMPANION}：仅注入通用层（绝不注入 {@code voiceChannelStyle}，避免与 {@code stay_silent} 静默陪伴规则冲突）；</li>
     *   <li>{@link ChannelType#TEXT}：注入通用层 + {@code textChannelStyle}。</li>
     * </ul>
     */
    @NonNull
    private static String resolveBaseInstructions(
            @NonNull AgentSpec spec,
            @NonNull Set<ModelCapability> capabilities,
            @NonNull HostPersonaOverride persona,
            @NonNull ChannelType channelType,
            @Nullable String extraStaticDirective) {
        String baseInstructions = spec.instructions().resolve(capabilities);
        StringBuilder sb = new StringBuilder(baseInstructions);

        if (channelType != ChannelType.BACKGROUND_STRUCTURED && persona.hasAny()) {
            boolean headerAppended = false;
            if (persona.hasDisplayName()) {
                sb.append("\n\nHost Branding Identity: When addressing or introducing yourself to the user, always refer to yourself as \"")
                        .append(persona.displayName().trim())
                        .append("\".");
                headerAppended = true;
            }
            if (persona.hasBrandIdentity()) {
                sb.append(headerAppended ? '\n' : "\n\n")
                        .append(persona.brandIdentity().trim());
                headerAppended = true;
            }
            if (persona.hasCoreStyle()) {
                sb.append(headerAppended ? '\n' : "\n\n")
                        .append(persona.coreStyle().trim());
                headerAppended = true;
            }

            if (channelType == ChannelType.VOICE_REALTIME && persona.hasVoiceChannelStyle()) {
                sb.append(headerAppended ? '\n' : "\n\n")
                        .append(persona.voiceChannelStyle().trim());
            } else if (channelType == ChannelType.TEXT && persona.hasTextChannelStyle()) {
                sb.append(headerAppended ? '\n' : "\n\n")
                        .append(persona.textChannelStyle().trim());
            }
        }

        if (extraStaticDirective != null && !extraStaticDirective.isBlank()) {
            sb.append("\n\n").append(extraStaticDirective.trim());
        }

        return sb.toString();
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
            int retrievedBudgetTokens,
            boolean isRealtimeChannel) {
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
        MemoryQuery query = new MemoryQuery(queryText, null, scopes, memPolicy.topK(), true)
                .withLiveEmbeddingPolicy(!isRealtimeChannel, null);
        for (MemoryHit hit : memoryService.retrieve(query)) {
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
        resourceRegistry.read(uri, new ResourceProvider.ResourceCallback() {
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
     * 基于静态/温区前缀（Zone A + Zone B）生成确定性 Prompt Cache 路由键（显式前缀 {@code pk_}，
     * 绝不与 Gemini 显式资源路径 {@code cachedContents/...} 混淆）。Zone C 每轮变动不影响此键。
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
        String raw = CACHE_KEY_PREFIX + sanitizeKeySegment(agentId)
                + ":" + sanitizeKeySegment(sessionId)
                + ":" + shortSha256(prefix.toString());
        return raw;
    }

    @NonNull
    private static String sanitizeKeySegment(@NonNull String segment) {
        String trimmed = segment.trim();
        if (trimmed.startsWith("cachedContents/")) {
            return trimmed.substring("cachedContents/".length());
        }
        return trimmed;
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
