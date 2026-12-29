package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.SkillApi;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillErrorCode;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.skill.SkillLifecycleState;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.spi.SkillSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 生产级 Skill Engine 核心实现（同时实现 {@link SkillPort} 与 {@link SkillApi}）：
 * <ul>
 *   <li>多根扫描与优先级仲裁（{@code HOST_DYNAMIC_NODE > HOST_WORKSPACE > USER_LOCAL > MCP_PROMPT_BRIDGE > AGENT_PLUGIN > BUILTIN_ASSETS}），
 *       保留被遮蔽技能的 {@link SkillLifecycleState#SHADOWED} 诊断记录；</li>
 *   <li>动态工具集合变更实时翻转 {@link SkillLifecycleState#UNAVAILABLE} <-> {@link SkillLifecycleState#AVAILABLE}；</li>
 *   <li>{@link SkillCompatibilityGuard} 统一约束 {@link #listAvailableForAgent} 与 {@link #activate} 的工具及模态兼容性；</li>
 *   <li>每会话按激活时间有序追加（{@link LinkedHashMap}），重复激活幂等且不破坏 Zone B Prompt Cache 顺序；</li>
 *   <li>基于 SHA-256 {@code contentHash} 的增量热重载：自动订阅动态源变更并仅对变更技能原地刷新激活正文。</li>
 * </ul>
 */
public final class SkillEngineImpl implements SkillPort, SkillApi {

    private static final String TAG = "SkillEngine";

    /** 结构化技能目录变更事件载荷（发布至 {@link TopicId#SYSTEM}）。 */
    public record CatalogChangedEvent(
            @NonNull String reason,
            int availableCount,
            int totalWinnerCount,
            @NonNull List<String> availableSkillNames,
            long timestampMs) {

        public CatalogChangedEvent {
            Objects.requireNonNull(reason, "reason");
            availableSkillNames = List.copyOf(Objects.requireNonNull(availableSkillNames, "availableSkillNames"));
        }
    }

    /** 单个 Agent 的技能可见性策略（允许白名单 + 显式禁用黑名单）。 */
    public record AgentSkillPolicy(
            @NonNull Set<String> allowedSkillNames,
            @NonNull Set<String> blockedSkillNames) {

        public static final AgentSkillPolicy ALLOW_ALL = new AgentSkillPolicy(Set.of(), Set.of());

        public AgentSkillPolicy {
            allowedSkillNames = Set.copyOf(Objects.requireNonNull(allowedSkillNames, "allowedSkillNames"));
            blockedSkillNames = Set.copyOf(Objects.requireNonNull(blockedSkillNames, "blockedSkillNames"));
        }

        public boolean isSkillPermitted(@NonNull String skillName) {
            if (blockedSkillNames.contains(skillName)) {
                return false;
            }
            return allowedSkillNames.isEmpty() || allowedSkillNames.contains(skillName);
        }
    }

    private record RegisteredSource(
            SkillSource source,
            long registrationSeq,
            AgentSubscription changeSubscription) {
    }

    private record IndexedCandidate(
            SkillManifest manifest,
            SkillSource source,
            long registrationSeq,
            List<String> warnings) {
    }

    private static final class WinnerEntry {
        final SkillManifest manifest;
        final SkillSource source;
        final List<String> warnings;
        SkillLifecycleState catalogState;
        Set<String> missingTools;
        @Nullable
        String diagnosticMessage;

        WinnerEntry(
                SkillManifest manifest,
                SkillSource source,
                List<String> warnings,
                SkillLifecycleState catalogState,
                Set<String> missingTools,
                @Nullable String diagnosticMessage) {
            this.manifest = manifest;
            this.source = source;
            this.warnings = warnings;
            this.catalogState = catalogState;
            this.missingTools = missingTools;
            this.diagnosticMessage = diagnosticMessage;
        }
    }

    private static final class SessionSkillState {
        ActivatedSkillPayload payload;
        boolean resourceLoaded;
        String contentHash;
        String sourceId;

        SessionSkillState(
                ActivatedSkillPayload payload,
                boolean resourceLoaded,
                String contentHash,
                String sourceId) {
            this.payload = payload;
            this.resourceLoaded = resourceLoaded;
            this.contentHash = contentHash;
            this.sourceId = sourceId;
        }
    }

    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private final AgentEventBus eventBus;
    private final int maxResourceBytes;

    private final Map<String, RegisteredSource> sources = new LinkedHashMap<>();
    private long nextRegistrationSeq = 0L;

    private final Set<String> disabledSkills = new HashSet<>();
    private final Map<String, AgentSkillPolicy> agentSkillPolicies = new HashMap<>();
    private Set<String> currentAvailableTools = Set.of();
    private Map<String, String> lastPublishedCatalogFingerprint = Map.of();

    private final Map<String, WinnerEntry> winnersByName = new TreeMap<>();
    private final List<SkillInspectionRecord> staticNonWinnerRecords = new ArrayList<>();
    private final Map<String, LinkedHashMap<String, SessionSkillState>> sessionActivations = new HashMap<>();

    public SkillEngineImpl() {
        this(System::currentTimeMillis, AgentLogger.SILENT, null, SkillResourceSandbox.DEFAULT_MAX_RESOURCE_BYTES);
    }

    public SkillEngineImpl(@NonNull AgentClock clock, @NonNull AgentLogger logger) {
        this(clock, logger, null, SkillResourceSandbox.DEFAULT_MAX_RESOURCE_BYTES);
    }

    public SkillEngineImpl(
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            int maxResourceBytes) {
        this(clock, logger, null, maxResourceBytes);
    }

    public SkillEngineImpl(
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus,
            int maxResourceBytes) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.eventBus = eventBus;
        this.maxResourceBytes = maxResourceBytes > 0
                ? maxResourceBytes
                : SkillResourceSandbox.DEFAULT_MAX_RESOURCE_BYTES;
    }

    /** 配置指定 Agent 的允许/禁用技能集合（空 {@code allowedSkillNames} 表示放行除黑名单外的全部技能）。 */
    public synchronized void setAgentSkillPolicy(
            @NonNull String agentId,
            @NonNull Set<String> allowedSkillNames,
            @NonNull Set<String> blockedSkillNames) {
        validateNonBlank(agentId, "agentId");
        Objects.requireNonNull(allowedSkillNames, "allowedSkillNames");
        Objects.requireNonNull(blockedSkillNames, "blockedSkillNames");
        if (allowedSkillNames.isEmpty() && blockedSkillNames.isEmpty()) {
            agentSkillPolicies.remove(agentId);
        } else {
            agentSkillPolicies.put(agentId, new AgentSkillPolicy(allowedSkillNames, blockedSkillNames));
        }
    }

    /** 清除指定 Agent 的技能策略限制。 */
    public synchronized void clearAgentSkillPolicy(@NonNull String agentId) {
        Objects.requireNonNull(agentId, "agentId");
        agentSkillPolicies.remove(agentId);
    }

    // -------------------------------------------------------------------------
    // SkillApi (Host Governance Surface)
    // -------------------------------------------------------------------------

    @NonNull
    @Override
    public AgentSubscription registerSource(@NonNull SkillSource source) {
        Objects.requireNonNull(source, "source");
        String sourceId = source.sourceId();
        AgentSubscription changeSub = source.onChanged(() -> reloadAllWithReason("source_changed:" + sourceId));
        RegisteredSource prev;
        CatalogChangedEvent pendingEvent;
        synchronized (this) {
            long seq = ++nextRegistrationSeq;
            prev = sources.put(sourceId, new RegisteredSource(source, seq, changeSub));
            pendingEvent = reloadAllLocked("register_source:" + sourceId);
        }
        if (prev != null) {
            prev.changeSubscription().cancel();
        }
        publishCatalogEventIfNeeded(pendingEvent);
        return () -> {
            RegisteredSource removed = null;
            CatalogChangedEvent unregisterEvent = null;
            synchronized (SkillEngineImpl.this) {
                RegisteredSource current = sources.get(sourceId);
                if (current != null && current.source() == source) {
                    removed = sources.remove(sourceId);
                    unregisterEvent = reloadAllLocked("unregister_source:" + sourceId);
                }
            }
            if (removed != null) {
                removed.changeSubscription().cancel();
                publishCatalogEventIfNeeded(unregisterEvent);
            } else {
                changeSub.cancel();
            }
        };
    }

    @Override
    public void unregisterSource(@NonNull String sourceId) {
        Objects.requireNonNull(sourceId, "sourceId");
        RegisteredSource removed;
        CatalogChangedEvent pendingEvent = null;
        synchronized (this) {
            removed = sources.remove(sourceId);
            if (removed != null) {
                pendingEvent = reloadAllLocked("unregister_source:" + sourceId);
            }
        }
        if (removed != null) {
            removed.changeSubscription().cancel();
            publishCatalogEventIfNeeded(pendingEvent);
        }
    }

    @Override
    public void reloadAll() {
        reloadAllWithReason("reload_all");
    }

    private void reloadAllWithReason(@NonNull String reason) {
        CatalogChangedEvent event;
        synchronized (this) {
            event = reloadAllLocked(reason);
        }
        publishCatalogEventIfNeeded(event);
    }

    @Nullable
    private CatalogChangedEvent reloadAllLocked(@NonNull String reason) {
        Map<String, String> previousHashes = new HashMap<>(winnersByName.size());
        for (Map.Entry<String, WinnerEntry> entry : winnersByName.entrySet()) {
            previousHashes.put(entry.getKey(), entry.getValue().manifest.contentHash());
        }

        List<SkillInspectionRecord> invalidRecords = new ArrayList<>();
        Map<String, List<IndexedCandidate>> groupedCandidates = new TreeMap<>();

        for (RegisteredSource registered : sources.values()) {
            SkillSource source = registered.source();
            List<SkillSource.SkillEntryHandle> handles;
            try {
                handles = source.scan();
            } catch (RuntimeException ex) {
                logger.e(TAG, "SkillSource scan failed for sourceId=" + source.sourceId(), ex);
                continue;
            }
            if (handles == null) {
                continue;
            }
            for (SkillSource.SkillEntryHandle handle : handles) {
                if (handle == null) {
                    continue;
                }
                SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(handle.rawSkillMarkdown());
                if (!parsed.success() || parsed.document() == null) {
                    String err = parsed.errorMessage() != null ? parsed.errorMessage() : "Malformed SKILL.md";
                    invalidRecords.add(new SkillInspectionRecord(
                            handle.entryId(),
                            source.sourceId(),
                            source.priority(),
                            null,
                            SkillLifecycleState.INVALID,
                            err,
                            null,
                            Set.of(),
                            List.of()));
                    logger.w(TAG, "Invalid skill '" + handle.entryId() + "' from "
                            + source.sourceId() + ": " + err);
                    continue;
                }

                SkillMarkdownParser.ParsedSkillDocument doc = parsed.document();
                SkillSchemaValidator.ValidationResult validation =
                        SkillSchemaValidator.validate(doc, handle.entryId(), handle.resourcePaths());
                if (!validation.valid()) {
                    String err = validation.errorMessage() != null
                            ? validation.errorMessage()
                            : "Skill schema validation failed";
                    String reportedName = (doc.name() != null && !doc.name().isBlank())
                            ? doc.name().trim()
                            : handle.entryId();
                    invalidRecords.add(new SkillInspectionRecord(
                            reportedName,
                            source.sourceId(),
                            source.priority(),
                            null,
                            SkillLifecycleState.INVALID,
                            err,
                            null,
                            Set.of(),
                            validation.warnings()));
                    logger.w(TAG, "Schema rejected skill '" + reportedName + "' from "
                            + source.sourceId() + ": " + err);
                    continue;
                }

                for (String warning : validation.warnings()) {
                    logger.w(TAG, "[" + source.sourceId() + "] " + warning);
                }

                SkillManifest manifest = new SkillManifest(
                        Objects.requireNonNull(doc.name()).trim(),
                        Objects.requireNonNull(doc.description()).trim(),
                        validation.normalizedVersion(),
                        doc.license(),
                        source.sourceId(),
                        source.priority(),
                        validation.requiredTools(),
                        validation.allowedModalities(),
                        validation.tags(),
                        validation.sanitizedResourcePaths(),
                        doc.contentHash());

                groupedCandidates
                        .computeIfAbsent(manifest.name(), k -> new ArrayList<>())
                        .add(new IndexedCandidate(manifest, source, registered.registrationSeq(), validation.warnings()));
            }
        }

        winnersByName.clear();
        staticNonWinnerRecords.clear();
        staticNonWinnerRecords.addAll(invalidRecords);

        Comparator<IndexedCandidate> precedenceOrder = Comparator
                .comparingInt((IndexedCandidate c) -> c.manifest().sourcePriority().rank())
                .thenComparingLong(IndexedCandidate::registrationSeq)
                .reversed();

        int hotReloadedCount = 0;
        for (Map.Entry<String, List<IndexedCandidate>> group : groupedCandidates.entrySet()) {
            List<IndexedCandidate> candidates = group.getValue();
            candidates.sort(precedenceOrder);

            IndexedCandidate winner = candidates.get(0);
            WinnerEntry winnerEntry = evaluateWinner(winner);
            winnersByName.put(winner.manifest().name(), winnerEntry);

            String prevHash = previousHashes.get(winner.manifest().name());
            if (prevHash != null && !prevHash.equals(winner.manifest().contentHash())) {
                hotReloadedCount++;
                logger.i(TAG, "Detected SKILL.md contentHash change for '" + winner.manifest().name()
                        + "' (" + prevHash.substring(0, Math.min(8, prevHash.length()))
                        + " -> " + winner.manifest().contentHash().substring(0, Math.min(8, winner.manifest().contentHash().length())) + ")");
            }

            for (int i = 1; i < candidates.size(); i++) {
                IndexedCandidate shadowed = candidates.get(i);
                String diag = "Shadowed by higher-priority source '" + winner.manifest().sourceId()
                        + "' (" + winner.manifest().sourcePriority() + ")";
                staticNonWinnerRecords.add(new SkillInspectionRecord(
                        shadowed.manifest().name(),
                        shadowed.manifest().sourceId(),
                        shadowed.manifest().sourcePriority(),
                        shadowed.manifest(),
                        SkillLifecycleState.SHADOWED,
                        diag,
                        winner.manifest().sourceId(),
                        Set.of(),
                        shadowed.warnings()));
            }
        }

        reconcileActiveSessionsAfterCatalogChange();
        if (hotReloadedCount > 0) {
            logger.i(TAG, "Hot-reloaded " + hotReloadedCount + " modified skill(s)");
        }
        return buildCatalogChangedEventIfChangedLocked(reason);
    }

    @NonNull
    @Override
    public synchronized List<SkillInspectionRecord> listAllInspections() {
        List<SkillInspectionRecord> out = new ArrayList<>(winnersByName.size() + staticNonWinnerRecords.size());
        for (WinnerEntry winner : winnersByName.values()) {
            SkillLifecycleState effectiveState = resolveEffectiveInspectionState(winner);
            out.add(new SkillInspectionRecord(
                    winner.manifest.name(),
                    winner.manifest.sourceId(),
                    winner.manifest.sourcePriority(),
                    winner.manifest,
                    effectiveState,
                    winner.diagnosticMessage,
                    null,
                    winner.missingTools,
                    winner.warnings));
        }
        out.addAll(staticNonWinnerRecords);
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<SkillManifest> listAvailable() {
        List<SkillManifest> out = new ArrayList<>();
        for (WinnerEntry winner : winnersByName.values()) {
            if (winner.catalogState.isDiscoverable()) {
                out.add(winner.manifest);
            }
        }
        return List.copyOf(out);
    }

    @Override
    public void enableSkill(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        CatalogChangedEvent event = null;
        synchronized (this) {
            if (disabledSkills.remove(skillName)) {
                reevaluateAllWinners();
                event = buildCatalogChangedEventIfChangedLocked("enable_skill:" + skillName);
            }
        }
        publishCatalogEventIfNeeded(event);
    }

    @Override
    public void disableSkill(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        CatalogChangedEvent event = null;
        synchronized (this) {
            if (disabledSkills.add(skillName)) {
                reevaluateAllWinners();
                evictSkillFromAllSessions(skillName);
                event = buildCatalogChangedEventIfChangedLocked("disable_skill:" + skillName);
            }
        }
        publishCatalogEventIfNeeded(event);
    }

    // -------------------------------------------------------------------------
    // SkillPort (Runtime & Built-in Tool Contract)
    // -------------------------------------------------------------------------

    @NonNull
    @Override
    public synchronized List<SkillManifest> listAvailableForAgent(
            @NonNull String agentId,
            @NonNull Set<String> availableTools) {
        return listAvailableForAgent(agentId, availableTools, Set.of());
    }

    @NonNull
    @Override
    public synchronized List<SkillManifest> listAvailableForAgent(
            @NonNull String agentId,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> supportedModalities) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(availableTools, "availableTools");
        Objects.requireNonNull(supportedModalities, "supportedModalities");
        AgentSkillPolicy policy = agentSkillPolicies.getOrDefault(agentId, AgentSkillPolicy.ALLOW_ALL);
        List<SkillManifest> out = new ArrayList<>();
        for (WinnerEntry winner : winnersByName.values()) {
            String name = winner.manifest.name();
            if (disabledSkills.contains(name) || !policy.isSkillPermitted(name)) {
                continue;
            }
            if (SkillCompatibilityGuard.evaluate(winner.manifest, availableTools, supportedModalities).compatible()) {
                out.add(winner.manifest);
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public String renderLevel1CatalogPrompt(@NonNull List<SkillManifest> availableSkills) {
        Objects.requireNonNull(availableSkills, "availableSkills");
        if (availableSkills.isEmpty()) {
            return "";
        }
        List<SkillManifest> sorted = new ArrayList<>(availableSkills);
        sorted.sort(Comparator.comparing(SkillManifest::name));

        StringBuilder sb = new StringBuilder(256 + sorted.size() * 96);
        sb.append("<available_skills>\n");
        sb.append("When a user's request matches one of the skills below, call `activate_skill(skill_name)` ")
                .append("to load its full instructions before following it. ")
                .append("Use `read_skill_resource(skill_name, relative_path)` for referenced files and ")
                .append("`deactivate_skill(skill_name)` when finished.\n");
        for (SkillManifest manifest : sorted) {
            sb.append("- name: ").append(sanitizePromptText(manifest.name())).append('\n');
            sb.append("  description: ").append(sanitizePromptText(manifest.description())).append('\n');
        }
        sb.append("</available_skills>");
        return sb.toString();
    }

    @NonNull
    @Override
    public synchronized ActivatedSkillPayload activate(
            @NonNull String sessionId,
            @NonNull String skillName) {
        return activateInternal(sessionId, null, skillName, currentAvailableTools, Set.of(), false);
    }

    @NonNull
    @Override
    public synchronized ActivatedSkillPayload activateForAgent(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String skillName) {
        Objects.requireNonNull(agentId, "agentId");
        return activateInternal(sessionId, agentId, skillName, currentAvailableTools, Set.of(), false);
    }

    @NonNull
    @Override
    public synchronized ActivatedSkillPayload activate(
            @NonNull String sessionId,
            @NonNull String skillName,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> activeModalities) {
        Objects.requireNonNull(availableTools, "availableTools");
        Objects.requireNonNull(activeModalities, "activeModalities");
        return activateInternal(sessionId, null, skillName, availableTools, activeModalities, true);
    }

    @NonNull
    @Override
    public synchronized ActivatedSkillPayload activate(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String skillName,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> activeModalities) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(availableTools, "availableTools");
        Objects.requireNonNull(activeModalities, "activeModalities");
        return activateInternal(sessionId, agentId, skillName, availableTools, activeModalities, true);
    }

    @NonNull
    private ActivatedSkillPayload activateInternal(
            @NonNull String sessionId,
            @Nullable String agentId,
            @NonNull String skillName,
            @NonNull Set<String> visibleToolsForAgent,
            @NonNull Set<Modality> activeModalities,
            boolean enforceAgentGuard) {
        validateNonBlank(sessionId, "sessionId");
        validateNonBlank(skillName, "skillName");

        WinnerEntry winner = winnersByName.get(skillName);
        if (winner == null) {
            throw new SkillException(
                    SkillErrorCode.SKILL_NOT_FOUND,
                    "Skill not found: " + skillName);
        }
        if (winner.catalogState == SkillLifecycleState.DISABLED) {
            throw new SkillException(
                    SkillErrorCode.SKILL_DISABLED,
                    "Skill is disabled: " + skillName);
        }
        if (agentId != null && !agentId.isBlank()) {
            AgentSkillPolicy policy = agentSkillPolicies.getOrDefault(agentId, AgentSkillPolicy.ALLOW_ALL);
            if (!policy.isSkillPermitted(skillName)) {
                throw new SkillException(
                        SkillErrorCode.SKILL_UNAVAILABLE,
                        "Skill '" + skillName + "' is not permitted for agent '" + agentId + "'");
            }
        }
        if (enforceAgentGuard) {
            SkillCompatibilityGuard.CompatibilityResult compat =
                    SkillCompatibilityGuard.evaluate(winner.manifest, visibleToolsForAgent, activeModalities);
            if (!compat.compatible()) {
                throw new SkillException(
                        SkillErrorCode.SKILL_UNAVAILABLE,
                        "Skill '" + skillName + "' is incompatible for agent: " + compat.reason());
            }
        } else if (winner.catalogState == SkillLifecycleState.UNAVAILABLE) {
            throw new SkillException(
                    SkillErrorCode.SKILL_UNAVAILABLE,
                    "Skill '" + skillName + "' is unavailable; missing required tools: " + winner.missingTools);
        } else {
            SkillCompatibilityGuard.CompatibilityResult compat =
                    SkillCompatibilityGuard.evaluate(winner.manifest, currentAvailableTools, activeModalities);
            if (!compat.compatible()) {
                throw new SkillException(
                        SkillErrorCode.SKILL_UNAVAILABLE,
                        "Skill '" + skillName + "' is unavailable: " + compat.reason());
            }
        }

        LinkedHashMap<String, SessionSkillState> sessionMap =
                sessionActivations.computeIfAbsent(sessionId, k -> new LinkedHashMap<>());

        // 幂等保序：重复激活直接返回既有载荷，绝不破坏 LinkedHashMap 插入顺序
        SessionSkillState existing = sessionMap.get(skillName);
        if (existing != null) {
            return existing.payload;
        }

        String body = winner.source.loadBody(skillName);
        if (body == null) {
            throw new SkillException(
                    SkillErrorCode.BODY_LOAD_FAILED,
                    "Failed to load Level 2 body for skill '" + skillName + "' from source '"
                            + winner.manifest.sourceId() + "'");
        }

        ActivatedSkillPayload payload = new ActivatedSkillPayload(
                winner.manifest.name(),
                winner.manifest.version(),
                body,
                winner.manifest.resourcePaths(),
                clock.nowMs());
        sessionMap.put(skillName, new SessionSkillState(
                payload,
                false,
                winner.manifest.contentHash(),
                winner.manifest.sourceId()));
        return payload;
    }

    @Override
    public synchronized boolean deactivate(
            @NonNull String sessionId,
            @NonNull String skillName) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(skillName, "skillName");
        LinkedHashMap<String, SessionSkillState> sessionMap = sessionActivations.get(sessionId);
        if (sessionMap == null) {
            return false;
        }
        SessionSkillState removed = sessionMap.remove(skillName);
        if (sessionMap.isEmpty()) {
            sessionActivations.remove(sessionId);
        }
        return removed != null;
    }

    @NonNull
    @Override
    public synchronized SkillResourcePayload readResource(
            @NonNull String sessionId,
            @NonNull String skillName,
            @NonNull String relativePath) {
        validateNonBlank(sessionId, "sessionId");
        validateNonBlank(skillName, "skillName");

        // 第一防线：入口处立即做路径沙箱校验
        String normalizedPath = SkillResourceSandbox.normalizeAndValidate(relativePath);

        WinnerEntry winner = winnersByName.get(skillName);
        if (winner == null) {
            throw new SkillException(
                    SkillErrorCode.SKILL_NOT_FOUND,
                    "Skill not found: " + skillName);
        }
        if (winner.catalogState == SkillLifecycleState.DISABLED) {
            throw new SkillException(
                    SkillErrorCode.SKILL_DISABLED,
                    "Skill is disabled: " + skillName);
        }
        if (winner.catalogState == SkillLifecycleState.UNAVAILABLE) {
            throw new SkillException(
                    SkillErrorCode.SKILL_UNAVAILABLE,
                    "Skill '" + skillName + "' is unavailable; missing required tools: " + winner.missingTools);
        }

        LinkedHashMap<String, SessionSkillState> sessionMap = sessionActivations.get(sessionId);
        SessionSkillState sessionState = sessionMap != null ? sessionMap.get(skillName) : null;
        if (sessionState == null) {
            throw new SkillException(
                    SkillErrorCode.SKILL_NOT_ACTIVATED,
                    "Skill '" + skillName + "' must be activated in session '" + sessionId
                            + "' before reading resources");
        }

        byte[] rawBytes = winner.source.loadResource(skillName, normalizedPath);
        if (rawBytes == null) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_NOT_FOUND,
                    "Resource '" + normalizedPath + "' not found in skill '" + skillName + "'");
        }

        SkillResourcePayload payload = SkillResourceSandbox.buildResourcePayload(
                skillName,
                normalizedPath,
                rawBytes,
                maxResourceBytes);
        sessionState.resourceLoaded = true;
        return payload;
    }

    @NonNull
    @Override
    public synchronized List<ActivatedSkillPayload> listActivatedInSession(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        LinkedHashMap<String, SessionSkillState> sessionMap = sessionActivations.get(sessionId);
        if (sessionMap == null || sessionMap.isEmpty()) {
            return List.of();
        }
        List<ActivatedSkillPayload> out = new ArrayList<>(sessionMap.size());
        for (SessionSkillState state : sessionMap.values()) {
            out.add(state.payload);
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized boolean isActivatedInSession(@NonNull String sessionId, @NonNull String skillName) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(skillName, "skillName");
        LinkedHashMap<String, SessionSkillState> sessionMap = sessionActivations.get(sessionId);
        return sessionMap != null && sessionMap.containsKey(skillName);
    }

    @Override
    public synchronized void clearSession(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        sessionActivations.remove(sessionId);
    }

    @Override
    public void onAvailableToolsChanged(@NonNull Set<String> availableToolNames) {
        Objects.requireNonNull(availableToolNames, "availableToolNames");
        CatalogChangedEvent event;
        synchronized (this) {
            this.currentAvailableTools = Set.copyOf(availableToolNames);
            reevaluateAllWinners();
            reconcileActiveSessionsAfterCatalogChange();
            event = buildCatalogChangedEventIfChangedLocked("available_tools_changed");
        }
        publishCatalogEventIfNeeded(event);
    }

    // -------------------------------------------------------------------------
    // Internal State Transitions & Hot-Reload Reconciliation
    // -------------------------------------------------------------------------

    @NonNull
    private WinnerEntry evaluateWinner(@NonNull IndexedCandidate candidate) {
        SkillManifest manifest = candidate.manifest();
        Set<String> missingTools = computeMissingTools(manifest);
        SkillLifecycleState state;
        String diagnostic;

        if (disabledSkills.contains(manifest.name())) {
            state = SkillLifecycleState.DISABLED;
            diagnostic = "Skill is explicitly disabled";
        } else if (!missingTools.isEmpty()) {
            state = SkillLifecycleState.UNAVAILABLE;
            diagnostic = "Missing required tools: " + missingTools;
        } else {
            state = SkillLifecycleState.AVAILABLE;
            diagnostic = null;
        }
        return new WinnerEntry(
                manifest,
                candidate.source(),
                candidate.warnings(),
                state,
                missingTools,
                diagnostic);
    }

    private void reevaluateAllWinners() {
        for (WinnerEntry winner : winnersByName.values()) {
            Set<String> missingTools = computeMissingTools(winner.manifest);
            winner.missingTools = missingTools;
            if (disabledSkills.contains(winner.manifest.name())) {
                winner.catalogState = SkillLifecycleState.DISABLED;
                winner.diagnosticMessage = "Skill is explicitly disabled";
            } else if (!missingTools.isEmpty()) {
                winner.catalogState = SkillLifecycleState.UNAVAILABLE;
                winner.diagnosticMessage = "Missing required tools: " + missingTools;
            } else {
                winner.catalogState = SkillLifecycleState.AVAILABLE;
                winner.diagnosticMessage = null;
            }
        }
    }

    private void reconcileActiveSessionsAfterCatalogChange() {
        List<String> emptySessions = new ArrayList<>();
        for (Map.Entry<String, LinkedHashMap<String, SessionSkillState>> sessionEntry : sessionActivations.entrySet()) {
            LinkedHashMap<String, SessionSkillState> activeMap = sessionEntry.getValue();
            List<String> toEvict = new ArrayList<>();

            for (Map.Entry<String, SessionSkillState> skillEntry : activeMap.entrySet()) {
                String skillName = skillEntry.getKey();
                SessionSkillState state = skillEntry.getValue();
                WinnerEntry winner = winnersByName.get(skillName);

                if (winner == null || !winner.catalogState.isDiscoverable()) {
                    toEvict.add(skillName);
                    continue;
                }

                // 哈希变更或胜出源切换时原地刷新正文（严格保持 LinkedHashMap 激活顺序）
                boolean hashChanged = !winner.manifest.contentHash().equals(state.contentHash);
                boolean sourceChanged = !winner.manifest.sourceId().equals(state.sourceId);
                if (hashChanged || sourceChanged) {
                    String refreshedBody = winner.source.loadBody(skillName);
                    if (refreshedBody == null) {
                        toEvict.add(skillName);
                        continue;
                    }
                    state.payload = new ActivatedSkillPayload(
                            winner.manifest.name(),
                            winner.manifest.version(),
                            refreshedBody,
                            winner.manifest.resourcePaths(),
                            state.payload.activatedAtMs());
                    state.contentHash = winner.manifest.contentHash();
                    state.sourceId = winner.manifest.sourceId();
                }
            }

            for (String removed : toEvict) {
                activeMap.remove(removed);
            }
            if (activeMap.isEmpty()) {
                emptySessions.add(sessionEntry.getKey());
            }
        }
        for (String sessionId : emptySessions) {
            sessionActivations.remove(sessionId);
        }
    }

    private void evictSkillFromAllSessions(@NonNull String skillName) {
        List<String> emptySessions = new ArrayList<>();
        for (Map.Entry<String, LinkedHashMap<String, SessionSkillState>> entry : sessionActivations.entrySet()) {
            entry.getValue().remove(skillName);
            if (entry.getValue().isEmpty()) {
                emptySessions.add(entry.getKey());
            }
        }
        for (String sessionId : emptySessions) {
            sessionActivations.remove(sessionId);
        }
    }

    @NonNull
    private Set<String> computeMissingTools(@NonNull SkillManifest manifest) {
        if (manifest.requiredTools().isEmpty()) {
            return Set.of();
        }
        Set<String> missing = new LinkedHashSet<>();
        for (String tool : manifest.requiredTools()) {
            if (!currentAvailableTools.contains(tool)) {
                missing.add(tool);
            }
        }
        return Set.copyOf(missing);
    }

    @NonNull
    private SkillLifecycleState resolveEffectiveInspectionState(@NonNull WinnerEntry winner) {
        if (winner.catalogState != SkillLifecycleState.AVAILABLE) {
            return winner.catalogState;
        }
        boolean activeInAnySession = false;
        for (LinkedHashMap<String, SessionSkillState> sessionMap : sessionActivations.values()) {
            SessionSkillState state = sessionMap.get(winner.manifest.name());
            if (state != null) {
                if (state.resourceLoaded) {
                    return SkillLifecycleState.RESOURCE_LOADED;
                }
                activeInAnySession = true;
            }
        }
        return activeInAnySession ? SkillLifecycleState.ACTIVATED : SkillLifecycleState.AVAILABLE;
    }

    @Nullable
    private CatalogChangedEvent buildCatalogChangedEventIfChangedLocked(@NonNull String reason) {
        Map<String, String> currentFingerprint = new TreeMap<>();
        List<String> availableNames = new ArrayList<>();
        for (WinnerEntry winner : winnersByName.values()) {
            String name = winner.manifest.name();
            currentFingerprint.put(
                    name,
                    winner.catalogState.name()
                            + "|" + winner.manifest.sourceId()
                            + "|" + winner.manifest.contentHash());
            if (winner.catalogState.isDiscoverable()) {
                availableNames.add(name);
            }
        }
        if (currentFingerprint.equals(lastPublishedCatalogFingerprint)) {
            return null;
        }
        lastPublishedCatalogFingerprint = currentFingerprint;
        return new CatalogChangedEvent(
                reason,
                availableNames.size(),
                winnersByName.size(),
                availableNames,
                clock.nowMs());
    }

    private void publishCatalogEventIfNeeded(@Nullable CatalogChangedEvent event) {
        if (event == null || eventBus == null) {
            return;
        }
        eventBus.publish(new EventEnvelope<>(
                UUID.randomUUID().toString(),
                "skill-catalog",
                TopicId.SYSTEM,
                null,
                "skill.engine",
                event.timestampMs(),
                event));
    }

    @NonNull
    private static String sanitizePromptText(@NonNull String raw) {
        return raw.replace("\r", " ")
                .replace("\n", " ")
                .replaceAll("\\s+", " ")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .trim();
    }

    private static void validateNonBlank(@NonNull String value, @NonNull String fieldName) {
        Objects.requireNonNull(value, fieldName);
        if (value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
    }
}
