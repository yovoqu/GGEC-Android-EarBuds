package com.yovo.biz_agent.internal.kernel.turn;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 纯函数多轮会话历史归约器（零 I/O、零线程状态，支持完整单条删除/分叉/恢复/标题派生）。
 */
final class TurnHistoryReducer {

    private TurnHistoryReducer() {
    }

    @NonNull
    static AgentSessionRecord appendUserMessage(
            @NonNull AgentSessionRecord record,
            @NonNull AgentMessage userMsg,
            @NonNull String plainText,
            long nowMs) {
        List<AgentMessage> nextMsgs = new ArrayList<>(record.messages());
        nextMsgs.add(userMsg);
        String nextTitle = record.title();
        if ((nextTitle == null || nextTitle.isBlank()) && !plainText.isBlank()) {
            nextTitle = deriveTitle(plainText);
        }
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), nextTitle, nextMsgs,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    @Nullable
    static AgentSessionRecord stopStreamingTail(@NonNull AgentSessionRecord record, long nowMs) {
        List<AgentMessage> msgs = new ArrayList<>(record.messages());
        if (msgs.isEmpty()) {
            return null;
        }
        int lastIdx = msgs.size() - 1;
        AgentMessage last = msgs.get(lastIdx);
        if (last.role() != AgentMessage.Role.ASSISTANT
                || (last.status() != AgentMessage.Status.STREAMING && last.status() != AgentMessage.Status.PENDING)) {
            return null;
        }
        msgs.set(lastIdx, last.withPartsAndStatus(
                last.parts(), AgentMessage.Status.STOPPED, last.usage(), null,
                AgentMessage.FinishReason.CANCELLED, nowMs));
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), msgs,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    @Nullable
    static AgentSessionRecord pruneForRegenerate(@NonNull AgentSessionRecord record, long nowMs) {
        List<AgentMessage> msgs = new ArrayList<>(record.messages());
        while (!msgs.isEmpty() && msgs.get(msgs.size() - 1).role() != AgentMessage.Role.USER) {
            msgs.remove(msgs.size() - 1);
        }
        if (msgs.isEmpty()) {
            return null;
        }
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), msgs,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    @Nullable
    static AgentSessionRecord branchOnEdit(
            @NonNull AgentSessionRecord record,
            @NonNull String userMessageId,
            @NonNull List<ContentPart> newParts,
            @NonNull String agentId,
            long nowMs) {
        List<AgentMessage> kept = new ArrayList<>();
        boolean found = false;
        for (AgentMessage m : record.messages()) {
            if (m.id().equals(userMessageId) && m.role() == AgentMessage.Role.USER) {
                kept.add(new AgentMessage(
                        m.id(), AgentMessage.Role.USER, newParts, AgentMessage.Status.COMPLETE,
                        agentId, null, AgentUsage.EMPTY, null, null, m.createdAtMs(), nowMs));
                found = true;
                break;
            }
            kept.add(m);
        }
        if (!found) {
            return null;
        }
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), kept,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    /** 删除指定单条消息（同时清理紧随其后隶属于该工具调用轮次的孤立 TOOL 输出）。 */
    @Nullable
    static AgentSessionRecord deleteMessage(
            @NonNull AgentSessionRecord record,
            @NonNull String messageId,
            long nowMs) {
        List<AgentMessage> kept = new ArrayList<>(record.messages().size());
        boolean removed = false;
        boolean skipFollowingTools = false;
        for (AgentMessage m : record.messages()) {
            if (m.id().equals(messageId)) {
                removed = true;
                skipFollowingTools = (m.role() == AgentMessage.Role.ASSISTANT);
                continue;
            }
            if (skipFollowingTools && m.role() == AgentMessage.Role.TOOL) {
                continue;
            }
            skipFollowingTools = false;
            kept.add(m);
        }
        if (!removed) {
            return null;
        }
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), kept,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    @NonNull
    static AgentSessionRecord appendExternalTurns(
            @Nullable AgentSessionRecord existing,
            @NonNull String agentId,
            @NonNull List<AgentMessage> externalMessages,
            @Nullable String fallbackAgentId,
            long nowMs) {
        AgentSessionRecord base = existing != null
                ? existing
                : AgentSessionRecord.empty(
                "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                fallbackAgentId != null ? fallbackAgentId : agentId,
                nowMs);
        List<AgentMessage> next = new ArrayList<>(base.messages());
        Set<String> existingIds = new HashSet<>(base.messages().size());
        for (AgentMessage m : base.messages()) {
            existingIds.add(m.id());
        }
        for (AgentMessage ext : externalMessages) {
            if (existingIds.add(ext.id())) {
                next.add(ext);
            }
        }
        String title = base.title();
        if (title == null || title.isBlank()) {
            for (AgentMessage m : externalMessages) {
                if (m.role() == AgentMessage.Role.USER && !m.plainText().isBlank()) {
                    title = deriveTitle(m.plainText());
                    break;
                }
            }
        }
        return new AgentSessionRecord(
                base.sessionId(), base.primaryAgentId(), title, next,
                base.metadata(), base.createdAtMs(), nowMs, base.pinned());
    }

    @NonNull
    static AgentSessionRecord replaceMessageParts(
            @NonNull AgentSessionRecord record,
            @NonNull String msgId,
            @NonNull List<ContentPart> parts,
            @NonNull AgentMessage.Status status,
            @NonNull AgentUsage usage,
            @Nullable AgentError error,
            @Nullable AgentMessage.FinishReason finish,
            long nowMs) {
        List<AgentMessage> msgs = new ArrayList<>(record.messages());
        for (int i = msgs.size() - 1; i >= 0; i--) {
            if (msgs.get(i).id().equals(msgId)) {
                msgs.set(i, msgs.get(i).withPartsAndStatus(parts, status, usage, error, finish, nowMs));
                break;
            }
        }
        return new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), msgs,
                record.metadata(), record.createdAtMs(), nowMs, record.pinned());
    }

    @NonNull
    static AgentSessionRecord recoverInterrupted(@NonNull AgentSessionRecord loaded) {
        boolean changed = false;
        List<AgentMessage> next = new ArrayList<>(loaded.messages().size());
        for (AgentMessage m : loaded.messages()) {
            if (m.status() == AgentMessage.Status.STREAMING || m.status() == AgentMessage.Status.PENDING) {
                next.add(m.withPartsAndStatus(
                        m.parts(), AgentMessage.Status.INTERRUPTED, m.usage(), m.error(),
                        AgentMessage.FinishReason.CANCELLED, m.updatedAtMs()));
                changed = true;
            } else {
                next.add(m);
            }
        }
        if (!changed) {
            return loaded;
        }
        return new AgentSessionRecord(
                loaded.sessionId(), loaded.primaryAgentId(), loaded.title(), next,
                loaded.metadata(), loaded.createdAtMs(), loaded.updatedAtMs(), loaded.pinned());
    }

    @NonNull
    static String extractPlainText(@NonNull List<ContentPart> parts) {
        StringBuilder sb = new StringBuilder();
        for (ContentPart p : parts) {
            if (p instanceof ContentPart.Text t) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(t.text());
            }
        }
        return sb.toString();
    }

    @NonNull
    static String latestUserQuery(@NonNull List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == AgentMessage.Role.USER) {
                return messages.get(i).plainText();
            }
        }
        return "";
    }

    @NonNull
    static String deriveTitle(@NonNull String text) {
        String clean = text.replace("\r", " ").replace("\n", " ").trim();
        return clean.length() > 24 ? clean.substring(0, 24) : clean;
    }

    @NonNull
    static String newMessageId() {
        return "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
