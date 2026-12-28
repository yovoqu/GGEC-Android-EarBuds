package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 生产级多轮上下文压缩与配对完整性引擎（Anthropic Context Engineering 最佳实践）：
 * <ol>
 *   <li><b>原子回合组（Atomic Turn-Group）</b>：将 {@code USER + [ASSISTANT(tool_calls) + TOOL*]* + ASSISTANT(final)}
 *       视为不可分割单元，窗口裁剪永远按整组保留或淘汰，彻底杜绝拆散 {@code tool_call}/{@code tool_result} 触发 400 错；</li>
 *   <li><b>陈旧工具结果裁剪（Tool Result Pruning）</b>：最近 {@code K=3} 组全量保留原文与图片附件；更早组内超长或含图的
 *       {@code TOOL} 输出折叠为紧凑存根，保护模型注意力预算；</li>
 *   <li><b>滚动摘要压缩（Rolling Compaction Summary）</b>：被淘汰的早期回合组提炼为有界 {@code <= 1,200 chars} 摘要，
 *       确保长对话不失忆。</li>
 * </ol>
 */
public final class ConversationCompactor {

    static final int VERBATIM_RECENT_GROUPS = 3;
    static final int STALE_TOOL_OUTPUT_CHAR_LIMIT = 600;
    static final int MAX_COMPACTION_SUMMARY_CHARS = 1_200;

    public record CompactedHistory(
            @NonNull List<AgentMessage> keptMessages,
            @Nullable String rollingSummary,
            int evictedGroupCount,
            int prunedToolOutputs) {
    }

    private ConversationCompactor() {
    }

    @NonNull
    public static CompactedHistory compact(
            @NonNull List<AgentMessage> fullHistory,
            int historyBudgetTokens) {
        if (fullHistory.isEmpty()) {
            return new CompactedHistory(List.of(), null, 0, 0);
        }
        List<List<AgentMessage>> groups = splitIntoAtomicTurnGroups(fullHistory);
        int totalGroups = groups.size();

        // Step 1: 对超出最近 K 组的早期回合执行陈旧工具结果裁剪（Tool Result Pruning）
        int prunedCount = 0;
        List<List<AgentMessage>> prunedGroups = new ArrayList<>(totalGroups);
        for (int gIdx = 0; gIdx < totalGroups; gIdx++) {
            boolean keepVerbatim = (totalGroups - gIdx) <= VERBATIM_RECENT_GROUPS;
            List<AgentMessage> group = groups.get(gIdx);
            if (keepVerbatim) {
                prunedGroups.add(group);
                continue;
            }
            List<AgentMessage> nextGroup = new ArrayList<>(group.size());
            for (AgentMessage msg : group) {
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
            prunedGroups.add(nextGroup);
        }

        // Step 2: 按原子回合组整组倒序装入 Token 预算（最新 1 组必定保留）
        List<List<AgentMessage>> keptReversed = new ArrayList<>();
        int usedTokens = 0;
        int firstKeptGroupIndex = totalGroups;
        for (int i = totalGroups - 1; i >= 0; i--) {
            List<AgentMessage> group = prunedGroups.get(i);
            int groupCost = estimateGroupTokens(group);
            if (!keptReversed.isEmpty() && usedTokens + groupCost > historyBudgetTokens) {
                break;
            }
            keptReversed.add(group);
            usedTokens += groupCost;
            firstKeptGroupIndex = i;
        }
        Collections.reverse(keptReversed);

        List<AgentMessage> flattenedKept = new ArrayList<>();
        for (List<AgentMessage> group : keptReversed) {
            flattenedKept.addAll(group);
        }

        // Step 3: 对被淘汰的早期回合组生成结构化有界滚动摘要
        String summary = null;
        if (firstKeptGroupIndex > 0) {
            summary = buildRollingSummary(prunedGroups.subList(0, firstKeptGroupIndex));
        }

        return new CompactedHistory(
                List.copyOf(flattenedKept),
                summary,
                firstKeptGroupIndex,
                prunedCount);
    }

    /**
     * 按原子回合边界分组：每次遇到 USER 消息即开启新回合组；
     * 紧随其后的 ASSISTANT(tool_calls) -> TOOL* -> ASSISTANT(final) 全部绑定在同一原子组内。
     */
    @NonNull
    static List<List<AgentMessage>> splitIntoAtomicTurnGroups(@NonNull List<AgentMessage> history) {
        List<List<AgentMessage>> groups = new ArrayList<>();
        List<AgentMessage> current = null;
        for (AgentMessage msg : history) {
            if (msg.role() == AgentMessage.Role.USER) {
                current = new ArrayList<>();
                groups.add(current);
                current.add(msg);
            } else {
                if (current == null) {
                    current = new ArrayList<>();
                    groups.add(current);
                }
                current.add(msg);
            }
        }
        return groups;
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
        for (ContentPart part : toolMsg.parts()) {
            if (part instanceof ContentPart.ToolOutput out) {
                String head = out.resultJson().length() > 140
                        ? out.resultJson().substring(0, 140).replace("\"", "'")
                        : out.resultJson().replace("\"", "'");
                String stub = "{\"pruned\":true,\"tool\":\"" + out.toolName()
                        + "\",\"had_media\":" + hasMedia
                        + ",\"preview\":\"" + head + "\"}";
                compactParts.add(new ContentPart.ToolOutput(out.callId(), out.toolName(), stub, out.error()));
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

    private static int estimateGroupTokens(@NonNull List<AgentMessage> group) {
        int sum = 0;
        for (AgentMessage msg : group) {
            int msgChars = msg.plainText().length();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    msgChars += inv.toolName().length() + inv.argumentsJson().length();
                } else if (part instanceof ContentPart.ToolOutput out) {
                    msgChars += out.toolName().length() + out.resultJson().length();
                } else if (part instanceof ContentPart.Image) {
                    // 图像附件按保守 256 tokens 计入注意力预算
                    sum += 256;
                }
            }
            sum += Math.max(8, ContextAssembler.estimateTokens("x".repeat(Math.min(msgChars, 64_000))));
        }
        return sum;
    }

    @Nullable
    private static String buildRollingSummary(@NonNull List<List<AgentMessage>> evictedGroups) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("Earlier compacted turns (").append(evictedGroups.size()).append(" turns):");
        for (int i = 0; i < evictedGroups.size(); i++) {
            String userSnippet = "";
            String assistantSnippet = "";
            for (AgentMessage msg : evictedGroups.get(i)) {
                String txt = msg.plainText().trim().replace('\n', ' ');
                if (txt.isEmpty()) {
                    continue;
                }
                if (msg.role() == AgentMessage.Role.USER && userSnippet.isEmpty()) {
                    userSnippet = clip(txt, 90);
                } else if (msg.role() == AgentMessage.Role.ASSISTANT) {
                    assistantSnippet = clip(txt, 110);
                }
            }
            if (userSnippet.isEmpty() && assistantSnippet.isEmpty()) {
                continue;
            }
            String line = "\n- U: " + userSnippet + (assistantSnippet.isEmpty() ? "" : " | A: " + assistantSnippet);
            if (sb.length() + line.length() > MAX_COMPACTION_SUMMARY_CHARS) {
                sb.append("\n- ...(older turns omitted)");
                break;
            }
            sb.append(line);
        }
        String built = sb.toString().trim();
        return built.isEmpty() ? null : built;
    }

    @NonNull
    private static String clip(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
