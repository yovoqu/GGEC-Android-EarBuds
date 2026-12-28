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

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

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

    @Test
    public void dropsFillerNoiseAndLoudCasualChatter() {
        AmbientCoreArbiter arbiter = createArbiter(null, null);

        assertDropped(arbiter, "嗯嗯");
        assertDropped(arbiter, "哈哈哈哈太好笑了");
        assertDropped(arbiter, "你快点过来拿一下快递吧");
        assertDropped(arbiter, "今天午饭吃得真饱啊");
        assertDropped(arbiter, "ok");
    }

    @Test
    public void promotesDirectAddressingDeviceCommandAndUrgentSafety() {
        AmbientCoreArbiter arbiter = createArbiter(null, null);

        assertPromoted(arbiter, "GGEC Bot 你在吗");
        assertPromoted(arbiter, "帮我拍张照看看前面是什么");
        assertPromoted(arbiter, "帮我打开游戏模式");
        assertPromoted(arbiter, "查一下电量还有多少");
        assertPromoted(arbiter, "救命着火了");
    }

    @Test
    public void failsClosedWhenNoSemanticJudgeConfiguredForAmbiguousQuestion() {
        AmbientCoreArbiter arbiter = createArbiter(null, null);
        assertDropped(arbiter, "明天北京的天气怎么样啊？");
    }

    @Test
    public void semanticJudgePromotesHighUrgencyCoreAndRejectsBystanderQuestion() {
        AmbientCoreArbiter allowArbiter = createArbiter(
                "{\"reply\":true,\"urgency\":8,\"reason\":\"user_asked_agent\"}",
                UTILITY_REQ);
        assertPromoted(allowArbiter, "请问现在外面下雨了吗？");

        AmbientCoreArbiter rejectArbiter = createArbiter(
                "{\"reply\":false,\"urgency\":2,\"reason\":\"bystander_talk\"}",
                UTILITY_REQ);
        assertDropped(rejectArbiter, "你明天去不去公司开会啊？");
    }

    private static void assertDropped(AmbientCoreArbiter arbiter, String text) {
        AtomicReference<AmbientCoreArbiter.Decision> ref = new AtomicReference<>();
        arbiter.evaluate(text, "agent.yobot", "GGEC Bot", UTILITY_REQ, ref::set);
        assertTrue("Expected drop for: " + text + " but got " + ref.get(),
                ref.get() instanceof AmbientCoreArbiter.Decision.Drop);
    }

    private static void assertPromoted(AmbientCoreArbiter arbiter, String text) {
        AtomicReference<AmbientCoreArbiter.Decision> ref = new AtomicReference<>();
        arbiter.evaluate(text, "agent.yobot", "GGEC Bot", UTILITY_REQ, ref::set);
        assertTrue("Expected promote for: " + text + " but got " + ref.get(),
                ref.get() instanceof AmbientCoreArbiter.Decision.Promote);
    }

    private static AmbientCoreArbiter createArbiter(String judgeJson, ModelRequirement req) {
        AtomicLong now = new AtomicLong(1_000_000L);
        ModelRef ref = new ModelRef("fast", "fast-mini");
        ModelDescriptor desc = new ModelDescriptor(
                ref, "Fast Mini", "fast-mini", ModelTransportKind.HTTP_CHAT, ModelTier.FAST,
                Set.of(ModelCapability.TEXT_STREAM), 32_000, 1024, true);
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(desc, "https://example.com", "k", "chat", null);

        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return judgeJson == null ? List.of() : List.of(desc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return judgeJson == null ? Map.of() : Map.of(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, ref);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef targetRef) {
                return judgeJson != null && ref.equals(targetRef) ? endpoint : null;
            }

            @Override
            public String userCustomInstructions() {
                return null;
            }

            @Override
            public boolean isMemoryEnabled() {
                return false;
            }
        };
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
        return new AmbientCoreArbiter(router, gateway, proactivity, NOOP_LOGGER);
    }
}
