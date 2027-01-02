package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.spi.AmbientPolicySpi;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 主动陪伴核心意图仲裁器（纯 Java 21 · Fail-Closed · 零品牌词与零硬件词耦合）：
 * <ol>
 *   <li><b>Stage A（本地确定性快速过滤 + SPI 策略匹配）</b>：
 *       瞬间丢弃短填充词与环境噪声；仅对通用安全求助、明确呼唤当前角色名或 {@link AmbientPolicySpi} 注入的唤醒词/直接指令放行；</li>
 *   <li><b>Stage B（轻量语义判别器 + 硬超时保护）</b>：
 *       对实质性提问/求助长句发起 {@code DEFAULT_FAST_UTILITY} 仲裁并施加默认 1500ms 硬超时（超时安全丢弃）；</li>
 *   <li><b>Stage C（ProactivityEngine 预算/冷却/免打扰门限）</b>：
 *       经过冷却、每小时预算、暂停总闸与免打扰时段核验，确保主动陪伴克制不误打扰。</li>
 * </ol>
 */
final class AmbientCoreArbiter {

    private static final String TAG = "AmbientCoreArbiter";
    private static final int MIN_SEMANTIC_CANDIDATE_CHARS = 6;
    private static final int MIN_SEMANTIC_URGENCY = 7;
    static final long DEFAULT_JUDGE_TIMEOUT_MS = 1_500L;

    sealed interface Decision {
        record Promote(int urgency, @NonNull String reason, @NonNull String responseDirective) implements Decision {
        }

        record Drop(@NonNull String reason) implements Decision {
        }
    }

    private static final Set<String> FILLER_EXACT = Set.of(
            "嗯", "嗯嗯", "啊", "啊啊", "哦", "哦哦", "呃", "唉", "哎", "喂", "哈", "哈哈", "哈哈哈",
            "好", "好的", "好吧", "行", "行吧", "对", "对的", "是的", "没事", "没什么", "算了", "谢谢",
            "uh", "um", "ah", "oh", "hmm", "hm", "yeah", "yes", "no", "ok", "okay", "haha", "huh", "hey"
    );

    private static final List<String> UNIVERSAL_URGENT_SAFETY_CUES = List.of(
            "救命", "着火", "起火", "煤气泄漏", "摔倒了", "受伤了", "叫救护车", "帮我报警",
            "help me", "emergency", "call 911", "call an ambulance"
    );

    private static final List<String> NEUTRAL_WAKE_CUES = List.of(
            "小助手", "ai助手", "语音助手", "hey assistant"
    );

    private static final List<String> SUBSTANTIVE_QUESTION_CUES = List.of(
            "?", "？", "请问", "帮我", "能不能", "可以帮", "告诉我", "查一下", "翻译一下",
            "怎么", "为什么", "是什么", "多少钱", "几点", "天气", "提醒我", "记一下",
            "what ", "how ", "why ", "where ", "when ", "could you", "can you", "please "
    );

    private final ModelRouter modelRouter;
    private final ModelGatewayPort modelGateway;
    @Nullable
    private final ProactivityEngine proactivityEngine;
    private final AmbientPolicySpi ambientPolicy;
    private final AgentClock clock;
    private final ScheduledExecutorService timerExecutor;
    private final AgentLogger logger;
    private final long judgeTimeoutMs;

    AmbientCoreArbiter(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @Nullable ProactivityEngine proactivityEngine,
            @NonNull AmbientPolicySpi ambientPolicy,
            @NonNull AgentClock clock,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull AgentLogger logger) {
        this(modelRouter, modelGateway, proactivityEngine, ambientPolicy, clock, timerExecutor, logger,
                DEFAULT_JUDGE_TIMEOUT_MS);
    }

    AmbientCoreArbiter(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @Nullable ProactivityEngine proactivityEngine,
            @NonNull AmbientPolicySpi ambientPolicy,
            @NonNull AgentClock clock,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull AgentLogger logger,
            long judgeTimeoutMs) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.proactivityEngine = proactivityEngine;
        this.ambientPolicy = Objects.requireNonNull(ambientPolicy, "ambientPolicy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.judgeTimeoutMs = Math.max(20L, judgeTimeoutMs);
    }

