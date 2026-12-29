package com.yovo.biz_agent.internal.kernel.acp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AcpApi;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.kernel.core.GuardrailEvaluator;
import com.yovo.biz_agent.internal.kernel.core.ReasoningLoop;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.realtime.TestToolPort;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.model.acp.AcpRequest;
import com.yovo.biz_agent.model.acp.AcpResponse;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.ContextBudgetReport;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.api.ModelPoolPort;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** 验证 {@link InProcessAcpGateway} 全方法契约及统一 {@link YoBotAgentPlugin} 多通道能力。 */
public final class InProcessAcpGatewayTest {

    @Test
    public void unifiedYoBotSupportsAllChannelsAndFiveModelRoles() {
        YoBotAgentPlugin plugin = new YoBotAgentPlugin();
        assertEquals(YoBotAgentPlugin.AGENT_ID, plugin.spec().descriptor().id());
        assertTrue(plugin.supportedChannels().containsAll(Set.of(
                "TEXT_CONCURRENT", "AUDIO_REALTIME", "AMBIENT_COMPANION", "BACKGROUND_PROACTIVE")));
        assertTrue(plugin.spec().descriptor().capabilityTags().containsAll(Set.of(
                YoBotAgentPlugin.CAPABILITY_PERSONAL_AGENT,
                YoBotAgentPlugin.CAPABILITY_TEXT_CHAT,
                YoBotAgentPlugin.CAPABILITY_AMBIENT_COMPANION,
                YoBotAgentPlugin.CAPABILITY_VOICE_DIALOG,
                YoBotAgentPlugin.CAPABILITY_BACKGROUND_PROACTIVE,
                YoBotAgentPlugin.CAPABILITY_DEEP_REASONING)));
        assertTrue(plugin.spec().modelSlots().containsKey(ModelRole.PRIMARY));
        assertTrue(plugin.spec().modelSlots().containsKey(ModelRole.REASONER));
        assertTrue(plugin.spec().modelSlots().containsKey(ModelRole.UTILITY_FAST));
        assertTrue(plugin.spec().modelSlots().containsKey(ModelRole.EXTRACTION));
        assertTrue(plugin.spec().modelSlots().containsKey(ModelRole.EMBEDDING));
    }

    @Test
    public void acpGatewayHandlesSessionNodeInvokeAndUnknownMethod() throws Exception {
        Map<String, AgentSessionRecord> storeMap = new ConcurrentHashMap<>();
        SessionStore store = new SessionStore() {
            @NonNull
            @Override
            public List<AgentSessionSummary> listSummaries() {
                return List.of();
            }

            @Nullable
            @Override
            public AgentSessionRecord load(@NonNull String sessionId) {
                return storeMap.get(sessionId);
            }

            @Override
            public void save(@NonNull AgentSessionRecord record) {
                storeMap.put(record.sessionId(), record);
            }

            @Override
            public void delete(@NonNull String sessionId) {
                storeMap.remove(sessionId);
            }
        };

        AtomicReference<String> lastPrompt = new AtomicReference<>();
        ConversationApi convApi = new ConversationApi() {
            @NonNull
            @Override
            public String create(@NonNull String agentId) {
                storeMap.put("acp_s1", AgentSessionRecord.empty("acp_s1", agentId, 1L));
                return "acp_s1";
            }

            @Override
            public void openOrLoad(@NonNull String sessionId, @NonNull String defaultAgentId) {
            }

            @Override
            public void sendUserMessage(@NonNull String sessionId, @NonNull List<ContentPart> parts, @Nullable ModelRef modelOverride) {
                lastPrompt.set(((ContentPart.Text) parts.get(0)).text());
            }

            @Override
            public void stopGeneration(@NonNull String sessionId) {
            }

            @Override
            public void regenerateLastTurn(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
            }

            @Override
            public void continueGeneration(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
            }

            @Override
            public void editAndBranch(@NonNull String sessionId, @NonNull String userMessageId,
                                      @NonNull List<ContentPart> newParts, @Nullable ModelRef modelOverride) {
            }

            @Override
            public void deleteMessage(@NonNull String sessionId, @NonNull String messageId) {
            }

            @Override
            public void rename(@NonNull String sessionId, @NonNull String newTitle) {
            }

            @Override
            public void delete(@NonNull String sessionId) {
            }

            @Override
            public void clearAll(@NonNull String defaultAgentId) {
            }

            @Override
            public void refreshHistory() {
            }
        };

        WorkflowApi wfApi = new WorkflowApi() {
            @Override
            public void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson) {
            }

            @Override
            public void registerGraph(@NonNull WorkflowDefinition graph) {
            }

            @NonNull
            @Override
            public String startGraph(@NonNull String graphId, @NonNull Map<String, Object> inputs) {
                return "";
            }

            @Override
            public void resumeGraph(@NonNull String runId, @NonNull WorkflowCommand.Resume command) {
            }

            @Override
            public void cancelGraph(@NonNull String runId, @NonNull String reason) {
            }

            @Nullable
            @Override
            public WorkflowStateSnapshot getGraphSnapshot(@NonNull String runId) {
                return null;
            }

            @NonNull
            @Override
            public String submitBackgroundTask(@Nullable String sessionId, @NonNull String agentId,
                                               @NonNull String description, int urgency, @NonNull Callable<String> work) {
                return "";
            }

            @NonNull
            @Override
            public List<BackgroundTask> listBackgroundTasks() {
                return List.of();
            }

            @Override
            public void registerRoutine(@NonNull RoutineSpec routine) {
            }

            @Override
            public void unregisterRoutine(@NonNull String routineId) {
            }

            @Override
            public void triggerHeartbeatNow() {
            }
        };

