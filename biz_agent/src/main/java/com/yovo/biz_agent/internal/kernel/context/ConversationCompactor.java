package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 双轨持久化增量上下文压缩引擎（Incremental Compaction + Monotonic Checkpoint + Atomic Emergency Trim）：
 * <ol>
 *   <li><b>单调检查点保护</b>：正常绿区（≤65%）与黄区（≤80%）通过 {@link #applyCheckpoint} 直接复用已有
 *       {@link CompactionCheckpoint} 并跳过 {@code upToMessageId} 之前的历史，零重算、零击穿 KV Cache；</li>
 *   <li><b>橙区双轨增量压缩</b>：超限（&gt;80%）时按完整 {@link AtomicTurnGroup} 切出最老若干回合，优先调用可选的
 *       {@link LlmSummaryInvoker}（轻量 COMPACTOR 模型）生成结构化摘要（{@code Goal / Decisions / OpenTasks / KeyFacts / Artifacts}），
 *       离线/异常/未配置时自动降级为高质量结构化启发式摘要，并将新检查点原子落盘；
 *       若仅剩单个超长回合组，则优先将组内最老的大型工具输出卸载至 {@link ArtifactSpillPort} 或安全压缩为摘要占位符；</li>
 *   <li><b>红区原子组安全裁剪</b>：极端超限（&gt;85%）时严格按 {@link AtomicTurnGroup} 整组（或组内成对工具单元）
 *       丢弃最老消息，绝对保证 {@code assistant(tool_calls)} 与对应 {@code tool_results} 永不被拆散。</li>
 * </ol>
 */
public final class ConversationCompactor {

    static final int VERBATIM_RECENT_GROUPS = 3;
    static final int STALE_TOOL_OUTPUT_CHAR_LIMIT = 600;
    public static final int MAX_COMPACTION_SUMMARY_CHARS = 2_400;
    private static final int COMPACT_STATIC_SUMMARY_CHARS = 1_200;
    private static final int SINGLE_GROUP_OFFLOAD_MIN_CHARS = 400;

    /** 可选轻量 COMPACTOR 模型调用钩子。 */
    @FunctionalInterface
    public interface LlmSummaryInvoker {
        @Nullable
        String summarize(
                @NonNull String sessionId,
                @Nullable String previousSummary,
                @NonNull List<AgentMessage> turnsToCompact,
                int maxSummaryChars) throws Exception;
    }

    /** 基于已有检查点对完整历史切片后的结果（零重算）。 */
    public record CheckpointSlice(
            @NonNull List<AgentMessage> activeMessages,
            @Nullable CompactionCheckpoint checkpoint,
            int skippedMessageCount) {
        public CheckpointSlice {
            activeMessages = List.copyOf(Objects.requireNonNull(activeMessages, "activeMessages"));
            skippedMessageCount = Math.max(0, skippedMessageCount);
        }
    }

    /** 橙区增量压缩结果。 */
    public record IncrementalCompactionResult(
            @NonNull List<AgentMessage> remainingMessages,
            @Nullable CompactionCheckpoint checkpoint,
            int compactedGroupCount,
            boolean compacted,
            boolean usedLlm) {
        public IncrementalCompactionResult {
            remainingMessages = List.copyOf(Objects.requireNonNull(remainingMessages, "remainingMessages"));
            compactedGroupCount = Math.max(0, compactedGroupCount);
        }
    }

    /** 红区紧急裁剪结果。 */
    public record EmergencyTrimResult(
            @NonNull List<AgentMessage> messages,
            int droppedGroupCount,
            boolean trimmed) {
        public EmergencyTrimResult {
            messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
            droppedGroupCount = Math.max(0, droppedGroupCount);
        }
    }

    /** 向后兼容旧静态压缩返回类型。 */
    public record CompactedHistory(
            @NonNull List<AgentMessage> keptMessages,
            @Nullable String rollingSummary,
            int evictedGroupCount,
            int prunedToolOutputs) {
    }

    private final CompactionCheckpointStore checkpointStore;
    private final CalibratedTokenMeter tokenMeter;
    @Nullable
    private final LlmSummaryInvoker llmSummaryInvoker;
    @Nullable
    private final ArtifactSpillPort spillPort;
    private final AgentClock clock;
    private final int maxSummaryChars;

    public ConversationCompactor(
            @NonNull CompactionCheckpointStore checkpointStore,
            @NonNull CalibratedTokenMeter tokenMeter,
            @Nullable LlmSummaryInvoker llmSummaryInvoker,
            @NonNull AgentClock clock) {
        this(checkpointStore, tokenMeter, llmSummaryInvoker, null, clock, MAX_COMPACTION_SUMMARY_CHARS);
    }

    public ConversationCompactor(
            @NonNull CompactionCheckpointStore checkpointStore,
            @NonNull CalibratedTokenMeter tokenMeter,
            @Nullable LlmSummaryInvoker llmSummaryInvoker,
            @NonNull AgentClock clock,
            int maxSummaryChars) {
        this(checkpointStore, tokenMeter, llmSummaryInvoker, null, clock, maxSummaryChars);
    }

    public ConversationCompactor(
            @NonNull CompactionCheckpointStore checkpointStore,
            @NonNull CalibratedTokenMeter tokenMeter,
            @Nullable LlmSummaryInvoker llmSummaryInvoker,
            @Nullable ArtifactSpillPort spillPort,
            @NonNull AgentClock clock,
            int maxSummaryChars) {
        this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
        this.tokenMeter = Objects.requireNonNull(tokenMeter, "tokenMeter");
        this.llmSummaryInvoker = llmSummaryInvoker;
        this.spillPort = spillPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxSummaryChars = Math.max(400, maxSummaryChars);
    }

    @Nullable
    public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
        return checkpointStore.load(sessionId);
    }

    public void saveCheckpoint(@NonNull CompactionCheckpoint checkpoint) {
        checkpointStore.save(Objects.requireNonNull(checkpoint, "checkpoint"));
    }

    public void clearSession(@NonNull String sessionId) {
        checkpointStore.delete(sessionId);
    }

    /**
     * 复用会话已持久化的 {@link CompactionCheckpoint}，跳过 {@code upToMessageId} 及其所属原子回合组之前的所有消息。
     * 若检查点仅包含工具清理锚点（尚无压缩摘要），则完整保留活跃历史并携带检查点返回。
     */
    @NonNull
    public CheckpointSlice applyCheckpoint(
            @NonNull String sessionId,
            @NonNull List<AgentMessage> fullHistory) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(fullHistory, "fullHistory");
        CompactionCheckpoint existing = checkpointStore.load(sessionId);
        if (existing == null || !existing.hasCompactedSummary() || fullHistory.isEmpty()) {
            return new CheckpointSlice(fullHistory, existing, 0);
        }

        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(fullHistory);
        int matchedGroupIndex = -1;
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).containsMessageId(existing.upToMessageId())) {
                matchedGroupIndex = i;
                break;
            }
        }
        if (matchedGroupIndex < 0) {
            // 历史已被外部截断至检查点之后：保留已有检查点与当前全部活跃消息
            return new CheckpointSlice(fullHistory, existing, 0);
        }

        int skipped = 0;
        for (int i = 0; i <= matchedGroupIndex; i++) {
            skipped += groups.get(i).messages().size();
        }
        List<AgentMessage> active = matchedGroupIndex + 1 < groups.size()
                ? AtomicTurnGroup.flatten(groups.subList(matchedGroupIndex + 1, groups.size()))
                : List.of();
        return new CheckpointSlice(active, existing, skipped);
    }

    /**
     * 橙区增量压缩：
     * <ul>
     *   <li>多回合场景：按完整 {@link AtomicTurnGroup} 切出最老若干回合，双轨生成结构化增量摘要并原子落盘；</li>
     *   <li>单回合超限场景：将组内最老的大型工具输出卸载至 {@link ArtifactSpillPort} 或安全裁剪为摘要占位符，
     *       避免单组溢出时什么都不做直接跌入无信息损失保护的红线。</li>
     * </ul>
     */
    @NonNull
    public IncrementalCompactionResult compactIncremental(
            @NonNull String sessionId,
            @NonNull List<AgentMessage> activeMessages,
            @Nullable CompactionCheckpoint existingCheckpoint,
            int targetHistoryBudgetTokens) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeMessages, "activeMessages");
        if (activeMessages.isEmpty()) {
            return new IncrementalCompactionResult(List.of(), existingCheckpoint, 0, false, false);
        }

        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(activeMessages);
        int totalGroups = groups.size();
        int budget = Math.max(64, targetHistoryBudgetTokens);
        if (totalGroups <= 1) {
            int currentTokens = tokenMeter.estimateMessages(activeMessages);
            if (currentTokens <= budget) {
                return new IncrementalCompactionResult(activeMessages, existingCheckpoint, 0, false, false);
            }
            Map<String, String> persistedOffloads = existingCheckpoint != null
                    ? new LinkedHashMap<>(existingCheckpoint.offloadedToolArtifacts())
                    : new LinkedHashMap<>();
            Map<String, String> newlyOffloaded = new LinkedHashMap<>();
            List<AgentMessage> offloaded = offloadSingleGroupToolOutputs(
                    sessionId, activeMessages, budget, persistedOffloads, newlyOffloaded);
            int nextTokens = tokenMeter.estimateMessages(offloaded);
            boolean reduced = nextTokens < currentTokens;
            CompactionCheckpoint updatedCheckpoint = existingCheckpoint;
            if (!newlyOffloaded.isEmpty()) {
                persistedOffloads.putAll(newlyOffloaded);
                long now = clock.nowMs();
                updatedCheckpoint = existingCheckpoint != null
                        ? existingCheckpoint.withOffloadedToolArtifacts(persistedOffloads, now)
                        : new CompactionCheckpoint(sessionId, "", 0, "", now, null, persistedOffloads);
                checkpointStore.save(updatedCheckpoint);
            }
            return new IncrementalCompactionResult(
                    reduced ? offloaded : activeMessages,
                    updatedCheckpoint,
                    reduced ? 1 : 0,
                    reduced,
                    false);
        }

        // 从最新回合倒推尽量装入目标预算（最新 1 组必定保留在活跃历史中）
        int usedTokens = 0;
        int firstKeptIndex = totalGroups;
        for (int i = totalGroups - 1; i >= 0; i--) {
            int cost = tokenMeter.estimateTurnGroup(groups.get(i));
            if (firstKeptIndex < totalGroups && usedTokens + cost > budget) {
                break;
            }
            usedTokens += cost;
            firstKeptIndex = i;
        }

        // 若已经触发橙区压缩但全部都挤进了 budget，仍至少压缩最老一半回合以切实释放窗口压力
        if (firstKeptIndex == 0) {
            firstKeptIndex = Math.max(1, totalGroups / 2);
            if (firstKeptIndex >= totalGroups) {
                firstKeptIndex = totalGroups - 1;
            }
        }

        List<AtomicTurnGroup> groupsToCompact = groups.subList(0, firstKeptIndex);
        List<AtomicTurnGroup> remainingGroups = groups.subList(firstKeptIndex, totalGroups);
        List<AgentMessage> messagesToCompact = AtomicTurnGroup.flatten(groupsToCompact);
        List<AgentMessage> remainingMessages = AtomicTurnGroup.flatten(remainingGroups);

        String previousSummary = existingCheckpoint != null && existingCheckpoint.hasCompactedSummary()
                ? existingCheckpoint.structuredSummary()
                : null;
        String summary = null;
        boolean usedLlm = false;

        if (llmSummaryInvoker != null) {
            try {
                String candidate = llmSummaryInvoker.summarize(
                        sessionId, previousSummary, messagesToCompact, maxSummaryChars);
                if (candidate != null && !candidate.isBlank()) {
                    summary = clip(candidate.trim(), maxSummaryChars);
                    usedLlm = true;
                }
            } catch (Exception ignored) {
                // 离线 / 超时 / 模型故障自动降级至高质量结构化启发式压缩
            }
        }

        if (summary == null || summary.isBlank()) {
            summary = buildStructuredHeuristicSummary(previousSummary, groupsToCompact, maxSummaryChars);
            usedLlm = false;
        }

        String upToMessageId = messagesToCompact.get(messagesToCompact.size() - 1).id();
        int totalCompactedCount = (existingCheckpoint != null ? existingCheckpoint.compactedMessageCount() : 0)
                + messagesToCompact.size();
        String retainedAnchor = resolveRetainedClearingAnchor(existingCheckpoint, messagesToCompact);
        Map<String, String> retainedOffloads = resolveRetainedOffloadedArtifacts(
                existingCheckpoint, remainingMessages);
        CompactionCheckpoint nextCheckpoint = new CompactionCheckpoint(
                sessionId,
                upToMessageId,
                totalCompactedCount,
                summary,
                clock.nowMs(),
                retainedAnchor,
                retainedOffloads);
        checkpointStore.save(nextCheckpoint);

        return new IncrementalCompactionResult(
                remainingMessages,
                nextCheckpoint,
                groupsToCompact.size(),
                true,
                usedLlm);
    }

    /**
     * 单组溢出保护：从最老的工具输出开始，将大型载荷卸载至 {@link ArtifactSpillPort}（或安全压缩为摘要占位符），
     * 优先复用持久化检查点中的 {@code callId -> artifactUri} 映射以保持跨轮幂等（绝不重复落盘），
     * 严格保留 {@code callId}、{@code toolName} 与 {@code error} 标志，直至低于目标预算或无更多大块可卸载。
     */
    @NonNull
    private List<AgentMessage> offloadSingleGroupToolOutputs(
            @NonNull String sessionId,
            @NonNull List<AgentMessage> messages,
            int targetBudgetTokens,
            @NonNull Map<String, String> persistedOffloads,
            @NonNull Map<String, String> newlyOffloaded) {
        List<AgentMessage> working = new ArrayList<>(messages);
        int currentTokens = tokenMeter.estimateMessages(working);
        if (currentTokens <= targetBudgetTokens) {
            return List.copyOf(working);
        }

        for (int mIdx = 0; mIdx < working.size() && currentTokens > targetBudgetTokens; mIdx++) {
            AgentMessage msg = working.get(mIdx);
            if (msg.role() != AgentMessage.Role.TOOL) {
                continue;
            }
            List<ContentPart> parts = msg.parts();
            List<ContentPart> updatedParts = null;
            String messageArtifactUri = ToolResultCleaner.findArtifactUriInMessage(msg);
            for (int pIdx = 0; pIdx < parts.size(); pIdx++) {
                ContentPart part = parts.get(pIdx);
                if (!(part instanceof ContentPart.ToolOutput out)) {
                    continue;
                }
                if (out.resultJson().startsWith("[tool_result cleared;")
                        || out.resultJson().length() <= SINGLE_GROUP_OFFLOAD_MIN_CHARS) {
                    continue;
                }
                String uri = ToolResultCleaner.extractArtifactUri(out.resultJson());
                if (uri == null) {
                    uri = messageArtifactUri;
                }
                if (uri == null) {
                    uri = persistedOffloads.get(out.callId());
                }
                if (uri == null && spillPort != null) {
                    byte[] rawBytes = out.resultJson().getBytes(StandardCharsets.UTF_8);
                    ArtifactSpillPort.SpilledArtifact spilled = spillPort.spill(
                            sessionId,
                            "compact_" + clock.nowMs(),
                            out.toolName() + "_" + out.callId(),
                            "application/json",
                            rawBytes);
                    uri = spilled.uri();
                    if (!uri.isBlank()) {
                        persistedOffloads.put(out.callId(), uri);
                        newlyOffloaded.put(out.callId(), uri);
                    }
                }
                String placeholder = ToolResultCleaner.buildPlaceholder(
                        out.toolName(),
                        uri,
                        out.resultJson(),
                        false,
                        120);
                if (placeholder.length() >= out.resultJson().length()) {
                    continue;
                }
                if (updatedParts == null) {
                    updatedParts = new ArrayList<>(parts);
                }
                updatedParts.set(pIdx, new ContentPart.ToolOutput(
                        out.callId(), out.toolName(), placeholder, out.error()));
            }
            if (updatedParts != null) {
                AgentMessage replaced = msg.withPartsAndStatus(
                        updatedParts,
                        msg.status(),
                        msg.usage(),
                        msg.error(),
                        msg.finishReason(),
                        msg.updatedAtMs());
                int before = tokenMeter.estimateMessage(msg);
                int after = tokenMeter.estimateMessage(replaced);
                if (after < before) {
                    working.set(mIdx, replaced);
                    currentTokens -= (before - after);
                }
            }
        }
        return List.copyOf(working);
    }

    @NonNull
    private static Map<String, String> resolveRetainedOffloadedArtifacts(
            @Nullable CompactionCheckpoint existing,
            @NonNull List<AgentMessage> remainingMessages) {
        if (existing == null || existing.offloadedToolArtifacts().isEmpty()) {
            return Map.of();
        }
        Set<String> remainingCallIds = new LinkedHashSet<>();
        for (AgentMessage msg : remainingMessages) {
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolOutput out) {
                    remainingCallIds.add(out.callId());
                } else if (part instanceof ContentPart.ToolInvocation inv) {
                    remainingCallIds.add(inv.callId());
                }
            }
        }
        if (remainingCallIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> retained = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : existing.offloadedToolArtifacts().entrySet()) {
            if (remainingCallIds.contains(entry.getKey())) {
                retained.put(entry.getKey(), entry.getValue());
            }
        }
        return retained;
    }

    @Nullable
    private static String resolveRetainedClearingAnchor(
            @Nullable CompactionCheckpoint existing,
            @NonNull List<AgentMessage> compactedMessages) {
        if (existing == null || existing.clearingAnchorMessageId() == null) {
            return null;
        }
        String anchor = existing.clearingAnchorMessageId();
        for (AgentMessage msg : compactedMessages) {
            if (anchor.equals(msg.id())) {
                return null;
            }
        }
        return anchor;
    }

    /**
     * 红区（&gt;85%）硬窗口安全裁剪：严格按 {@link AtomicTurnGroup} 整组丢弃最老消息；
     * 若仅剩单组仍超限，则按组内成对 {@code [ASSISTANT(tool_calls), TOOL*]} 子单元安全淘汰，
     * 绝不拆散任何工具调用与其结果配对。
     */
    @NonNull
    public EmergencyTrimResult emergencyTrim(
            @NonNull List<AgentMessage> messages,
            int maxHistoryTokens) {
        Objects.requireNonNull(messages, "messages");
        if (messages.isEmpty()) {
            return new EmergencyTrimResult(List.of(), 0, false);
        }
        int budget = Math.max(64, maxHistoryTokens);
        if (tokenMeter.estimateMessages(messages) <= budget) {
            return new EmergencyTrimResult(messages, 0, false);
        }

        List<AtomicTurnGroup> groups = new ArrayList<>(AtomicTurnGroup.split(messages));
        int droppedGroups = 0;
        while (groups.size() > 1 && tokenMeter.estimateMessages(AtomicTurnGroup.flatten(groups)) > budget) {
            groups.remove(0);
            droppedGroups++;
        }

        List<AgentMessage> current = AtomicTurnGroup.flatten(groups);
        if (groups.size() == 1 && tokenMeter.estimateMessages(current) > budget) {
            List<AgentMessage> subTrimmed = trimSingleOversizedGroupSafely(groups.get(0), budget);
            boolean changed = subTrimmed.size() < current.size();
            return new EmergencyTrimResult(subTrimmed, droppedGroups, droppedGroups > 0 || changed);
        }
        return new EmergencyTrimResult(current, droppedGroups, droppedGroups > 0);
    }

    /** 单组极端超长时的兜底保配对裁剪：保留首条 USER 与最新成对单元，淘汰中间最早的完整工具配对单元。 */
    @NonNull
    private List<AgentMessage> trimSingleOversizedGroupSafely(
            @NonNull AtomicTurnGroup group,
            int budget) {
        List<List<AgentMessage>> units = new ArrayList<>(group.splitIntoPairedUnits());
        if (units.size() <= 2) {
            return group.messages();
        }
        boolean startsWithUser = units.get(0).get(0).role() == AgentMessage.Role.USER;
        int removableStartIndex = startsWithUser ? 1 : 0;
        while (units.size() > (startsWithUser ? 2 : 1)) {
            int currentTokens = estimateUnitsTokens(units);
            if (currentTokens <= budget) {
                break;
            }
            units.remove(removableStartIndex);
        }
        List<AgentMessage> out = new ArrayList<>();
        for (List<AgentMessage> unit : units) {
            out.addAll(unit);
        }
        return List.copyOf(out);
    }

    private int estimateUnitsTokens(@NonNull List<List<AgentMessage>> units) {
        int sum = 0;
        for (List<AgentMessage> unit : units) {
            sum += tokenMeter.estimateMessages(unit);
        }
        return sum;
    }

    /** 构造供轻量 COMPACTOR 模型使用的结构化增量摘要 Prompt。 */
    @NonNull
    public static String buildCompactorPrompt(
            @Nullable String previousSummary,
            @NonNull List<AgentMessage> turnsToCompact,
            int maxSummaryChars) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("Compact the following conversation history into a concise structured checkpoint (max ")
                .append(maxSummaryChars)
                .append(" chars) using EXACTLY these five sections:\n")
                .append("Goal:\nDecisions:\nOpenTasks:\nKeyFacts:\nArtifacts:\n")
                .append("Preserve every artifact:// URI, error condition, user constraint, and unfinished task.\n");
        if (previousSummary != null && !previousSummary.isBlank()) {
            sb.append("\n[Previous Checkpoint]\n").append(previousSummary.trim()).append('\n');
        }
        sb.append("\n[New Turns To Merge]");
        for (AgentMessage msg : turnsToCompact) {
            sb.append("\n[").append(msg.role().name()).append("] ");
            String plain = msg.plainText().trim();
            if (!plain.isEmpty()) {
                sb.append(clip(plain.replace('\n', ' '), 300));
            }
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    sb.append(" call:").append(inv.toolName());
                } else if (part instanceof ContentPart.ToolOutput out) {
                    sb.append(" tool(").append(out.toolName()).append(")=")
                            .append(clip(out.resultJson().replace('\n', ' '), 180));
                } else if (part instanceof ContentPart.DataRef ref) {
                    sb.append(" ref:").append(ref.uri());
                }
            }
        }
        return sb.toString();
    }

    /** 将 {@link ModelGatewayPort} 与轻量 COMPACTOR 端点适配为 {@link LlmSummaryInvoker}。 */
    @NonNull
    public static LlmSummaryInvoker gatewayInvoker(
            @NonNull ModelGatewayPort modelGateway,
            @NonNull Supplier<ResolvedModelEndpoint> endpointSupplier,
            long timeoutMs) {
        Objects.requireNonNull(modelGateway, "modelGateway");
        Objects.requireNonNull(endpointSupplier, "endpointSupplier");
        long safeTimeout = Math.max(200L, timeoutMs);
        return (sessionId, previousSummary, turnsToCompact, maxChars) -> {
            ResolvedModelEndpoint endpoint = endpointSupplier.get();
            if (endpoint == null) {
                return null;
            }
            String userPrompt = buildCompactorPrompt(previousSummary, turnsToCompact, maxChars);
            AgentMessage reqMsg = new AgentMessage(
                    "compact_req_" + sessionId,
                    AgentMessage.Role.USER,
                    List.of(new ContentPart.Text(userPrompt)),
                    AgentMessage.Status.COMPLETE,
                    null,
                    null,
                    AgentUsage.EMPTY,
                    null,
                    null,
                    0L,
                    0L);
            ModelGatewayPort.ChatRequest chatReq = new ModelGatewayPort.ChatRequest(
                    List.of(new PromptBlock(
                            "compactor.system",
                            PromptZone.ZONE_A_STATIC,
                            false,
                            "You are a deterministic context compaction assistant. Output only the structured summary.")),
                    List.of(reqMsg),
                    List.of(),
                    0.0,
                    Math.max(256, maxChars / 2),
                    ModelGatewayPort.ReasoningConfig.DISABLED,
                    null,
                    null);

            CountDownLatch latch = new CountDownLatch(1);
            StringBuilder buffer = new StringBuilder();
            AtomicReference<AgentError> errorRef = new AtomicReference<>();
            AgentSubscription sub = modelGateway.streamChat(endpoint, chatReq, new ModelGatewayPort.ChatListener() {
                @Override
                public void onTextDelta(@NonNull String delta) {
                    buffer.append(delta);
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
                if (!latch.await(safeTimeout, TimeUnit.MILLISECONDS)) {
                    sub.cancel();
                    return null;
                }
            } catch (InterruptedException ex) {
                sub.cancel();
                Thread.currentThread().interrupt();
                return null;
            }
            if (errorRef.get() != null) {
                return null;
            }
            String result = buffer.toString().trim();
            return result.isEmpty() ? null : result;
        };
    }

    /**
     * 高质量离线/降级结构化启发式压缩：提炼 {@code Goal / Decisions / OpenTasks / KeyFacts / Artifacts}，
     * 并与旧检查点增量融合，按近因优先淘汰（recency-biased eviction）保留最新决策/待办/事实，避免多轮压缩后内容冻结。
     */
    @NonNull
    public static String buildStructuredHeuristicSummary(
            @Nullable String previousSummary,
            @NonNull List<AtomicTurnGroup> compactedGroups,
            int maxChars) {
        final int maxGoals = 4;
        final int maxDecisions = 5;
        final int maxOpenTasks = 5;
        final int maxKeyFacts = 8;
        final int maxArtifacts = 8;

        Set<String> goals = new LinkedHashSet<>();
        Set<String> decisions = new LinkedHashSet<>();
        Set<String> openTasks = new LinkedHashSet<>();
        Set<String> keyFacts = new LinkedHashSet<>();
        Set<String> artifacts = new LinkedHashSet<>();

        // 若存在前序检查点，先提取已有结构化条目（后续新条目按近因覆盖最老条目，不冻结）
        if (previousSummary != null && !previousSummary.isBlank()) {
            mergePreviousSections(previousSummary, goals, decisions, openTasks, keyFacts, artifacts,
                    maxGoals, maxDecisions, maxOpenTasks, maxKeyFacts, maxArtifacts);
        }

        for (AtomicTurnGroup group : compactedGroups) {
            String firstUser = "";
            String lastAssistant = "";
            for (AgentMessage msg : group.messages()) {
                String text = normalizeInline(msg.plainText());
                if (msg.role() == AgentMessage.Role.USER && !text.isEmpty()) {
                    if (firstUser.isEmpty()) {
                        firstUser = text;
                    }
                    addRecencyBiased(goals, clip(text, 120), maxGoals);
                    if (looksLikeOpenTask(text)) {
                        addRecencyBiased(openTasks, clip(text, 120), maxOpenTasks);
                    }
                } else if (msg.role() == AgentMessage.Role.ASSISTANT && !text.isEmpty()) {
                    lastAssistant = text;
                    if (looksLikeDecision(text)) {
                        addRecencyBiased(decisions, clip(text, 130), maxDecisions);
                    }
                    if (looksLikeOpenTask(text)) {
                        addRecencyBiased(openTasks, clip(text, 120), maxOpenTasks);
                    }
                }

                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.DataRef ref && !ref.uri().isBlank()) {
                        addRecencyBiased(artifacts, ref.uri(), maxArtifacts);
                    } else if (part instanceof ContentPart.ToolOutput out) {
                        String uri = ToolResultCleaner.extractArtifactUri(out.resultJson());
                        if (uri != null) {
                            addRecencyBiased(artifacts, uri, maxArtifacts);
                        }
                        if (out.error()) {
                            addRecencyBiased(openTasks, "Tool error (" + out.toolName() + "): "
                                    + clip(normalizeInline(out.resultJson()), 90), maxOpenTasks);
                        }
                    }
                }
            }
            if (!firstUser.isEmpty() || !lastAssistant.isEmpty()) {
                String fact = !lastAssistant.isEmpty()
                        ? "U: " + clip(firstUser, 75) + " -> A: " + clip(lastAssistant, 100)
                        : "U: " + clip(firstUser, 110);
                addRecencyBiased(keyFacts, fact, maxKeyFacts);
            }
        }

        StringBuilder sb = new StringBuilder(Math.min(maxChars, 1024));
        appendSection(sb, "Goal", goals, maxChars);
        appendSection(sb, "Decisions", decisions, maxChars);
        appendSection(sb, "OpenTasks", openTasks, maxChars);
        // 优先于冗长的 KeyFacts 写出 Artifacts，避免高价值产物 URI 被尾部字符上限截断
        appendSection(sb, "Artifacts", artifacts, maxChars);
        appendSection(sb, "KeyFacts", keyFacts, maxChars);
        String result = sb.toString().trim();
        return result.length() <= maxChars ? result : clip(result, maxChars);
    }

    private static void mergePreviousSections(
            @NonNull String previousSummary,
            @NonNull Set<String> goals,
            @NonNull Set<String> decisions,
            @NonNull Set<String> openTasks,
            @NonNull Set<String> keyFacts,
            @NonNull Set<String> artifacts,
            int maxGoals,
            int maxDecisions,
            int maxOpenTasks,
            int maxKeyFacts,
            int maxArtifacts) {
        String currentSection = "";
        for (String rawLine : previousSummary.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("Goal:")) {
                currentSection = "Goal";
                addInlineRemainder(line, "Goal:", goals, maxGoals);
            } else if (line.startsWith("Decisions:")) {
                currentSection = "Decisions";
                addInlineRemainder(line, "Decisions:", decisions, maxDecisions);
            } else if (line.startsWith("OpenTasks:")) {
                currentSection = "OpenTasks";
                addInlineRemainder(line, "OpenTasks:", openTasks, maxOpenTasks);
            } else if (line.startsWith("KeyFacts:")) {
                currentSection = "KeyFacts";
                addInlineRemainder(line, "KeyFacts:", keyFacts, maxKeyFacts);
            } else if (line.startsWith("Artifacts:")) {
                currentSection = "Artifacts";
                addInlineRemainder(line, "Artifacts:", artifacts, maxArtifacts);
            } else if (line.startsWith("- ")) {
                String item = line.substring(2).trim();
                if (item.isEmpty() || "none".equalsIgnoreCase(item)) {
                    continue;
                }
                switch (currentSection) {
                    case "Goal" -> addRecencyBiased(goals, item, maxGoals);
                    case "Decisions" -> addRecencyBiased(decisions, item, maxDecisions);
                    case "OpenTasks" -> addRecencyBiased(openTasks, item, maxOpenTasks);
                    case "KeyFacts" -> addRecencyBiased(keyFacts, item, maxKeyFacts);
                    case "Artifacts" -> addRecencyBiased(artifacts, item, maxArtifacts);
                    default -> addRecencyBiased(keyFacts, item, maxKeyFacts);
                }
            } else {
                addRecencyBiased(keyFacts, clip(line, 120), maxKeyFacts);
            }
        }
    }

    private static void addInlineRemainder(
            @NonNull String line,
            @NonNull String prefix,
            @NonNull Set<String> target,
            int limit) {
        String rem = line.substring(prefix.length()).trim();
        if (!rem.isEmpty() && !"none".equalsIgnoreCase(rem)) {
            addRecencyBiased(target, rem, limit);
        }
    }

    /** 近因优先插入：若条目已存在则刷新至末尾；超出上限时淘汰最老的头部条目，避免长会话摘要僵化。 */
    private static void addRecencyBiased(@NonNull Set<String> target, @NonNull String item, int limit) {
        if (limit <= 0 || item.isBlank()) {
            return;
        }
        target.remove(item);
        while (target.size() >= limit) {
            String oldest = target.iterator().next();
            target.remove(oldest);
        }
        target.add(item);
    }

    private static void appendSection(
            @NonNull StringBuilder sb,
            @NonNull String header,
            @NonNull Set<String> items,
            int maxChars) {
        if (sb.length() >= maxChars - 32) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(header).append(':');
        if (items.isEmpty()) {
            sb.append(" none");
            return;
        }
        for (String item : items) {
            String line = "\n- " + item;
            if (sb.length() + line.length() > maxChars - 24) {
                break;
            }
            sb.append(line);
        }
    }

    private static boolean looksLikeDecision(@NonNull String text) {
        String lower = text.toLowerCase();
        return lower.contains("decided")
                || lower.contains("confirmed")
                || lower.contains("will use")
                || lower.contains("chosen")
                || lower.contains("agreed")
                || text.contains("决定")
                || text.contains("确认")
                || text.contains("采用");
    }

    private static boolean looksLikeOpenTask(@NonNull String text) {
        String lower = text.toLowerCase();
        return lower.contains("todo")
                || lower.contains("next step")
                || lower.contains("pending")
                || lower.contains("need to")
                || lower.contains("follow up")
                || text.contains("待办")
                || text.contains("下一步")
                || text.contains("稍后");
    }

    /**
     * 向后兼容的静态无状态压缩入口（供历史单测与未迁移调用方保持完全兼容）。
     */
    @NonNull
    public static CompactedHistory compact(
            @NonNull List<AgentMessage> fullHistory,
            int historyBudgetTokens) {
        if (fullHistory.isEmpty()) {
            return new CompactedHistory(List.of(), null, 0, 0);
        }
        CalibratedTokenMeter meter = new CalibratedTokenMeter();
        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(fullHistory);
        int totalGroups = groups.size();

        int prunedCount = 0;
        List<AtomicTurnGroup> prunedGroups = new ArrayList<>(totalGroups);
        for (int gIdx = 0; gIdx < totalGroups; gIdx++) {
            boolean keepVerbatim = (totalGroups - gIdx) <= VERBATIM_RECENT_GROUPS;
            AtomicTurnGroup group = groups.get(gIdx);
            if (keepVerbatim) {
                prunedGroups.add(group);
                continue;
            }
            List<AgentMessage> nextGroup = new ArrayList<>(group.messages().size());
            for (AgentMessage msg : group.messages()) {
                if (msg.role() == AgentMessage.Role.TOOL) {
                    AgentMessage pruned = pruneStaleToolMessage(msg);
                    if (pruned != msg) {
                        prunedCount++;
                    }
                    nextGroup.add(pruned);
                } else {
                    nextGroup.add(msg);
                }
            }
            prunedGroups.add(new AtomicTurnGroup(nextGroup));
        }

        List<AtomicTurnGroup> keptReversed = new ArrayList<>();
        int usedTokens = 0;
        int firstKeptGroupIndex = totalGroups;
        for (int i = totalGroups - 1; i >= 0; i--) {
            AtomicTurnGroup group = prunedGroups.get(i);
            int groupCost = meter.estimateTurnGroup(group);
            if (!keptReversed.isEmpty() && usedTokens + groupCost > historyBudgetTokens) {
                break;
            }
            keptReversed.add(group);
            usedTokens += groupCost;
            firstKeptGroupIndex = i;
        }
        Collections.reverse(keptReversed);

        List<AgentMessage> flattenedKept = AtomicTurnGroup.flatten(keptReversed);
        String summary = null;
        if (firstKeptGroupIndex > 0) {
            summary = buildStructuredHeuristicSummary(
                    null,
                    prunedGroups.subList(0, firstKeptGroupIndex),
                    COMPACT_STATIC_SUMMARY_CHARS);
        }
        return new CompactedHistory(flattenedKept, summary, firstKeptGroupIndex, prunedCount);
    }

    @NonNull
    static List<List<AgentMessage>> splitIntoAtomicTurnGroups(@NonNull List<AgentMessage> history) {
        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(history);
        List<List<AgentMessage>> result = new ArrayList<>(groups.size());
        for (AtomicTurnGroup group : groups) {
            result.add(group.messages());
        }
        return result;
    }

    @NonNull
    private static AgentMessage pruneStaleToolMessage(@NonNull AgentMessage toolMsg) {
        boolean hasMedia = false;
        boolean oversized = false;
        for (ContentPart part : toolMsg.parts()) {
            if (part instanceof ContentPart.Image) {
                hasMedia = true;
            } else if (part instanceof ContentPart.ToolOutput out
                    && out.resultJson().length() > STALE_TOOL_OUTPUT_CHAR_LIMIT) {
                oversized = true;
            }
        }
        if (!hasMedia && !oversized) {
            return toolMsg;
        }
        List<ContentPart> compactParts = new ArrayList<>();
        String artifactUri = ToolResultCleaner.findArtifactUriInMessage(toolMsg);
        for (ContentPart part : toolMsg.parts()) {
            if (part instanceof ContentPart.ToolOutput out) {
                String placeholder = ToolResultCleaner.buildPlaceholder(
                        out.toolName(),
                        artifactUri != null ? artifactUri : ToolResultCleaner.extractArtifactUri(out.resultJson()),
                        out.resultJson(),
                        hasMedia,
                        120);
                compactParts.add(new ContentPart.ToolOutput(out.callId(), out.toolName(), placeholder, out.error()));
            }
        }
        if (compactParts.isEmpty()) {
            return toolMsg;
        }
        return toolMsg.withPartsAndStatus(
                compactParts,
                toolMsg.status(),
                toolMsg.usage(),
                toolMsg.error(),
                toolMsg.finishReason(),
                toolMsg.updatedAtMs());
    }

    @NonNull
    private static String normalizeInline(@Nullable String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    @NonNull
    private static String clip(@NonNull String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, Math.max(1, max - 3)) + "...";
    }
}