    @Nullable
    AgentSubscription evaluate(
            @NonNull String rawTranscript,
            @NonNull String agentId,
            @NonNull String personaDisplayName,
            @Nullable ModelRequirement utilityRequirement,
            @NonNull Consumer<Decision> callback) {
        String clean = normalizeTranscript(rawTranscript);
        if (clean.length() < 2) {
            callback.accept(new Decision.Drop("too_short"));
            return null;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        String strippedPunct = stripTrailingPunctuation(lower);
        if (FILLER_EXACT.contains(strippedPunct)) {
            callback.accept(new Decision.Drop("filler_noise"));
            return null;
        }

        // 1. 通用紧急安全求助 + SPI 追加安全触发词（用户主动求助，绝不受主动陪伴冷却/灵敏度关闭阻断，仅服从暂停总闸）
        if (containsAnyIgnoreCase(lower, UNIVERSAL_URGENT_SAFETY_CUES)
                || containsAnyIgnoreCase(lower, ambientPolicy.urgentSafetyPhrases())) {
            callback.accept(allowExplicitUserTurn(10, "urgent_safety",
                    "The user uttered an urgent safety or distress request. Respond calmly, immediately, and concisely."));
            return null;
        }

        // 2. 显式点名呼唤（角色名 / SPI 唤醒词 / 中立通用称呼；用户主动呼唤绝不受主动冷却或灵敏度关闭阻断）
        if (matchesDirectAddressing(lower, personaDisplayName)) {
            callback.accept(allowExplicitUserTurn(9, "direct_addressing",
                    "The user directly addressed you during companion mode. Respond warmly, naturally, and concisely."));
            return null;
        }

        // 3. SPI 注入的直接指令特征模式（如「帮我翻译」「看看前面」；用户显式指令绝不受主动陪伴冷却阻断）
        if (containsAnyIgnoreCase(lower, ambientPolicy.directCommandPatterns())) {
            callback.accept(allowExplicitUserTurn(8, "explicit_direct_command",
                    "The user made a clear direct request. Execute the appropriate tool if available and reply concisely."));
            return null;
        }

        // 4. 非实质性提问/求助句一律静默丢弃
        if (strippedPunct.length() < MIN_SEMANTIC_CANDIDATE_CHARS || !containsAnyIgnoreCase(lower, SUBSTANTIVE_QUESTION_CUES)) {
            callback.accept(new Decision.Drop("ambient_non_core_chatter"));
            return null;
        }

        // 5. Stage B：轻量语义判别器（未配置或超时一律 Fail-Closed 丢弃）
        if (utilityRequirement == null) {
            callback.accept(new Decision.Drop("no_utility_judge_fail_closed"));
            return null;
        }
        ModelResolution resolution = modelRouter.resolve(agentId, utilityRequirement, null);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            callback.accept(new Decision.Drop("utility_model_unavailable_fail_closed"));
            return null;
        }
        return runSemanticJudge(resolved.endpoint(), clean, personaDisplayName, callback);
    }

