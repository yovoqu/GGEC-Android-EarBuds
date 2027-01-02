package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.session.AgentSessionOrchestrator;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.provider.biz_agent.chat.TextChatAdapter;
import com.ggec.iot.provider.biz_agent.realtime.RealtimeChannelAdapter;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.RuntimeObserver;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class SessionImageLifecycleAdapterTest {

    @Test
    public void textChatAdapterUsesInjectedPrimaryAgentIdAndClearsSessionImageRefsOnDeleteAndClearAll() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        registry.register("text_s1", "img_t1", new byte[]{1}, "image/jpeg", 100L);
        registry.register("text_s2", "img_t2", new byte[]{2}, "image/jpeg", 200L);
        registry.register("rt_s1", "img_rt", new byte[]{3}, "image/jpeg", 300L);

        List<String> createdForAgents = new ArrayList<>();
        AtomicReference<String> clearedAllAgentId = new AtomicReference<>();
        AtomicInteger seq = new AtomicInteger(10);

        ConversationApi conversations = new ConversationApi() {
            @NonNull
            @Override
            public String create(@NonNull String agentId) {
                createdForAgents.add(agentId);
                return "text_new_" + seq.incrementAndGet();
            }

            @Override public void openOrLoad(@NonNull String sessionId, @NonNull String defaultAgentId) {}
            @Override public void sendUserMessage(@NonNull String sessionId, @NonNull List<ContentPart> parts, @Nullable ModelRef modelOverride) {}
            @Override public void stopGeneration(@NonNull String sessionId) {}
            @Override public void regenerateLastTurn(@NonNull String sessionId, @Nullable ModelRef modelOverride) {}
            @Override public void continueGeneration(@NonNull String sessionId, @Nullable ModelRef modelOverride) {}
            @Override public void editAndBranch(@NonNull String sessionId, @NonNull String userMessageId, @NonNull List<ContentPart> newParts, @Nullable ModelRef modelOverride) {}
            @Override public void deleteMessage(@NonNull String sessionId, @NonNull String messageId) {}
            @Override public void rename(@NonNull String sessionId, @NonNull String newTitle) {}
            @Override public void delete(@NonNull String sessionId) {}

            @Override
            public void clearAll(@NonNull String defaultAgentId) {
                clearedAllAgentId.set(defaultAgentId);
            }

            @Override public void refreshHistory() {}
        };

        List<AgentSessionSummary> history = List.of(
                new AgentSessionSummary("text_s1", "agent.custom_personal", "T1", "p1", 1, 100L, 100L, false),
                new AgentSessionSummary("text_s2", "agent.custom_personal", "T2", "p2", 1, 200L, 200L, false));
        GovernanceApi governance = fakeGovernance(history);

        TextChatAdapter adapter = new TextChatAdapter(
                conversations, governance, "agent.custom_personal", registry);

        adapter.openTextConversation("text_s1");
        adapter.deleteTextConversation("text_s1");
        assertNull("Deleting text_s1 must clear its image refs", registry.get("text_s1", "img_t1"));
        assertNotNull("Deleting text_s1 must preserve text_s2 image refs", registry.get("text_s2", "img_t2"));
        assertNotNull("Deleting text_s1 must preserve realtime session image refs", registry.get("rt_s1", "img_rt"));
        assertEquals(List.of("agent.custom_personal"), createdForAgents);

        adapter.clearAllTextConversations();
        assertEquals("agent.custom_personal", clearedAllAgentId.get());
        assertNull("clearAllTextConversations must clear text_s2 image refs", registry.get("text_s2", "img_t2"));
        assertNotNull("clearAllTextConversations must NOT wipe concurrent realtime session refs",
                registry.get("rt_s1", "img_rt"));
    }

    @Test
    public void realtimeChannelAdapterUsesInjectedPrimaryAgentIdAndClearsSessionImageRefsOnClose() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        registry.register("rt_session_42", "img_rt_42", new byte[]{9, 9}, "image/jpeg", 420L);
        registry.register("text_keep", "img_keep", new byte[]{5, 5}, "image/jpeg", 500L);

        AtomicReference<RealtimeSessionRequest> openedRequest = new AtomicReference<>();
        AtomicReference<String> closedSessionId = new AtomicReference<>();
        RealtimeChannelApi realtimeApi = new RealtimeChannelApi() {
            @NonNull
            @Override
            public String open(@NonNull RealtimeSessionRequest request) {
                openedRequest.set(request);
                return "rt_session_42";
            }

            @Override public void sendSignal(@NonNull String sessionId, @NonNull SessionSignal signal) {}
            @Override public void handoff(@NonNull String sessionId, @NonNull String targetAgentId, @NonNull HandoffOptions options) {}

            @Override
            public void close(@NonNull String sessionId) {
                closedSessionId.set(sessionId);
            }
        };

        WakeupApi wakeupApi = (WakeupApi) Proxy.newProxyInstance(
                WakeupApi.class.getClassLoader(),
                new Class<?>[]{WakeupApi.class},
                (proxy, method, args) -> null);

        AgentMediaAdapter mediaAdapter = new AgentMediaAdapter(
                new AiAudioCapture() {
                    @Override public void start(@NonNull Listener listener) {}
                    @Override public void stop() {}
                },
                mediaUsage -> new AiAudioPlayback() {
                    @Override public void start(int sampleRateHz) {}
                    @Override public void write(byte[] pcm16, String itemId, int contentIndex) {}
                    @Override public void flush() {}
                    @Override public int currentPlayedDurationMs() { return 0; }
                    @Override public Heard captureHeard() { return null; }
                    @Override public boolean isPlaying() { return false; }
                    @Override public void stop() {}
                },
                (AiAudioRoutePort) Proxy.newProxyInstance(
                        AiAudioRoutePort.class.getClassLoader(),
                        new Class<?>[]{AiAudioRoutePort.class},
                        (proxy, method, args) -> null));

        RealtimeChannelAdapter adapter = new RealtimeChannelAdapter(
                realtimeApi,
                fakeGovernance(List.of()),
                wakeupApi,
                mediaAdapter,
                "agent.resolved_personal",
                registry);

        String sid = adapter.openSession(new AgentSessionOrchestrator.OpenCommand(
                null,
                false,
                false,
                VoiceTurnPolicy.BARGE_IN,
                AgentRealtimeMode.INTERACTIVE_CALL,
                null,
                16_000));
        assertEquals("rt_session_42", sid);
        assertNotNull(openedRequest.get());
        assertEquals("agent.resolved_personal", openedRequest.get().agentId());

        adapter.closeSession("rt_session_42");
        assertEquals("rt_session_42", closedSessionId.get());
        assertNull("Closing realtime session must clear its image refs",
                registry.get("rt_session_42", "img_rt_42"));
        assertNotNull("Closing realtime session must preserve unrelated text session refs",
                registry.get("text_keep", "img_keep"));
    }

    private static GovernanceApi fakeGovernance(@NonNull List<AgentSessionSummary> history) {
        AgentRuntimeSnapshot snap = new AgentRuntimeSnapshot(
                true, true, MemoryBackendMode.DOCUMENT_VAULT,
                WakeupStandbyStatus.DORMANT,
                null, null,
                history,
                List.of(),
                WorkingBeliefSnapshot.EMPTY,
                1L);
        return new GovernanceApi() {
            @Override public void setGlobalEnabled(boolean enabled) {}
            @Override public boolean isGlobalEnabled() { return true; }
            @Override public void setNetworkAvailable(boolean available) {}
            @Override public void setAudioFocus(boolean focused) {}
            @Override public void setPowerSaveMode(boolean lowPower) {}
            @NonNull @Override public AgentRuntimeSnapshot snapshot() { return snap; }
            @NonNull @Override public AgentSubscription observe(@NonNull RuntimeObserver observer) { return () -> {}; }
            @NonNull @Override public List<AgentSpan> recentTraces() { return List.of(); }
        };
    }
}
