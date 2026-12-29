package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.telemetry.AgentSpan;

import java.util.List;

/**
 * 平台级治理与可观测控制面（全局开关、网络可达性、音频焦点、低功耗与状态订阅）。
 */
public interface GovernanceApi {

    void setGlobalEnabled(boolean enabled);

    boolean isGlobalEnabled();

    void setNetworkAvailable(boolean available);

    void setAudioFocus(boolean focused);

    void setPowerSaveMode(boolean lowPower);

    @NonNull
    AgentRuntimeSnapshot snapshot();

    @NonNull
    AgentSubscription observe(@NonNull RuntimeObserver observer);

    @NonNull
    List<AgentSpan> recentTraces();

    @NonNull
    default List<PolicyAuditRecord> recentPolicyAudits() {
        return List.of();
    }
}
