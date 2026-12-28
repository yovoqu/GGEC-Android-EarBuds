package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.spi.AgentPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 会话主控 Agent 原子交接路由器：
 * <ul>
 *   <li>校验目标 Agent 已在 {@link AgentRegistry} 注册（支持按精确 ID 或能力标签解析）；</li>
 *   <li>通过 {@link BudgetGovernor} 强约束单 Run Handoff 深度上限（默认 <= 4），杜绝乒乓死循环；</li>
 *   <li>完整记录单 Run 的交接轨迹供观测与审计。</li>
 * </ul>
 */
public final class HandoffRouter {

    public static final String CODE_TARGET_NOT_FOUND = "TARGET_AGENT_NOT_FOUND";
    public static final String CODE_MAX_DEPTH_EXCEEDED = "MAX_HANDOFF_DEPTH_EXCEEDED";

    public record HandoffRecord(
            @NonNull String fromAgentId,
            @NonNull String toAgentId,
            @NonNull String summary,
            @NonNull Map<String, String> stateDelta,
            int depth,
            long timestampMs) {

        public HandoffRecord {
            Objects.requireNonNull(fromAgentId, "fromAgentId");
            Objects.requireNonNull(toAgentId, "toAgentId");
            Objects.requireNonNull(summary, "summary");
            stateDelta = Map.copyOf(Objects.requireNonNull(stateDelta, "stateDelta"));
        }
    }

    public sealed interface HandoffDecision {
        record Switched(
                @NonNull AgentPlugin targetPlugin,
                @NonNull HandoffRecord record) implements HandoffDecision {
            public Switched {
                Objects.requireNonNull(targetPlugin, "targetPlugin");
                Objects.requireNonNull(record, "record");
            }
        }

        record Rejected(@NonNull String code, @NonNull String reason) implements HandoffDecision {
            public Rejected {
                Objects.requireNonNull(code, "code");
                Objects.requireNonNull(reason, "reason");
            }
        }
    }

    private final AgentRegistry agentRegistry;
    private final AgentClock clock;
    private final List<HandoffRecord> trail = new ArrayList<>();

    public HandoffRouter(@NonNull AgentRegistry agentRegistry, @NonNull AgentClock clock) {
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @NonNull
    public synchronized HandoffDecision resolveHandoff(
            @NonNull String currentAgentId,
            @NonNull ToolOutcome.Handoff handoff,
            @NonNull BudgetGovernor budgetGovernor) {
        Objects.requireNonNull(currentAgentId, "currentAgentId");
        Objects.requireNonNull(handoff, "handoff");
        Objects.requireNonNull(budgetGovernor, "budgetGovernor");

        BudgetGovernor.CheckResult budgetCheck = budgetGovernor.checkBeforeHandoff();
        if (budgetCheck instanceof BudgetGovernor.CheckResult.Exceeded exceeded) {
            return new HandoffDecision.Rejected(CODE_MAX_DEPTH_EXCEEDED, exceeded.reason());
        }

        String targetKey = handoff.targetCapabilityOrAgentId();
        AgentPlugin targetPlugin = agentRegistry.find(targetKey);
        if (targetPlugin == null) {
            targetPlugin = agentRegistry.findByCapability(targetKey);
        }
        if (targetPlugin == null) {
            return new HandoffDecision.Rejected(
                    CODE_TARGET_NOT_FOUND,
                    "Handoff target agent or capability not registered: " + targetKey);
        }

        int newDepth = budgetGovernor.recordHandoff();
        HandoffRecord record = new HandoffRecord(
                currentAgentId,
                targetPlugin.spec().descriptor().id(),
                handoff.summary(),
                handoff.stateDelta(),
                newDepth,
                clock.nowMs());
        trail.add(record);
        return new HandoffDecision.Switched(targetPlugin, record);
    }

    @NonNull
    public synchronized List<HandoffRecord> trail() {
        return List.copyOf(trail);
    }
}
