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
 * Anthropic 风格轻量历史工具结果清理器（Tool Result Clearing）：
 * <ol>
 *   <li>当上下文占用超过 {@link Config#triggerRatio()}（默认 {@code 0.65}）时触发；</li>
 *   <li>保留最近 {@link Config#keepRecentToolResults()}（默认 {@code 3}）条工具结果原文与附件；</li>
 *   <li>白名单保护 {@link Config#excludeTools()}（默认保护 {@code activate_skill}、{@code read_skill_resource}、{@code read_artifact}）；</li>
 *   <li>仅当预计释放总收益 {@code >= clearAtLeastTokens}（默认 {@code 2000}）时才执行替换，避免为极小收益击穿尾部 KV Cache；</li>
 *   <li>按 {@link AtomicTurnGroup} 定位历史工具输出，替换载荷时保留 {@code artifact://} 引用 URI 与首部摘要占位符，绝不破坏 {@code tool_call_id} 配对。</li>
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
            boolean applied) {

        public CleaningResult {
            messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
            clearedCount = Math.max(0, clearedCount);
            estimatedTokensSaved = Math.max(0, estimatedTokensSaved);
        }
    }

    private record ToolOutputSlot(
            int groupIndex,
            int messageIndexInGroup,
            int partIndexInMessage,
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

    /**
     * 按 {@link AtomicTurnGroup} 扫描并按收益门限执行轻量工具结果清理。
     * 若总预计节省 Token 小于 {@link Config#clearAtLeastTokens()}，原样返回消息列表，零变更保护缓存。
     */
    @NonNull
    public CleaningResult clean(@NonNull List<AgentMessage> messages) {
        Objects.requireNonNull(messages, "messages");
        if (messages.isEmpty()) {
            return new CleaningResult(List.of(), 0, 0, false);
        }
        List<AtomicTurnGroup> groups = AtomicTurnGroup.split(messages);

        // 1. 按原子回合组顺序定位全部工具输出槽位
        List<ToolOutputSlot> allSlots = new ArrayList<>();
        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                AgentMessage msg = groupMsgs.get(mIdx);
                if (msg.role() != AgentMessage.Role.TOOL) {
                    continue;
                }
                List<ContentPart> parts = msg.parts();
                for (int pIdx = 0; pIdx < parts.size(); pIdx++) {
                    if (parts.get(pIdx) instanceof ContentPart.ToolOutput out) {
                        allSlots.add(new ToolOutputSlot(gIdx, mIdx, pIdx, out));
                    }
                }
            }
        }

        int totalSlots = allSlots.size();
        int clearableBoundary = totalSlots - config.keepRecentToolResults();
        if (clearableBoundary <= 0) {
            return new CleaningResult(messages, 0, 0, false);
        }

        // 2. 收集超过 keepRecentToolResults 且不在 excludeTools 白名单中的可清理槽位
        Map<String, List<Integer>> clearPartIndicesByMsgKey = new LinkedHashMap<>();
        int candidateOutputCount = 0;
        for (int i = 0; i < clearableBoundary; i++) {
            ToolOutputSlot slot = allSlots.get(i);
            ContentPart.ToolOutput out = slot.output();
            if (config.excludeTools().contains(out.toolName())) {
                continue;
            }
            if (isAlreadyCleared(out.resultJson())) {
                continue;
            }
            String key = slot.groupIndex() + ":" + slot.messageIndexInGroup();
            clearPartIndicesByMsgKey.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(slot.partIndexInMessage());
            candidateOutputCount++;
        }
        if (candidateOutputCount == 0) {
            return new CleaningResult(messages, 0, 0, false);
        }

        // 3. 预计算替换结果并统计真实预计节省 Token（收益门限评估，不提前变更原消息）
        Map<String, AgentMessage> replacementsByMsgKey = new LinkedHashMap<>();
        int totalEstimatedSaved = 0;
        int effectiveClearedOutputs = 0;

        for (Map.Entry<String, List<Integer>> entry : clearPartIndicesByMsgKey.entrySet()) {
            String[] coords = entry.getKey().split(":");
            int gIdx = Integer.parseInt(coords[0]);
            int mIdx = Integer.parseInt(coords[1]);
            AgentMessage original = groups.get(gIdx).messages().get(mIdx);
            AgentMessage replaced = buildClearedToolMessage(original, entry.getValue());
            int beforeTokens = tokenMeter.estimateMessage(original);
            int afterTokens = tokenMeter.estimateMessage(replaced);
            int saved = beforeTokens - afterTokens;
            if (saved > 0) {
                replacementsByMsgKey.put(entry.getKey(), replaced);
                totalEstimatedSaved += saved;
                effectiveClearedOutputs += entry.getValue().size();
            }
        }

        // 4. 严格执行 clearAtLeastTokens 收益门限（宁不清理，也不为微薄收益击穿缓存）
        if (effectiveClearedOutputs == 0 || totalEstimatedSaved < config.clearAtLeastTokens()) {
            return new CleaningResult(messages, 0, 0, false);
        }

        // 5. 按原子回合组保序输出清理后的消息列表
        List<AgentMessage> updated = new ArrayList<>(messages.size());
        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            List<AgentMessage> groupMsgs = groups.get(gIdx).messages();
            for (int mIdx = 0; mIdx < groupMsgs.size(); mIdx++) {
                String key = gIdx + ":" + mIdx;
                AgentMessage replacement = replacementsByMsgKey.get(key);
                updated.add(replacement != null ? replacement : groupMsgs.get(mIdx));
            }
        }
        return new CleaningResult(updated, effectiveClearedOutputs, totalEstimatedSaved, true);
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