    @NonNull
    private AgentSubscription runSemanticJudge(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull String transcript,
            @NonNull String personaName,
            @NonNull Consumer<Decision> callback) {
        String systemPrompt = ambientPolicy.arbiterPromptDirective(personaName);
        long now = clock.nowMs();
        AgentMessage userMsg = new AgentMessage(
                "amb_judge_" + now,
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text("Ambient transcript: \"" + transcript + "\"")),
                AgentMessage.Status.COMPLETE,
                "ambient.arbiter",
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);
        ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                systemPrompt, List.of(userMsg), List.of(), 0.0, 96, false);

        StringBuilder buf = new StringBuilder();
        AtomicBoolean completed = new AtomicBoolean(false);
        AgentSubscription[] subHolder = new AgentSubscription[1];
        ScheduledFuture<?>[] timeoutHolder = new ScheduledFuture<?>[1];

        Runnable cancelTimeout = () -> {
            ScheduledFuture<?> f = timeoutHolder[0];
            if (f != null) {
                f.cancel(false);
            }
        };

        AgentSubscription streamSub = modelGateway.streamChat(endpoint, req, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                buf.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                if (!completed.compareAndSet(false, true)) {
                    return;
                }
                cancelTimeout.run();
                Decision decision = parseJudgeOutput(buf.toString());
                logger.i(TAG, "Semantic judge result=" + decision + " transcriptLen=" + transcript.length());
                callback.accept(decision);
            }

            @Override
            public void onError(@NonNull AgentError error) {
                if (!completed.compareAndSet(false, true)) {
                    return;
                }
                cancelTimeout.run();
                logger.w(TAG, "Semantic judge error (fail-closed drop): " + error.detail());
                callback.accept(new Decision.Drop("semantic_judge_error"));
            }
        });
        subHolder[0] = streamSub;

        if (!completed.get()) {
            timeoutHolder[0] = timerExecutor.schedule(() -> {
                if (!completed.compareAndSet(false, true)) {
                    return;
                }
                AgentSubscription s = subHolder[0];
                if (s != null) {
                    s.cancel();
                }
                logger.w(TAG, "Semantic judge timeout (" + judgeTimeoutMs + "ms) -> fail-closed drop");
                callback.accept(new Decision.Drop("semantic_judge_timeout"));
            }, judgeTimeoutMs, TimeUnit.MILLISECONDS);
        }

        return () -> {
            if (completed.compareAndSet(false, true)) {
                cancelTimeout.run();
                streamSub.cancel();
            } else {
                cancelTimeout.run();
            }
        };
    }

    @NonNull
    Decision parseJudgeOutput(@NonNull String rawOutput) {
        int start = rawOutput.indexOf('{');
        int end = rawOutput.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return new Decision.Drop("judge_malformed_json");
        }
        try {
            JSONObject obj = new JSONObject(rawOutput.substring(start, end + 1));
            boolean reply = obj.optBoolean("reply", false);
            int urgency = obj.optInt("urgency", 1);
            String reason = obj.optString("reason", "semantic_judge");
            if (!reply || urgency < MIN_SEMANTIC_URGENCY) {
                return new Decision.Drop("judge_rejected:" + reason);
            }
            return applyProactivityGate(urgency, "semantic_core:" + reason,
                    "The user made a core request during companion mode. Answer concisely, warmly, and directly.");
        } catch (JSONException ignored) {
            return new Decision.Drop("judge_parse_error");
        }
    }

    /**
     * 用户显式呼唤、直接指令与紧急求助属于被动响应而非 AI 主动打扰：
     * 仅尊重会话暂停总闸，不被主动陪伴冷却窗口、每小时主动预算或灵敏度关闭所拦截，也不消耗主动发言配额。
     */
    @NonNull
    private Decision allowExplicitUserTurn(
            int urgency,
            @NonNull String reason,
            @NonNull String responseDirective) {
        if (proactivityEngine != null && proactivityEngine.isPaused()) {
            return new Decision.Drop("proactivity_session_paused");
        }
        return new Decision.Promote(urgency, reason, responseDirective);
    }

    @NonNull
    private Decision applyProactivityGate(
            int urgency,
            @NonNull String reason,
            @NonNull String responseDirective) {
        if (proactivityEngine == null) {
            return new Decision.Promote(urgency, reason, responseDirective);
        }
        ProactivityEngine.Decision gate = proactivityEngine.tryAcquire(urgency, false, true);
        if (gate instanceof ProactivityEngine.Decision.Allow) {
            return new Decision.Promote(urgency, reason, responseDirective);
        }
        String suppressReason = gate instanceof ProactivityEngine.Decision.Suppress s ? s.reason() : "suppressed";
        return new Decision.Drop("proactivity_" + suppressReason);
    }

    private boolean matchesDirectAddressing(@NonNull String lowerTranscript, @NonNull String personaDisplayName) {
        String personaLower = personaDisplayName.trim().toLowerCase(Locale.ROOT);
        if (!personaLower.isEmpty() && lowerTranscript.contains(personaLower)) {
            return true;
        }
        String compactPersona = personaLower.replace(" ", "");
        if (compactPersona.length() >= 3 && lowerTranscript.replace(" ", "").contains(compactPersona)) {
            return true;
        }
        if (containsAnyIgnoreCase(lowerTranscript, ambientPolicy.wakePhrases())) {
            return true;
        }
        return containsAnyIgnoreCase(lowerTranscript, NEUTRAL_WAKE_CUES);
    }

    private static boolean containsAnyIgnoreCase(@NonNull String lowerText, @NonNull List<String> cues) {
        for (String cue : cues) {
            if (cue == null || cue.isBlank()) {
                continue;
            }
            if (lowerText.contains(cue.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static String normalizeTranscript(@NonNull String raw) {
        return raw.trim().replaceAll("\\s+", " ");
    }

    @NonNull
    private static String stripTrailingPunctuation(@NonNull String text) {
        int end = text.length();
        while (end > 0) {
            char c = text.charAt(end - 1);
            if (c == '。' || c == '，' || c == '！' || c == '？' || c == '、'
                    || c == '.' || c == ',' || c == '!' || c == '?' || c == '~' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return text.substring(0, end);
    }
}
