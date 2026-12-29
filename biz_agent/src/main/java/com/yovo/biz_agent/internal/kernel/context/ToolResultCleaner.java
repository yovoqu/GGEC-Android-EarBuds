package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 缓存安全锚点式历史工具结果清理器（Cache-Safe Anchored Tool Result Clearing）：
 * <ol>
 *   <li>当上下文占用超过 {@link Config#triggerRatio()}（默认 {@code 0.65}）时触发；</li>
 *   <li>保留最近 {@link Config#keepRecentToolResults()}（默认 {@code 3}）条工具结果原文与附件；</li>
 *   <li>白名单保护 {@link Config#excludeTools()}（默认保护 {@code activate_skill}、{@code read_skill_resource}、{@code read_artifact}）；</li>
 *   <li>维护持久化单调锚点 {@code clearingAnchorMessageId}：锚点及之前的非白名单工具结果始终保持确定性清理状态，
 *       仅当锚点之后的新增可清理收益 {@code >= clearAtLeastTokens}（默认 {@code 2000}）时才前推锚点，
 *       杜绝每轮滑动窗口反复改写历史消息前缀击穿 KV Prompt Cache；</li>
 *   <li>替换载荷时保留 {@code artifact://} 引用 URI 与首部摘要占位符，绝不破坏 {@code tool_call_id} 配对。</li>
 * </ol>
 */
public final class ToolResultCleaner {

    private static final String CLEARED_PREFIX = "[tool_result cleared;";
    private static final Pattern ARTIFACT_URI_PATTERN = Pattern.compile("artifact://[^\\s\"',}\\]<>]+");

    public record Config(
            double triggerRatio,
            int keepRecentToolResults,
            int clearAtLeastTokens,
            @NonNull Set<String> excludeTools,
            int previewChars) {

        public static final Set<String> DEFAULT_EXCLUDE_TOOLS = Set.of(
                "activate_skill",
                "read_skill_resource",
                "read_artifact");

        public static final Config DEFAULT = new Config(
                0.65,
                3,
                2_000,
                DEFAULT_EXCLUDE_TOOLS,
                120);

        public Config {
            if (Double.isNaN(triggerRatio) || triggerRatio <= 0.0 || triggerRatio >= 1.0) {
                throw new IllegalArgumentException("triggerRatio must be in (0.0, 1.0)");
            }
            if (keepRecentToolResults < 0) {
                throw new IllegalArgumentException("keepRecentToolResults must be >= 0");
            }
            if (clearAtLeastTokens < 0) {
                throw new IllegalArgumentException("clearAtLeastTokens must be >= 0");
            }
            excludeTools = Set.copyOf(Objects.requireNonNull(excludeTools, "excludeTools"));
            previewChars = Math.max(24, previewChars);
        }
    }

    public record CleaningResult(
            @NonNull List<AgentMessage> messages,
            int clearedCount,
            int estimatedTokensSaved,
            boolean applied,
            @Nullable String nextAnchorMessageId,
            boolean anchorAdvanced) {

        public CleaningResult(
                @NonNull List<AgentMessage> messages,
                int clearedCount,
                int estimatedTokensSaved,
                boolean applied) {
            this(messages, clearedCount, estimatedTokensSaved, applied, null, false);
        }

        public CleaningResult {
            messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
            clearedCount = Math.max(0, clearedCount);
            estimatedTokensSaved = Math.max(0, estimatedTokensSaved);
            if (nextAnchorMessageId != null && nextAnchorMessageId.isBlank()) {
                nextAnchorMessageId = null;
            }
        }
    }

    private record ToolOutputSlot(
            int groupIndex,
            int messageIndexInGroup,
            int partIndexInMessage,
            @NonNull String messageId,
            @NonNull ContentPart.ToolOutput output) {
    }

    private final Config config;
    private final CalibratedTokenMeter tokenMeter;

    public ToolResultCleaner(@NonNull CalibratedTokenMeter tokenMeter) {
        this(Config.DEFAULT, tokenMeter);
    }

    public ToolResultCleaner(@NonNull Config config, @NonNull CalibratedTokenMeter tokenMeter) {
        this.config = Objects.requireNonNull(config, "config");
        this.tokenMeter = Objects.requireNonNull(tokenMeter, "tokenMeter");
    }

    @NonNull
    public Config config() {
        return config;
    }

    /** 判断当前占用比例是否达到轻度压力清理触发线。 */
    public boolean shouldTrigger(int currentTokens, int targetBudgetTokens) {
        if (targetBudgetTokens <= 0 || currentTokens <= 0) {
            return false;
        }
        return ((double) currentTokens / (double) targetBudgetTokens) > config.triggerRatio();
    }

    /** 无历史锚点的单次清理入口（委托至 {@link #cleanAnchored(List, String)}）。 */
    @NonNull
    public CleaningResult clean(@NonNull List<AgentMessage> messages) {
        return cleanAnchored(messages, null);
    }

    /**
     * 仅确定性重放已持久化锚点（{@code <= persistedAnchorMessageId}）的历史清理状态：
     * 绝不推进锚点、绝不触碰锚点之后的新增工具输出，确保绿区（HEALTHY_GREEN）评估与渲染零提前清理副作用。
     */
    @NonNull
    public CleaningResult replayAnchoredOnly(
            @NonNull List<AgentMessage> messages,
            @Nullable String persistedAnchorMessageId) {
        Objects.requireNonNull(messages, "messages");
        String currentAnchor = (persistedAnchorMessageId != null && !persistedAnchorMessageId.isBlank())
                ? persistedAnchorMessageId
                : null;
        if (messages.isEmpty() || currentAnchor == null) {
            return new CleaningResult(messages, 0, 0, false, currentAnchor, false);
        }

        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(messages);
        List<ToolOutputSlot> allSlots = new ArrayList<>();
        int anchorGroupIndex = -1;
        int anchorMsgIndex = -1;

        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                AgentMessage msg = groupMsgs.get(mIdx);
                if (currentAnchor.equals(msg.id())) {
                    anchorGroupIndex = gIdx;
                    anchorMsgIndex = mIdx;
                }
                if (msg.role() != AgentMessage.Role.TOOL) {
                    continue;
                }
                List<ContentPart> parts = msg.parts();
                for (int pIdx = 0; pIdx < parts.size(); pIdx++) {
                    if (parts.get(pIdx) instanceof ContentPart.ToolOutput out) {
                        allSlots.add(new ToolOutputSlot(gIdx, mIdx, pIdx, msg.id(), out));
                    }
                }
            }
        }

        if (anchorGroupIndex < 0) {
            return new CleaningResult(messages, 0, 0, false, currentAnchor, false);
        }

        Map<String, List<Integer>> anchoredPartsByMsgKey = new LinkedHashMap<>();
        for (ToolOutputSlot slot : allSlots) {
            if (!isAtOrBefore(slot.groupIndex(), slot.messageIndexInGroup(), anchorGroupIndex, anchorMsgIndex)) {
                continue;
            }
            ContentPart.ToolOutput out = slot.output();
            if (config.excludeTools().contains(out.toolName()) || isAlreadyCleared(out.resultJson())) {
                continue;
            }
            String key = slot.groupIndex() + ":" + slot.messageIndexInGroup();
            anchoredPartsByMsgKey.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(slot.partIndexInMessage());
        }

        if (anchoredPartsByMsgKey.isEmpty()) {
            return new CleaningResult(messages, 0, 0, false, currentAnchor, false);
        }

        Map<String, AgentMessage> replacementsByMsgKey = new LinkedHashMap<>();
        int totalEstimatedSaved = 0;
        int effectiveClearedOutputs = 0;

        for (Map.Entry<String, List<Integer>> entry : anchoredPartsByMsgKey.entrySet()) {
            String[] coords = entry.getKey().split(":");
            int gIdx = Integer.parseInt(coords[0]);
            int mIdx = Integer.parseInt(coords[1]);
            AgentMessage original = groups.get(gIdx).messages().get(mIdx);
            AgentMessage replaced = buildClearedToolMessage(original, entry.getValue());
            int saved = Math.max(0, tokenMeter.estimateMessage(original) - tokenMeter.estimateMessage(replaced));
            if (saved > 0) {
                replacementsByMsgKey.put(entry.getKey(), replaced);
                totalEstimatedSaved += saved;
                effectiveClearedOutputs += entry.getValue().size();
            }
        }

        if (replacementsByMsgKey.isEmpty()) {
            return new CleaningResult(messages, 0, 0, false, currentAnchor, false);
        }

        List<AgentMessage> updated = new ArrayList<>(messages.size());
        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                String key = gIdx + ":" + mIdx;
                AgentMessage replacement = replacementsByMsgKey.get(key);
                updated.add(replacement != null ? replacement : groupMsgs.get(mIdx));
            }
        }
        return new CleaningResult(
                updated, effectiveClearedOutputs, totalEstimatedSaved, true, currentAnchor, false);
    }

    /**
     * 缓存安全锚点式清理：
     * <ul>
     *   <li>若 {@code clearingAnchorMessageId} 存在于当前消息列表，锚点及之前的非白名单工具输出维持已清理状态；</li>
     *   <li>仅对锚点之后且早于最近 {@code keepRecentToolResults} 的新增槽位累计节省收益；</li>
     *   <li>仅当新增收益 {@code >= clearAtLeastTokens} 时才推进 {@code nextAnchorMessageId}，防止每轮滑动窗口击穿缓存。</li>
     * </ul>
     */
    @NonNull
    public CleaningResult cleanAnchored(
            @NonNull List<AgentMessage> messages,
            @Nullable String clearingAnchorMessageId) {
        Objects.requireNonNull(messages, "messages");
        String currentAnchor = (clearingAnchorMessageId != null && !clearingAnchorMessageId.isBlank())
                ? clearingAnchorMessageId
                : null;
        if (messages.isEmpty()) {
            return new CleaningResult(List.of(), 0, 0, false, currentAnchor, false);
        }

        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(messages);
        List<ToolOutputSlot> allSlots = new ArrayList<>();
        int anchorGroupIndex = -1;
        int anchorMsgIndex = -1;

        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                AgentMessage msg = groupMsgs.get(mIdx);
                if (currentAnchor != null && currentAnchor.equals(msg.id())) {
                    anchorGroupIndex = gIdx;
                    anchorMsgIndex = mIdx;
                }
                if (msg.role() != AgentMessage.Role.TOOL) {
                    continue;
                }
                List<ContentPart> parts = msg.parts();
                for (int pIdx = 0; pIdx < parts.size(); pIdx++) {
                    if (parts.get(pIdx) instanceof ContentPart.ToolOutput out) {
                        allSlots.add(new ToolOutputSlot(gIdx, mIdx, pIdx, msg.id(), out));
                    }
                }
            }
        }

        boolean anchorPresent = anchorGroupIndex >= 0;
        int totalSlots = allSlots.size();
        int clearableBoundary = Math.max(0, totalSlots - config.keepRecentToolResults());

        // 1. 分离：已提交锚点区内的槽位 vs 锚点之后新增可评估槽位
        Map<String, List<Integer>> anchoredPartsByMsgKey = new LinkedHashMap<>();
        Map<String, List<Integer>> newCandidatePartsByMsgKey = new LinkedHashMap<>();
        String candidateNextAnchor = null;

        for (int i = 0; i < totalSlots; i++) {
            ToolOutputSlot slot = allSlots.get(i);
            ContentPart.ToolOutput out = slot.output();
            boolean inAnchoredRegion = anchorPresent
                    && isAtOrBefore(slot.groupIndex(), slot.messageIndexInGroup(), anchorGroupIndex, anchorMsgIndex);

            if (config.excludeTools().contains(out.toolName()) || isAlreadyCleared(out.resultJson())) {
                continue;
            }
            String key = slot.groupIndex() + ":" + slot.messageIndexInGroup();
            if (inAnchoredRegion) {
                anchoredPartsByMsgKey.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(slot.partIndexInMessage());
            } else if (i < clearableBoundary) {
                newCandidatePartsByMsgKey.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(slot.partIndexInMessage());
                candidateNextAnchor = slot.messageId();
            }
        }

        // 2. 确定性应用已提交锚点区的清理（确保从全量会话历史重放时前缀字节一致）
        Map<String, AgentMessage> replacementsByMsgKey = new LinkedHashMap<>();
        int totalEstimatedSaved = 0;
        int effectiveClearedOutputs = 0;

        for (Map.Entry<String, List<Integer>> entry : anchoredPartsByMsgKey.entrySet()) {
            String[] coords = entry.getKey().split(":");
            int gIdx = Integer.parseInt(coords[0]);
            int mIdx = Integer.parseInt(coords[1]);
            AgentMessage original = groups.get(gIdx).messages().get(mIdx);
            AgentMessage replaced = buildClearedToolMessage(original, entry.getValue());
            int saved = Math.max(0, tokenMeter.estimateMessage(original) - tokenMeter.estimateMessage(replaced));
            if (saved > 0) {
                replacementsByMsgKey.put(entry.getKey(), replaced);
                totalEstimatedSaved += saved;
                effectiveClearedOutputs += entry.getValue().size();
            }
        }

        // 3. 预计算锚点之后新增可清理区域的真实收益；仅达标才前推锚点
        Map<String, AgentMessage> newReplacements = new LinkedHashMap<>();
        int newEstimatedSaved = 0;
        int newClearedOutputs = 0;

        for (Map.Entry<String, List<Integer>> entry : newCandidatePartsByMsgKey.entrySet()) {
            String[] coords = entry.getKey().split(":");
            int gIdx = Integer.parseInt(coords[0]);
            int mIdx = Integer.parseInt(coords[1]);
            AgentMessage original = groups.get(gIdx).messages().get(mIdx);
            AgentMessage replaced = buildClearedToolMessage(original, entry.getValue());
            int saved = tokenMeter.estimateMessage(original) - tokenMeter.estimateMessage(replaced);
            if (saved > 0) {
                newReplacements.put(entry.getKey(), replaced);
                newEstimatedSaved += saved;
                newClearedOutputs += entry.getValue().size();
            }
        }

        String nextAnchor = currentAnchor;
        boolean anchorAdvanced = false;
        if (newClearedOutputs > 0 && newEstimatedSaved >= config.clearAtLeastTokens() && candidateNextAnchor != null) {
            replacementsByMsgKey.putAll(newReplacements);
            totalEstimatedSaved += newEstimatedSaved;
            effectiveClearedOutputs += newClearedOutputs;
            nextAnchor = candidateNextAnchor;
            anchorAdvanced = !candidateNextAnchor.equals(currentAnchor);
        }

        if (replacementsByMsgKey.isEmpty()) {
            return new CleaningResult(messages, 0, 0, false, nextAnchor, false);
        }

        List<AgentMessage> updated = new ArrayList<>(messages.size());
        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                String key = gIdx + ":" + mIdx;
                AgentMessage replacement = replacementsByMsgKey.get(key);
                updated.add(replacement != null ? replacement : groupMsgs.get(mIdx));
            }
        }
        return new CleaningResult(
                updated, effectiveClearedOutputs, totalEstimatedSaved, true, nextAnchor, anchorAdvanced);
    }

    private static boolean isAtOrBefore(int gIdx, int mIdx, int anchorGIdx, int anchorMIdx) {
        return gIdx < anchorGIdx || (gIdx == anchorGIdx && mIdx <= anchorMIdx);
    }

    @NonNull
    private AgentMessage buildClearedToolMessage(
            @NonNull AgentMessage original,
            @NonNull List<Integer> partIndicesToClear) {
        String messageArtifactUri = findArtifactUriInMessage(original);
        boolean hasClearedMedia = false;
        boolean allOutputsBeingCleared = true;
        List<ContentPart> parts = original.parts();
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i) instanceof ContentPart.ToolOutput && !partIndicesToClear.contains(i)) {
                allOutputsBeingCleared = false;
                break;
            }
        }
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.Image && allOutputsBeingCleared) {
                hasClearedMedia = true;
                break;
            }
        }

        List<ContentPart> nextParts = new ArrayList<>(parts.size());
        for (int i = 0; i < parts.size(); i++) {
            ContentPart part = parts.get(i);
            if (part instanceof ContentPart.ToolOutput out && partIndicesToClear.contains(i)) {
                String artifactUri = extractArtifactUri(out.resultJson());
                if (artifactUri == null) {
                    artifactUri = messageArtifactUri;
                }
                String placeholder = buildPlaceholder(
                        out.toolName(),
                        artifactUri,
                        out.resultJson(),
                        hasClearedMedia,
                        config.previewChars());
                // 严格保留原始 callId、toolName、error 标志，确保 tool_call_id 配对完整
                nextParts.add(new ContentPart.ToolOutput(out.callId(), out.toolName(), placeholder, out.error()));
            } else if (part instanceof ContentPart.Image && allOutputsBeingCleared) {
                // 清理历史工具携带的高成本图像附件（已在占位符中标注 media_omitted=true）
                continue;
            } else {
                nextParts.add(part);
            }
        }
        return original.withPartsAndStatus(
                nextParts,
                original.status(),
                original.usage(),
                original.error(),
                original.finishReason(),
                original.updatedAtMs());
    }

    @NonNull
    static String buildPlaceholder(
            @NonNull String toolName,
            @Nullable String artifactUri,
            @NonNull String rawResultJson,
            boolean mediaOmitted,
            int previewChars) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(CLEARED_PREFIX).append(" tool=").append(toolName);
        if (artifactUri != null && !artifactUri.isBlank()) {
            sb.append("; artifact=").append(artifactUri);
        }
        if (mediaOmitted) {
            sb.append("; media_omitted=true");
        }
        String preview = compactPreview(rawResultJson, previewChars);
        if (!preview.isEmpty()) {
            sb.append("; summary=").append(preview);
        }
        sb.append(']');
        return sb.toString();
    }

    @Nullable
    static String findArtifactUriInMessage(@NonNull AgentMessage message) {
        for (ContentPart part : message.parts()) {
            if (part instanceof ContentPart.DataRef ref && ref.uri().startsWith("artifact://")) {
                return ref.uri();
            }
            if (part instanceof ContentPart.ToolOutput out) {
                String uri = extractArtifactUri(out.resultJson());
                if (uri != null) {
                    return uri;
                }
            }
        }
        return null;
    }

    @Nullable
    static String extractArtifactUri(@Nullable String text) {
        if (text == null || !text.contains("artifact://")) {
            return null;
        }
        Matcher matcher = ARTIFACT_URI_PATTERN.matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    private static boolean isAlreadyCleared(@Nullable String resultJson) {
        return resultJson != null && resultJson.startsWith(CLEARED_PREFIX);
    }

    @NonNull
    private static String compactPreview(@Nullable String raw, int maxChars) {
        if (raw == null) {
            return "";
        }
        String normalized = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (normalized.isEmpty()) {
            return "";
        }
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        return normalized.substring(0, Math.max(1, maxChars - 3)) + "...";
    }
}