        TestToolPort toolPort = new TestToolPort(new DefaultToolRegistry());
        ModelPoolPort emptyPool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of();
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of();
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                return null;
            }

            @Nullable
            @Override
            public String userCustomInstructions() {
                return null;
            }

            @Override
            public boolean isMemoryEnabled() {
                return false;
            }
        };
        ModelGatewayPort stubGateway = new ModelGatewayPort() {
            @NonNull
            @Override
            public com.yovo.biz_agent.api.AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                return com.yovo.biz_agent.api.AgentSubscription.NO_OP;
            }

            @NonNull
            @Override
            public RealtimeChannel openRealtime(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull RealtimeOpenRequest request,
                    @NonNull RealtimeListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        ContextBudgetReport emptyReport = new ContextBudgetReport(
                32_000, 24_000, 0, 0, 0, 0, false, false, false,
                ContextBudgetReport.PressureZone.HEALTHY_GREEN);
        ContextPort stubContext = new ContextPort() {
            @NonNull
            @Override
            public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
                return new AssembledPrompt(List.of(), request.fullHistory(), emptyReport, null, "k");
            }

            @NonNull
            @Override
            public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
                return new AssembledPrompt(List.of(), List.of(), emptyReport, null, "k");
            }

            @Override
            public void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
            }

            @Nullable
            @Override
            public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
                return null;
            }

            @Override
            public void clearSession(@NonNull String sessionId) {
            }
        };
        ReasoningLoop loop = new ReasoningLoop(
                stubContext, toolPort, stubGateway,
                new ModelRouter(emptyPool, new EndpointCircuitBreaker(() -> 1L)),
                new DefaultAgentRegistry(), store, null, () -> 1L, AgentLogger.SILENT,
                GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE);
        RunCoordinator coordinator = new RunCoordinator(loop, toolPort, () -> 1L, AgentLogger.SILENT, Runnable::run);

        try (InProcessAcpGateway gateway = new InProcessAcpGateway(
                convApi, coordinator, wfApi, store, AgentLogger.SILENT, YoBotAgentPlugin.AGENT_ID)) {
            AcpResponse newRes = gateway.dispatch(AcpRequest.of("1", AcpApi.METHOD_SESSION_NEW, "{}")).get(2, TimeUnit.SECONDS);
            assertTrue(newRes.isSuccess());
            assertTrue(newRes.resultJson().contains("acp_s1"));

            AcpResponse loadRes = gateway.dispatch(
                    AcpRequest.of("2", AcpApi.METHOD_SESSION_LOAD, "{\"sessionId\":\"acp_s1\"}")).get(2, TimeUnit.SECONDS);
            assertTrue(loadRes.isSuccess());
            assertTrue(loadRes.resultJson().contains("\"found\":true"));

            AcpResponse promptRes = gateway.dispatch(
                    AcpRequest.of("3", AcpApi.METHOD_SESSION_PROMPT, "{\"sessionId\":\"acp_s1\",\"text\":\"Hello ACP\"}")).get(2, TimeUnit.SECONDS);
            assertTrue(promptRes.isSuccess());
            assertEquals("Hello ACP", lastPrompt.get());

            gateway.setNodeInvokeHandler((nodeId, action, params) ->
                    CompletableFuture.completedFuture("{\"node\":\"" + nodeId + "\",\"action\":\"" + action + "\"}"));
            AcpResponse nodeRes = gateway.dispatch(
                    AcpRequest.of("4", AcpApi.METHOD_NODE_INVOKE, "{\"nodeId\":\"n1\",\"action\":\"ping\"}")).get(2, TimeUnit.SECONDS);
            assertTrue(nodeRes.isSuccess());
            assertTrue(nodeRes.resultJson().contains("\"node\":\"n1\""));

            AcpResponse unknownRes = gateway.dispatch(
                    AcpRequest.of("5", "unknown/method", "{}")).get(2, TimeUnit.SECONDS);
            assertFalse(unknownRes.isSuccess());
            assertEquals(AcpResponse.AcpError.METHOD_NOT_FOUND, unknownRes.error().code());
        }
    }
}
