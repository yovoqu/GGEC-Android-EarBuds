package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.Subscription;

import java.util.List;
import java.util.function.Consumer;

/**
 * 平台治理、动态模型查询、HITL 审批与记忆/技能/MCP/追踪只读/写控制端口（ISP 窄端口）。
 */
public interface AgentControlPort {

    @NonNull
    List<AgentModelOption> compatibleVoiceModels();

    boolean isGlobalEnabled();

    void setGlobalEnabled(boolean enabled);

    void refreshGlobalEnable();

    /** 当前是否有已连接终端支持设备端 AI 开关控制（纯能力声明，零设备硬编码）。 */
    boolean supportsDeviceAiSwitch();

    /** 订阅设备端 AI 开关能力可用性变化（终端连接/断连时实时推送）。 */
    @NonNull
    Subscription observeDeviceAiSwitchAvailable(@NonNull Consumer<Boolean> listener);

    /** 当前活跃连接终端是否属于穿戴陪伴类终端（决定 AI 消息时机默认值：触摸时 vs 实时对话）。 */
    default boolean isWearableCompanionConnected() {
        return supportsDeviceAiSwitch();
    }

    /** 订阅已连接终端形态画像变化（连接/断连穿戴或耳机终端时实时推送）。 */
    @NonNull
    default Subscription observeWearableProfileConnected(@NonNull Consumer<Boolean> listener) {
        return observeDeviceAiSwitchAvailable(listener);
    }

    void setNetworkAvailable(boolean online);

    @NonNull
    Subscription observeGlobalEnable(@NonNull Consumer<Boolean> listener);

    // ---- HITL 人工审批 ----

    @NonNull
    default List<AgentPendingApproval> pendingApprovals() {
        return List.of();
    }

    @NonNull
    default Subscription observePendingApprovals(@NonNull Consumer<List<AgentPendingApproval>> listener) {
        listener.accept(List.of());
        return () -> {
        };
    }

    default boolean resolveApproval(
            @NonNull String runId,
            @NonNull String approvalId,
            @NonNull AgentApprovalDecision decision,
            @Nullable String editedArgumentsJson,
            @Nullable String reason) {
        return false;
    }

    // ---- 记忆治理（MemoryApi 投影） ----

    default boolean isMemoryEnabled() {
        return false;
    }

    default void setMemoryEnabled(boolean enabled) {
    }

    @NonNull
    default List<AgentMemoryEntry> searchMemory(@NonNull String query, int limit) {
        return List.of();
    }

    default int forgetMemoryByTopic(@NonNull String topic) {
        return 0;
    }

    default void compactMemory() {
    }

    @NonNull
    default String exportMemoryReport() {
        return "";
    }

    // ---- 技能诊断与开关（SkillApi 投影） ----

    @NonNull
    default List<AgentSkillInfo> listSkills() {
        return List.of();
    }

    default void reloadSkills() {
    }

    default void setSkillEnabled(@NonNull String skillName, boolean enabled) {
    }

    // ---- 外部 MCP 服务状态与生命周期（McpApi 投影） ----

    @NonNull
    default List<AgentMcpServerInfo> listMcpServers() {
        return List.of();
    }

    default void connectMcpServer(@NonNull String serverId) {
    }

    default void disconnectMcpServer(@NonNull String serverId) {
    }

    // ---- 主动陪伴触达事件（WakeupApi 投影） ----

    @NonNull
    default Subscription observeProactiveNotifications(
            @NonNull Consumer<AiProactiveNotification> listener) {
        return () -> {
        };
    }

    // ---- Activity View 追踪（GovernanceApi.recentTraces 投影） ----

    @NonNull
    default List<AgentTraceSpan> recentTraces() {
        return List.of();
    }
}
