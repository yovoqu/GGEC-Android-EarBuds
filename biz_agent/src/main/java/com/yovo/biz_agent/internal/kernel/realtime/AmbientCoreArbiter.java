package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 主动陪伴双层核心意图仲裁器（纯 Java 21 · Fail-Closed 宁缺毋滥原则）：
 * <ol>
 *   <li><b>Stage A（本地确定性快速过滤 + 核心触发识别）</b>：
 *       瞬间丢弃短填充词/语气词/环境噪声；仅对明确呼唤智能体、高紧急安全求助或明确设备/感知操控指令直接放行；</li>
 *   <li><b>Stage B（可选轻量语义判别器）</b>：
 *       对包含明确求助/提问线索的实质性长句，若已配置 {@code UTILITY_FAST} 轻量模型则发起严格 JSON 语义仲裁，
 *       仅在 {@code reply=true && urgency>=7} 时通过；未配置或超时一律 Fail-Closed 静默丢弃；</li>
 *   <li><b>Stage C（ProactivityEngine 预算/冷却/免打扰门限）</b>：
 *       最后经过冷却窗口、每小时主动次数预算与免打扰时段核验，确保主动陪伴极度克制、绝不因声音大而误回复。</li>
 * </ol>
 */
final class AmbientCoreArbiter {

    private static final String TAG = "AmbientCoreArbiter";
    private static final int MIN_SEMANTIC_CANDIDATE_CHARS = 6;
    private static final int MIN_SEMANTIC_URGENCY = 7;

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

    private static final List<String> URGENT_SAFETY_CUES = List.of(
            "救命", "着火", "起火", "煤气泄漏", "摔倒了", "受伤了", "叫救护车", "帮我报警",
            "help me", "emergency", "call 911", "call an ambulance"
    );

    private static final List<String> GENERIC_WAKE_CUES = List.of(
            "小助手", "ai助手", "语音助手", "机器人", "hey bot", "hi bot", "hey assistant", "yobot"
    );

