package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 不可分割的对话原子回合组（{@code USER + [ASSISTANT(tool_calls) + TOOL*]* + ASSISTANT(final)}）。
 * <p>
 * 无论是轻量工具结果清理、增量压缩切分，还是红区硬窗口裁剪，切割点必须严格落在原子回合组（或组内成对的
 * {@code ASSISTANT(tool_calls) + TOOL*} 子单元）边界上，绝对禁止拆散 {@code tool_call}/{@code tool_result} 配对。
 */
public record AtomicTurnGroup(@NonNull List<AgentMessage> messages) {

    public AtomicTurnGroup {
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("AtomicTurnGroup must contain at least one message");
        }
    }

    /**
     * 按原子回合边界切分会话历史：每次遇到 {@link AgentMessage.Role#USER} 开启新回合组，
     * 紧随其后的助手工具调用、工具输出与最终回复均归属同一原子回合组。
     */
    @NonNull
    public static List<AtomicTurnGroup> split(@NonNull List<AgentMessage> history) {
        Objects.requireNonNull(history, "history");
        if (history.isEmpty()) {
            return List.of();
        }
        List<List<AgentMessage>> buckets = new ArrayList<>();
        List<AgentMessage> current = null;
        for (AgentMessage msg : history) {
            if (msg.role() == AgentMessage.Role.USER) {
                current = new ArrayList<>();
                buckets.add(current);
                current.add(msg);
            } else {
                if (current == null) {
                    current = new ArrayList<>();
                    buckets.add(current);
                }
                current.add(msg);
            }
        }
        List<AtomicTurnGroup> groups = new ArrayList<>(buckets.size());
        for (List<AgentMessage> bucket : buckets) {
            groups.add(new AtomicTurnGroup(bucket));
        }
        return List.copyOf(groups);
    }

    /** 将多个原子回合组扁平化为有序消息列表。 */
    @NonNull
    public static List<AgentMessage> flatten(@NonNull List<AtomicTurnGroup> groups) {
        Objects.requireNonNull(groups, "groups");
        if (groups.isEmpty()) {
            return List.of();
        }
        List<AgentMessage> out = new ArrayList<>();
        for (AtomicTurnGroup group : groups) {
            out.addAll(group.messages());
        }
        return List.copyOf(out);
    }

    /**
     * 将单个原子回合组进一步划分为保配对子单元：
     * 每个 {@code ASSISTANT(tool_calls)} 与紧随其后的全部 {@code TOOL} 消息绑定为同一子单元，
     * 其余普通消息各自独立。用于极端红区单回合过长时的兜底安全裁剪。
     */
    @NonNull
    public List<List<AgentMessage>> splitIntoPairedUnits() {
        List<List<AgentMessage>> units = new ArrayList<>();
        int idx = 0;
        int n = messages.size();
        while (idx < n) {
            AgentMessage msg = messages.get(idx);
            if (msg.role() == AgentMessage.Role.ASSISTANT && hasToolInvocation(msg)) {
                List<AgentMessage> pair = new ArrayList<>();
                pair.add(msg);
                idx++;
                while (idx < n && messages.get(idx).role() == AgentMessage.Role.TOOL) {
                    pair.add(messages.get(idx));
                    idx++;
                }
                units.add(List.copyOf(pair));
            } else if (msg.role() == AgentMessage.Role.TOOL && !units.isEmpty()) {
                // 防御性归并：孤立 TOOL 归入前一个单元，避免产生无头 TOOL
                List<AgentMessage> prev = new ArrayList<>(units.get(units.size() - 1));
                prev.add(msg);
                units.set(units.size() - 1, List.copyOf(prev));
                idx++;
            } else {
                units.add(List.of(msg));
                idx++;
            }
        }
        return List.copyOf(units);
    }

    @NonNull
    public String firstMessageId() {
        return messages.get(0).id();
    }

    @NonNull
    public String lastMessageId() {
        return messages.get(messages.size() - 1).id();
    }

    public boolean containsMessageId(@Nullable String messageId) {
        if (messageId == null || messageId.isEmpty()) {
            return false;
        }
        for (AgentMessage msg : messages) {
            if (messageId.equals(msg.id())) {
                return true;
            }
        }
        return false;
    }

    public boolean hasToolOutputs() {
        for (AgentMessage msg : messages) {
            if (msg.role() == AgentMessage.Role.TOOL) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasToolInvocation(@NonNull AgentMessage message) {
        for (ContentPart part : message.parts()) {
            if (part instanceof ContentPart.ToolInvocation) {
                return true;
            }
        }
        return false;
    }

    /** 校验消息序列中所有 {@code TOOL} 消息的 {@code callId} 均在前序 {@code ASSISTANT(ToolInvocation)} 中存在对应声明。 */
    public static boolean hasValidToolPairing(@NonNull List<AgentMessage> sequence) {
        Set<String> declaredCallIds = new LinkedHashSet<>();
        for (AgentMessage msg : sequence) {
            if (msg.role() == AgentMessage.Role.ASSISTANT) {
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolInvocation inv) {
                        declaredCallIds.add(inv.callId());
                    }
                }
            } else if (msg.role() == AgentMessage.Role.TOOL) {
                boolean hasOutput = false;
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolOutput out) {
                        hasOutput = true;
                        if (!declaredCallIds.contains(out.callId())) {
                            return false;
                        }
                    }
                }
                if (!hasOutput && declaredCallIds.isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }
}
