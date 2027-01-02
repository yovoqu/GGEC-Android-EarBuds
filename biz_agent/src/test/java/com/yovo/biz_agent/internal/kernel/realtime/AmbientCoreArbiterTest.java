package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.spi.AmbientPolicySpi;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class AmbientCoreArbiterTest {

    private static final AgentLogger NOOP_LOGGER = new AgentLogger() {
        @Override public void d(@NonNull String tag, @NonNull String msg) {}
        @Override public void i(@NonNull String tag, @NonNull String msg) {}
        @Override public void w(@NonNull String tag, @NonNull String msg) {}
        @Override public void e(@NonNull String tag, @NonNull String msg, Throwable t) {}
    };

    private static final ModelRequirement UTILITY_REQ = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
            Set.of(ModelCapability.TEXT_STREAM),
            Set.of(),
            ModelTier.FAST,
            0);

    private static final AmbientPolicySpi TEST_HOST_POLICY = new AmbientPolicySpi() {
        @NonNull
        @Override
        public List<String> wakePhrases() {
            return List.of("hello companion", "companion bot");
        }

        @NonNull
        @Override
        public List<String> directCommandPatterns() {
            return List.of("拍张照", "打开游戏模式", "查一下电量", "take a photo", "check battery");
        }
    };

    @Test
    public void dropsFillerNoiseAndLoudCasualChatter() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AmbientCoreArbiter arbiter = createArbiter(null, AmbientPolicySpi.DEFAULT, timer, 1_500L);

            assertDropped(arbiter, "嗯嗯", "Companion");
            assertDropped(arbiter, "哈哈哈哈太好笑了", "Companion");
            assertDropped(arbiter, "你快点过来拿一下快递吧", "Companion");
            assertDropped(arbiter, "今天午饭吃得真饱啊", "Companion");
            assertDropped(arbiter, "ok", "Companion");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void defaultPolicyContainsNoHardcodedBrandOrDeviceCommands() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AmbientCoreArbiter neutralArbiter = createArbiter(null, AmbientPolicySpi.DEFAULT, timer, 1_500L);

            assertDropped(neutralArbiter, "帮我拍张照看看前面是什么", "Assistant");
            assertDropped(neutralArbiter, "帮我打开游戏模式", "Assistant");
            assertPromoted(neutralArbiter, "救命着火了", "Assistant");
            assertPromoted(neutralArbiter, "Assistant 你在吗", "Assistant");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void promotesSpiInjectedWakePhrasesDirectCommandsAndUrgentSafety() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AmbientCoreArbiter arbiter = createArbiter(null, TEST_HOST_POLICY, timer, 1_500L);

            assertPromoted(arbiter, "Companion Bot 你在吗", "Test Agent");
            assertPromoted(arbiter, "帮我拍张照看看前面是什么", "Test Agent");
            assertPromoted(arbiter, "帮我打开游戏模式", "Test Agent");
            assertPromoted(arbiter, "查一下电量还有多少", "Test Agent");
            assertPromoted(arbiter, "救命着火了", "Test Agent");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void explicitDirectAddressingAndCommandsBypassProactiveCooldownAndOffPolicyButRespectPause() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(1_000_000L);
            ProactivityEngine proactivity = new ProactivityEngine(now::get);
            // Active cooldown after a proactive whisper
            proactivity.setPolicy(ProactivityPolicy.BALANCED);
            proactivity.recordProactiveUtterance();

            ModelRouter router = new ModelRouter(emptyPool(), new EndpointCircuitBreaker(now::get));
            ModelGatewayPort noopGateway = new ModelGatewayPort() {
                @NonNull @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint ep,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    throw new UnsupportedOperationException();
                }

                @NonNull @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint ep,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
            AmbientCoreArbiter arbiter = new AmbientCoreArbiter(
                    router, noopGateway, proactivity, TEST_HOST_POLICY, now::get, timer, NOOP_LOGGER, 1_500L);

            // Even 1 second after a proactive whisper, explicit user commands and wake calls MUST NOT be dropped
            now.addAndGet(1_000L);
            assertPromoted(arbiter, "帮我拍张照看看菜单", "Test Agent");
            assertPromoted(arbiter, "Companion Bot 拉面多少钱", "Test Agent");

            // Even when proactive sensitivity is OFF, direct wake/command still responds
            proactivity.setPolicy(ProactivityPolicy.DISABLED);
            assertPromoted(arbiter, "Companion Bot 你好", "Test Agent");
            assertPromoted(arbiter, "救命这里漏水了", "Test Agent");

            // When session is paused, even explicit turns are suppressed
            proactivity.setPaused(true);
            assertDropped(arbiter, "Companion Bot 你好", "Test Agent");
            assertDropped(arbiter, "救命这里漏水了", "Test Agent");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void failsClosedWhenNoSemanticJudgeConfiguredForAmbiguousQuestion() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AmbientCoreArbiter arbiter = createArbiter(null, AmbientPolicySpi.DEFAULT, timer, 1_500L);
            assertDropped(arbiter, "明天北京的天气怎么样啊？", "Assistant");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void semanticJudgePromotesHighUrgencyCoreAndRejectsBystanderQuestion() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AmbientCoreArbiter allowArbiter = createArbiter(
                    "{\"reply\":true,\"urgency\":8,\"reason\":\"user_asked_agent\"}",
                    AmbientPolicySpi.DEFAULT, timer, 1_500L);
            assertPromoted(allowArbiter, "请问现在外面下雨了吗？", "Assistant");

            AmbientCoreArbiter rejectArbiter = createArbiter(
                    "{\"reply\":false,\"urgency\":2,\"reason\":\"bystander_talk\"}",
                    AmbientPolicySpi.DEFAULT, timer, 1_500L);
            assertDropped(rejectArbiter, "你明天去不去公司开会啊？", "Assistant");
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void semanticJudgeTimesOutFailClosedAndCancelsSubscription() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong now = new AtomicLong(1_000_000L);
            AtomicBoolean cancelled = new AtomicBoolean(false);
            ModelRef ref = new ModelRef("fast", "fast-mini");
            ModelDescriptor desc = new ModelDescriptor(
                    ref, "Fast Mini", "fast-mini", ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                    Set.of(ModelCapability.TEXT_STREAM), 32_000, 1024, true);
            ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(desc, "https://example.com", "k", "chat", null);
            ModelRouter router = new ModelRouter(poolFor(ref, desc, endpoint), new EndpointCircuitBreaker(now::get));
            ModelGatewayPort hangingGateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint ep,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    return () -> cancelled.set(true);
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint ep,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
            AmbientCoreArbiter arbiter = new AmbientCoreArbiter(
                    router, hangingGateway, null, AmbientPolicySpi.DEFAULT, now::get, timer, NOOP_LOGGER, 60L);

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<AmbientCoreArbiter.Decision> decisionRef = new AtomicReference<>();
            arbiter.evaluate("请问明天需要带伞吗？", "agent.test", "Assistant", UTILITY_REQ, d -> {
                decisionRef.set(d);
                latch.countDown();
            });
            assertTrue("Expected timeout decision", latch.await(1_000L, TimeUnit.MILLISECONDS));
            assertTrue(decisionRef.get() instanceof AmbientCoreArbiter.Decision.Drop);
            assertEquals("semantic_judge_timeout", ((AmbientCoreArbiter.Decision.Drop) decisionRef.get()).reason());
            assertTrue(cancelled.get());
        } finally {
            timer.shutdownNow();
        }
    }

    private static void assertDropped(AmbientCoreArbiter arbiter, String text, String persona) {
        AtomicReference<AmbientCoreArbiter.Decision> ref = new AtomicReference<>();
        arbiter.evaluate(text, "agent.test", persona, UTILITY_REQ, ref::set);
        assertTrue("Expected drop for: " + text + " but got " + ref.get(),
                ref.get() instanceof AmbientCoreArbiter.Decision.Drop);
    }

    private static void assertPromoted(AmbientCoreArbiter arbiter, String text, String persona) {
        AtomicReference<AmbientCoreArbiter.Decision> ref = new AtomicReference<>();
        arbiter.evaluate(text, "agent.test", persona, UTILITY_REQ, ref::set);
        assertTrue("Expected promote for: " + text + " but got " + ref.get(),
                ref.get() instanceof AmbientCoreArbiter.Decision.Promote);
    }

    private static AmbientCoreArbiter createArbiter(
            String judgeJson,
            AmbientPolicySpi policy,
            ScheduledExecutorService timer,
            long timeoutMs) {
        AtomicLong now = new AtomicLong(1_000_000L);
        ModelRef ref = new ModelRef("fast", "fast-mini");
        ModelDescriptor desc = new ModelDescriptor(
                ref, "Fast Mini", "fast-mini", ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.TEXT_STREAM), 32_000, 1024, true);
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(desc, "https://example.com", "k", "chat", null);

        ModelPoolPort pool = judgeJson == null ? emptyPool() : poolFor(ref, desc, endpoint);
        ModelRouter router = new ModelRouter(pool, new EndpointCircuitBreaker(now::get));
        ModelGatewayPort gateway = new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint ep,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                if (judgeJson != null) {
                    listener.onTextDelta(judgeJson);
                }
                listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                return () -> {
                };
            }

            @NonNull
            @Override
            public RealtimeChannel openRealtime(
                    @NonNull ResolvedModelEndpoint ep,
                    @NonNull RealtimeOpenRequest request,
                    @NonNull RealtimeListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        ProactivityEngine proactivity = new ProactivityEngine(now::get);
        proactivity.setPolicy(ProactivityPolicy.BALANCED);
        return new AmbientCoreArbiter(router, gateway, proactivity, policy, now::get, timer, NOOP_LOGGER, timeoutMs);
    }

    private static ModelPoolPort emptyPool() {
        return new ModelPoolPort() {
            @NonNull @Override public List<ModelDescriptor> listModels() { return List.of(); }
            @NonNull @Override public Map<ModelCapabilitySlot, ModelRef> globalDefaults() { return Map.of(); }
            @NonNull @Override public Map<String, ModelRef> perAgentBindings() { return Map.of(); }
            @Override public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef targetRef) { return null; }
            @Override public String userCustomInstructions() { return null; }
            @Override public boolean isMemoryEnabled() { return false; }
        };
    }

    private static ModelPoolPort poolFor(ModelRef ref, ModelDescriptor desc, ResolvedModelEndpoint endpoint) {
        return new ModelPoolPort() {
            @NonNull @Override public List<ModelDescriptor> listModels() { return List.of(desc); }
            @NonNull @Override public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, ref);
            }
            @NonNull @Override public Map<String, ModelRef> perAgentBindings() { return Map.of(); }
            @Override public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef targetRef) {
                return ref.equals(targetRef) ? endpoint : null;
            }
            @Override public String userCustomInstructions() { return null; }
            @Override public boolean isMemoryEnabled() { return false; }
        };
    }
}
