package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * HITL 人工审批策略引擎：
 * <ul>
 *   <li><b>零信任风险提权</b>：来自 {@link ToolOrigin#EXTERNAL_MCP} 且 {@code destructive=true} 或 {@code openWorld=true} 的工具，
 *       强制将有效风险底线提升至 {@code TIER_1_STATE_MUTATING}（MEDIUM）或 {@code TIER_2_CONSEQUENTIAL_HITL}（HIGH），
 *       绝不盲信远端自报低风险；</li>
 *   <li><b>会话级策略记忆缓存</b>：按 {@code (sessionId, toolName)} 记忆 {@code ALLOW_SESSION} / {@code DENY_ALWAYS}；</li>
 *   <li><b>超时自动安全拒签</b>：挂起票据默认 60s 到期自动转为 {@code TIMED_OUT -> HUMAN_REJECTED}，绝不默认放行。</li>
 * </ul>
 */
public final class HitlPolicyEngine {

    public static final long DEFAULT_APPROVAL_TIMEOUT_MS = 60_000L;

    /** 策略评估结论。 */
    public sealed interface Evaluation {
        record Approved(@NonNull ToolRiskTier effectiveRiskTier, boolean fromSessionPolicy) implements Evaluation {
        }

        record DeniedByPolicy(@NonNull ToolRiskTier effectiveRiskTier, @NonNull String reason) implements Evaluation {
        }

        record RequiresApproval(@NonNull ToolRiskTier effectiveRiskTier) implements Evaluation {
        }
    }

    /** 已裁决票据（含原始审批载荷、最终裁决与调用方挂载上下文）。 */
    public record ResolvedTicket<T>(
            @NonNull PendingApproval approval,
            @NonNull ApprovalResolution resolution,
            @NonNull T attachment) {
    }

    /** 被取消的票据。 */
    public record CancelledTicket<T>(
            @NonNull PendingApproval approval,
            @NonNull T attachment) {
    }

    /** 票据异步终态监听（到期拒签、运行/会话撤销）。 */
    public interface TicketResolutionListener {
        void onTicketExpired(@NonNull ResolvedTicket<?> ticket);

        void onTicketRevoked(@NonNull CancelledTicket<?> ticket);
    }

    private enum SessionRule {
        ALLOW_SESSION,
        DENY_ALWAYS
    }

    private record PolicyKey(@NonNull String sessionId, @NonNull String toolName) {
    }

    private static final class PendingEntry<T> {
        final PendingApproval approval;
        final String runId;
        final long expiresAtMs;
        final T attachment;
        final Consumer<ResolvedTicket<T>> onTimeout;
        @Nullable
        volatile ScheduledFuture<?> timeoutFuture;

        PendingEntry(
                @NonNull PendingApproval approval,
                @NonNull String runId,
                long expiresAtMs,
                @NonNull T attachment,
                @NonNull Consumer<ResolvedTicket<T>> onTimeout) {
            this.approval = approval;
            this.runId = runId;
            this.expiresAtMs = expiresAtMs;
            this.attachment = attachment;
            this.onTimeout = onTimeout;
        }
    }

    private final AgentClock clock;
    @Nullable
    private final ScheduledExecutorService timerExecutor;
    private final ToolRiskTier approvalThreshold;
    private final long defaultApprovalTimeoutMs;
    private final Map<String, Long> perToolTimeoutsMs = new ConcurrentHashMap<>();
    private final Map<PolicyKey, SessionRule> sessionPolicies = new ConcurrentHashMap<>();
    private final Map<String, PendingEntry<?>> pendingTickets = new ConcurrentHashMap<>();
    @Nullable
    private volatile TicketResolutionListener ticketResolutionListener;

    public void setTicketResolutionListener(@Nullable TicketResolutionListener listener) {
        this.ticketResolutionListener = listener;
    }

    public HitlPolicyEngine(
            @NonNull AgentClock clock,
            @Nullable ScheduledExecutorService timerExecutor) {
        this(clock, timerExecutor, ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, DEFAULT_APPROVAL_TIMEOUT_MS);
    }

    public HitlPolicyEngine(
            @NonNull AgentClock clock,
            @Nullable ScheduledExecutorService timerExecutor,
            @NonNull ToolRiskTier approvalThreshold,
            long defaultApprovalTimeoutMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timerExecutor = timerExecutor;
        this.approvalThreshold = Objects.requireNonNull(approvalThreshold, "approvalThreshold");
        this.defaultApprovalTimeoutMs = Math.max(50L, defaultApprovalTimeoutMs);
    }

    public void setToolApprovalTimeoutMs(@NonNull String toolName, long timeoutMs) {
        Objects.requireNonNull(toolName, "toolName");
        perToolTimeoutsMs.put(toolName, Math.max(50L, timeoutMs));
    }

    /**
     * 计算工具的零信任有效风险等级。
     * <p>
     * 规则：来自 {@link ToolOrigin#EXTERNAL_MCP} 的工具：
     * <ul>
     *   <li>若 {@code destructive=true}，强制提权至 {@link ToolRiskTier#TIER_2_CONSEQUENTIAL_HITL}（HIGH）；</li>
     *   <li>若 {@code openWorld=true} 且非只读（{@code !readOnly}），强制提权至 {@link ToolRiskTier#TIER_2_CONSEQUENTIAL_HITL}（HIGH）；</li>
     *   <li>若 {@code openWorld=true} 且只读（{@code readOnly=true}），有效风险底线强制提升至 {@link ToolRiskTier#TIER_1_STATE_MUTATING}（MEDIUM）。</li>
     * </ul>
     */
    @NonNull
    public ToolRiskTier effectiveRiskTier(@NonNull ToolSpec spec) {
        Objects.requireNonNull(spec, "spec");
        ToolRiskTier tier = spec.riskTier();
        if (spec.origin() == ToolOrigin.EXTERNAL_MCP) {
            if (spec.annotations().destructive()) {
                return ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL;
            }
            if (spec.annotations().openWorld()) {
                if (!spec.annotations().readOnly()) {
                    return ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL;
                }
                return maxTier(tier, ToolRiskTier.TIER_1_STATE_MUTATING);
            }
        }
        return tier;
    }

    /**
     * 评估在给定会话下调用指定工具是否可直接放行、被会话策略拒绝或需要挂起人工审批。
     */
    @NonNull
    public Evaluation evaluate(@NonNull String sessionId, @NonNull ToolSpec spec) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(spec, "spec");
        ToolRiskTier effective = effectiveRiskTier(spec);
        SessionRule rule = sessionPolicies.get(new PolicyKey(sessionId, spec.name()));
        if (rule == SessionRule.DENY_ALWAYS) {
            return new Evaluation.DeniedByPolicy(
                    effective,
                    "Tool '" + spec.name() + "' is blocked by session DENY_ALWAYS policy");
        }
        if (rule == SessionRule.ALLOW_SESSION) {
            return new Evaluation.Approved(effective, true);
        }
        if (effective.ordinal() >= approvalThreshold.ordinal()) {
            return new Evaluation.RequiresApproval(effective);
        }
        return new Evaluation.Approved(effective, false);
    }

    /**
     * 创建挂起审批票据并启动超时默认安全拒签定时任务。
     */
    @NonNull
    public <T> PendingApproval createTicket(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String callId,
            @NonNull ToolSpec spec,
            @NonNull String argumentsJson,
            @NonNull T attachment,
            @NonNull Consumer<ResolvedTicket<T>> onTimeout) {
        return createTicket(sessionId, "", agentId, callId, spec, argumentsJson, attachment, onTimeout);
    }

    /**
     * 创建绑定 {@code runId} 的挂起审批票据并启动超时默认安全拒签定时任务。
     */
    @NonNull
    public <T> PendingApproval createTicket(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String agentId,
            @NonNull String callId,
            @NonNull ToolSpec spec,
            @NonNull String argumentsJson,
            @NonNull T attachment,
            @NonNull Consumer<ResolvedTicket<T>> onTimeout) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(argumentsJson, "argumentsJson");
        Objects.requireNonNull(attachment, "attachment");
        Objects.requireNonNull(onTimeout, "onTimeout");

        long now = clock.nowMs();
        long timeoutMs = perToolTimeoutsMs.getOrDefault(spec.name(), defaultApprovalTimeoutMs);
        ToolRiskTier effectiveRisk = effectiveRiskTier(spec);
        String ticketId = UUID.randomUUID().toString();
        PendingApproval approval = new PendingApproval(
                ticketId,
                runId,
                sessionId,
                agentId,
                callId,
                spec.name(),
                argumentsJson,
                effectiveRisk,
                now);
        PendingEntry<T> entry = new PendingEntry<>(approval, runId, now + timeoutMs, attachment, onTimeout);
        pendingTickets.put(ticketId, entry);

        if (timerExecutor != null) {
            try {
                entry.timeoutFuture = timerExecutor.schedule(
                        () -> expireTicketIfStillPending(ticketId),
                        timeoutMs,
                        TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException ignored) {
                // 调度器已关闭时跳过定时任务，避免抛出未捕获异常；可通过 sweepExpired/shutdown 清理
            }
        }
        return approval;
    }

    /**
     * 受理人工审批裁决；若票据按时钟已到期，则强制转为 {@link ApprovalDecisionKind#TIMED_OUT}（Fail-Closed）。
     */
    @Nullable
    @SuppressWarnings("unchecked")
    public <T> ResolvedTicket<T> resolve(@NonNull ApprovalResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        PendingEntry<T> entry = (PendingEntry<T>) pendingTickets.remove(resolution.ticketId());
        if (entry == null) {
            return null;
        }
        cancelFuture(entry.timeoutFuture);

        long now = clock.nowMs();
        ApprovalResolution effectiveResolution = now >= entry.expiresAtMs
                ? ApprovalResolution.timedOut(entry.approval.approvalId())
                : resolution;

        recordSessionRuleIfApplicable(entry.approval, effectiveResolution.decision());
        return new ResolvedTicket<>(entry.approval, effectiveResolution, entry.attachment);
    }

    /**
     * 主动扫描并自动拒签所有按 {@link AgentClock} 已超时的挂起票据（便于确定性时钟单测与周期清扫）。
     */
    public int sweepExpired() {
        long now = clock.nowMs();
        List<String> expiredIds = new ArrayList<>();
        for (Map.Entry<String, PendingEntry<?>> pair : pendingTickets.entrySet()) {
            if (now >= pair.getValue().expiresAtMs) {
                expiredIds.add(pair.getKey());
            }
        }
        int count = 0;
        for (String id : expiredIds) {
            if (expireTicketIfStillPending(id)) {
                count++;
            }
        }
        return count;
    }

    @NonNull
    public List<PendingApproval> listPendingApprovals() {
        sweepExpired();
        List<PendingApproval> list = new ArrayList<>(pendingTickets.size());
        for (PendingEntry<?> entry : pendingTickets.values()) {
            list.add(entry.approval);
        }
        list.sort(Comparator.comparingLong(PendingApproval::createdAtMs)
                .thenComparing(PendingApproval::approvalId));
        return List.copyOf(list);
    }

    @NonNull
    public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        sweepExpired();
        List<PendingApproval> list = new ArrayList<>();
        for (PendingEntry<?> entry : pendingTickets.values()) {
            if (sessionId.equals(entry.approval.sessionId())) {
                list.add(entry.approval);
            }
        }
        list.sort(Comparator.comparingLong(PendingApproval::createdAtMs)
                .thenComparing(PendingApproval::approvalId));
        return List.copyOf(list);
    }

    /**
     * 取消指定会话下的所有挂起票据并返回供调用方通知取消终态。
     */
    @NonNull
    @SuppressWarnings("unchecked")
    public <T> List<CancelledTicket<T>> cancelSession(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        List<String> matchingIds = new ArrayList<>();
        for (Map.Entry<String, PendingEntry<?>> pair : pendingTickets.entrySet()) {
            if (sessionId.equals(pair.getValue().approval.sessionId())) {
                matchingIds.add(pair.getKey());
            }
        }
        return cancelMatching(matchingIds);
    }

    /**
     * 取消指定运行批次（{@code runId}）下的所有挂起票据并返回供调用方通知撤销终态。
     */
    @NonNull
    public <T> List<CancelledTicket<T>> cancelRun(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        if (runId.isEmpty()) {
            return List.of();
        }
        List<String> matchingIds = new ArrayList<>();
        for (Map.Entry<String, PendingEntry<?>> pair : pendingTickets.entrySet()) {
            if (runId.equals(pair.getValue().runId)) {
                matchingIds.add(pair.getKey());
            }
        }
        return cancelMatching(matchingIds);
    }

    /**
     * 关闭并撤销全部挂起审批票据及其定时任务，防止定时器泄漏。
     */
    @NonNull
    public <T> List<CancelledTicket<T>> shutdown() {
        List<String> allIds = new ArrayList<>(pendingTickets.keySet());
        return cancelMatching(allIds);
    }

    @NonNull
    @SuppressWarnings("unchecked")
    private <T> List<CancelledTicket<T>> cancelMatching(@NonNull List<String> matchingIds) {
        List<CancelledTicket<T>> cancelled = new ArrayList<>(matchingIds.size());
        TicketResolutionListener listener = ticketResolutionListener;
        for (String id : matchingIds) {
            PendingEntry<T> removed = (PendingEntry<T>) pendingTickets.remove(id);
            if (removed != null) {
                cancelFuture(removed.timeoutFuture);
                CancelledTicket<T> ticket = new CancelledTicket<>(removed.approval, removed.attachment);
                cancelled.add(ticket);
                if (listener != null) {
                    listener.onTicketRevoked(ticket);
                }
            }
        }
        return List.copyOf(cancelled);
    }

    public void clearSessionPolicies(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        sessionPolicies.keySet().removeIf(key -> sessionId.equals(key.sessionId()));
    }

    @SuppressWarnings("unchecked")
    private <T> boolean expireTicketIfStillPending(@NonNull String ticketId) {
        PendingEntry<T> entry = (PendingEntry<T>) pendingTickets.remove(ticketId);
        if (entry == null) {
            return false;
        }
        cancelFuture(entry.timeoutFuture);
        ResolvedTicket<T> resolved = new ResolvedTicket<>(
                entry.approval,
                ApprovalResolution.timedOut(entry.approval.approvalId()),
                entry.attachment);
        entry.onTimeout.accept(resolved);
        TicketResolutionListener listener = ticketResolutionListener;
        if (listener != null) {
            listener.onTicketExpired(resolved);
        }
        return true;
    }

    private void recordSessionRuleIfApplicable(
            @NonNull PendingApproval approval,
            @NonNull ApprovalDecisionKind decision) {
        PolicyKey key = new PolicyKey(approval.sessionId(), approval.toolName());
        if (decision == ApprovalDecisionKind.ALLOW_SESSION) {
            sessionPolicies.put(key, SessionRule.ALLOW_SESSION);
        } else if (decision == ApprovalDecisionKind.DENY_ALWAYS) {
            sessionPolicies.put(key, SessionRule.DENY_ALWAYS);
        }
    }

    private static void cancelFuture(@Nullable ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    @NonNull
    private static ToolRiskTier maxTier(@NonNull ToolRiskTier a, @NonNull ToolRiskTier b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