    private static final List<String> DEVICE_OR_PERCEPTION_ACTION_CUES = List.of(
            "拍张照", "拍个照", "帮我拍照", "拍一下", "看看前面", "帮我看看", "前面是什么", "眼前是什么",
            "电量还有多少", "查一下电量", "还有多少电", "剩余电量",
            "打开游戏模式", "关闭游戏模式", "开启游戏模式", "关掉游戏模式",
            "打开佩戴检测", "关闭佩戴检测", "开启佩戴检测", "关掉佩戴检测",
            "打开ldac", "关闭ldac", "开启ldac", "关掉ldac",
            "打开双设备", "关闭双设备", "开启双设备", "关掉双设备",
            "打开语音唤醒", "关闭语音唤醒", "打开跌落提醒", "关闭跌落提醒",
            "打开音量自适应", "关闭音量自适应", "打开音量提醒", "关闭音量提醒",
            "打开新手模式", "关闭新手模式", "打开霍尔", "关闭霍尔",
            "take a photo", "take a picture", "what is in front of me", "check battery",
            "battery level", "turn on game mode", "turn off game mode"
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
    private final AgentLogger logger;

    AmbientCoreArbiter(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @Nullable ProactivityEngine proactivityEngine,
            @NonNull AgentLogger logger) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.proactivityEngine = proactivityEngine;
        this.logger = Objects.requireNonNull(logger, "logger");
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

        // 1. 紧急安全求助（最高优先级，允许穿透冷却）
        if (containsAny(lower, URGENT_SAFETY_CUES)) {
            callback.accept(applyProactivityGate(10, "urgent_safety",
                    "The user uttered an urgent safety or distress request. Respond calmly, immediately, and concisely."));
            return null;
        }

        // 2. 显式点名呼唤智能体（含宿主品牌名如 GGEC Bot / 小G 等）
        if (matchesDirectAddressing(lower, personaDisplayName)) {
            callback.accept(applyProactivityGate(9, "direct_addressing",
                    "The user directly addressed you by name during companion mode. Respond warmly, naturally, and concisely."));
            return null;
        }

        // 3. 明确指向随身感知或设备操作的指令
        if (containsAny(lower, DEVICE_OR_PERCEPTION_ACTION_CUES)) {
            callback.accept(applyProactivityGate(8, "explicit_device_or_perception_intent",
                    "The user made a clear perception or connected-device request. Execute the appropriate tool if available and reply concisely."));
            return null;
        }

        // 4. 非实质性提问/求助句（普通闲聊、旁人聊天、大声说话、背景媒体）一律直接静默丢弃
        if (strippedPunct.length() < MIN_SEMANTIC_CANDIDATE_CHARS || !containsAny(lower, SUBSTANTIVE_QUESTION_CUES)) {
            callback.accept(new Decision.Drop("ambient_non_core_chatter"));
            return null;
        }

        // 5. 可选 Stage B：轻量模型严格语义仲裁（未配置则 Fail-Closed 丢弃，绝不误打扰）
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
        String systemPrompt = "You are a strict silence arbiter for an embedded Personal Companion AI Agent named "
                + personaName + ".\n"
                + "Decide whether an ambient background speech transcript is genuinely directed at " + personaName
                + " or is a critical request for assistance/information that clearly warrants interrupting the user.\n"
                + "DEFAULT TO reply=false. Reject bystander chatter, conversations with other people, TV/video audio, "
                + "loud exclamations, casual self-talk, or ambiguous remarks.\n"
                + "Output ONLY valid JSON: {\"reply\":true|false,\"urgency\":1..10,\"reason\":\"brief\"}.";
        long now = System.currentTimeMillis();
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
        return modelGateway.streamChat(endpoint, req, new ModelGatewayPort.ChatListener() {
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
                Decision decision = parseJudgeOutput(buf.toString());
                logger.i(TAG, "Semantic judge result=" + decision + " transcriptLen=" + transcript.length());
                callback.accept(decision);
            }

            @Override
            public void onError(@NonNull AgentError error) {
                logger.w(TAG, "Semantic judge error (fail-closed drop): " + error.detail());
                callback.accept(new Decision.Drop("semantic_judge_error"));
            }
        });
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

    @NonNull
    private Decision applyProactivityGate(
            int urgency,
            @NonNull String reason,
            @NonNull String responseDirective) {
        if (proactivityEngine == null) {
            return new Decision.Promote(urgency, reason, responseDirective);
        }
        ProactivityEngine.Decision gate = proactivityEngine.evaluate(urgency, false, true);
        if (gate instanceof ProactivityEngine.Decision.Allow) {
            return new Decision.Promote(urgency, reason, responseDirective);
        }
        String suppressReason = gate instanceof ProactivityEngine.Decision.Suppress s ? s.reason() : "suppressed";
        return new Decision.Drop("proactivity_" + suppressReason);
    }

    private static boolean matchesDirectAddressing(@NonNull String lowerTranscript, @NonNull String personaDisplayName) {
        String personaLower = personaDisplayName.trim().toLowerCase(Locale.ROOT);
        if (!personaLower.isEmpty() && lowerTranscript.contains(personaLower)) {
            return true;
        }
        String compactPersona = personaLower.replace(" ", "");
        if (compactPersona.length() >= 3 && lowerTranscript.replace(" ", "").contains(compactPersona)) {
            return true;
        }
        if (personaLower.contains("ggec") && (lowerTranscript.contains("ggec")
                || lowerTranscript.contains("小g") || lowerTranscript.contains("小鸡"))) {
            return true;
        }
        return containsAny(lowerTranscript, GENERIC_WAKE_CUES);
    }

    private static boolean containsAny(@NonNull String text, @NonNull List<String> cues) {
        for (String cue : cues) {
            if (text.contains(cue)) {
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
