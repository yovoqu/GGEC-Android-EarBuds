package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiRole;

import java.util.List;
import java.util.Objects;

/**
 * 悬浮球气泡瞬态呈现状态机（纯 Java、零 Android 依赖、完全可单测）：
 * <ul>
 *   <li>严格区分「悬浮球常态视觉」（由 {@link AiAvatarOrbView} 14 态光环与双眸持续表达）与
 *       「气泡瞬态内容」（仅在活跃对话回合、回复后短暂阅读窗、连接/异常告警或慢脑运行期出现）；</li>
 *   <li>彻底消除历史消息复活：通过已消费回合 ID 追踪，{@code LISTENING} 静默待机态绝不再翻找历史 {@code turns}，
 *       也不再常驻「正在聆听」占位气泡遮挡页面按钮；</li>
 *   <li>统一覆盖三模式（实时对话 / 主动陪伴 / 触摸时）的播报结束 6 秒阅读窗（{@link Phase#HOLDING_REPLY}），
 *       到期或用户侧滑后确定性收敛至 {@link Phase#HIDDEN}；</li>
 *   <li>在全屏通话页前台（{@code surfaceHidden=true}）时自动同步已读回合水位并清空停留气泡，
 *       返回上一级页面时不会把全屏页里已看过的旧消息重新弹成气泡。</li>
 * </ul>
 */
public final class OrbBubbleStateMachine {

    public static final long HOLD_REPLY_TTL_MS = 6_000L;
    public static final long PROACTIVE_BUBBLE_TTL_MS = 8_000L;

    public enum Phase {
        HIDDEN,
        TRANSIENT_STATUS,
        ACTIVE_TURN,
        HOLDING_REPLY,
        PROACTIVE_MICRO_BUBBLE
    }

    /** 本地化状态提示文案包（由调用方从资源层注入，保持状态机纯 Java）。 */
    public record StatusHints(
            @Nullable String connectingHint,
            @Nullable String listeningHint,
            @Nullable String thinkingHint,
            @Nullable String errorHint) {
    }

    /** 气泡单一不可变输出快照。 */
    public record BubbleContent(
            @NonNull Phase phase,
            @Nullable String userText,
            boolean showUser,
            @Nullable String assistantText,
            boolean showAssistant,
            long expiresAtMs) {

        public static final BubbleContent EMPTY =
                new BubbleContent(Phase.HIDDEN, null, false, null, false, 0L);

        public boolean hasVisibleContent() {
            return (showUser && userText != null && !userText.isEmpty())
                    || (showAssistant && assistantText != null && !assistantText.isEmpty());
        }

        public long remainingDelayMs(long nowMs) {
            if (expiresAtMs <= 0L) {
                return 0L;
            }
            return Math.max(0L, expiresAtMs - nowMs);
        }
    }

    private Phase phase = Phase.HIDDEN;
    @Nullable
    private String trackedSessionId;
    @Nullable
    private String seenUserTurnId;
    @Nullable
    private String seenAssistantTurnId;

    private boolean activeTurnInProgress;
    @Nullable
    private String activeTurnUserText;
    @Nullable
    private String activeTurnAssistantText;

    @Nullable
    private String holdUserText;
    @Nullable
    private String holdAssistantText;
    private long holdExpiresAtMs;

    private boolean dismissedForCurrentTurn;
    @Nullable
    private AiFailureKind dismissedErrorKind;
    @Nullable
    private String dismissedSlowTaskId;

    @Nullable
    private String proactiveEventId;
    @Nullable
    private String proactiveMessage;
    private long proactiveExpiresAtMs;

    @NonNull
    public Phase phase() {
        return phase;
    }

    /** 推入主动陪伴微气泡（默认展示 8 秒，支持用户侧滑立即关闭，且在语音空闲态也可独立唤起悬浮球）。 */
    public void pushProactiveBubble(
            @NonNull String eventId,
            @NonNull String message,
            long nowMs) {
        Objects.requireNonNull(eventId, "eventId");
        String cleaned = clean(message);
        if (cleaned == null) {
            return;
        }
        clearHold();
        this.proactiveEventId = eventId;
        this.proactiveMessage = cleaned;
        this.proactiveExpiresAtMs = nowMs + PROACTIVE_BUBBLE_TTL_MS;
    }

    public void reset() {
        clearRealtimeSessionState();
        clearProactiveBubble();
    }

    private void clearRealtimeSessionState() {
        phase = Phase.HIDDEN;
        trackedSessionId = null;
        seenUserTurnId = null;
        seenAssistantTurnId = null;
        activeTurnInProgress = false;
        activeTurnUserText = null;
        activeTurnAssistantText = null;
        holdUserText = null;
        holdAssistantText = null;
        holdExpiresAtMs = 0L;
        dismissedForCurrentTurn = false;
        dismissedErrorKind = null;
        dismissedSlowTaskId = null;
    }

    private void clearProactiveBubble() {
        proactiveEventId = null;
        proactiveMessage = null;
        proactiveExpiresAtMs = 0L;
    }

    /** 用户手动侧滑收起当前气泡：确定性进入 HIDDEN，直到真正的新回合/新告警才再次唤起。 */
    public void onUserDismiss(@Nullable AgentRealtimeSnapshot latestSnapshot) {
        dismissedForCurrentTurn = true;
        clearHold();
        clearProactiveBubble();
        phase = Phase.HIDDEN;
        if (latestSnapshot != null) {
            AgentRealtimeView rt = latestSnapshot.activeRealtime();
            if (rt != null) {
                syncSeenTurnIds(rt);
                if (rt.activity() == AgentUiActivity.ERROR) {
                    dismissedErrorKind = rt.errorKind() != null ? rt.errorKind() : AiFailureKind.UNKNOWN;
                }
            }
            AgentDualBrainView.TaskItem slowTask = latestSnapshot.dualBrain().primaryActiveTask();
            if (slowTask != null) {
                dismissedSlowTaskId = slowTask.taskId();
            }
        }
    }

    /**
     * 推进状态机并计算当前应展示的瞬态气泡内容。
     * 无论是新快照到达、前后台切换、主动微气泡到达、还是定时器到期，均统一经由此纯函数式入口收敛。
     */
    @NonNull
    public BubbleContent update(
            @NonNull AgentRealtimeSnapshot snapshot,
            boolean surfaceHidden,
            boolean showUserBubbleWithReply,
            long nowMs,
            @NonNull StatusHints hints) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(hints, "hints");

        if (!snapshot.globalEnabled()) {
            reset();
            return BubbleContent.EMPTY;
        }
        AgentRealtimeView rt = snapshot.activeRealtime();
        if (rt == null || (!rt.running() && rt.activity() != AgentUiActivity.ERROR)) {
            clearRealtimeSessionState();
            if (surfaceHidden) {
                clearProactiveBubble();
                return BubbleContent.EMPTY;
            }
            return resolveProactiveBubble(nowMs);
        }

        boolean newSession = trackedSessionId == null || !trackedSessionId.equals(rt.sessionId());
        if (newSession) {
            trackedSessionId = rt.sessionId();
            activeTurnInProgress = false;
            activeTurnUserText = null;
            activeTurnAssistantText = null;
            clearHold();
            dismissedForCurrentTurn = false;
            dismissedErrorKind = null;
            dismissedSlowTaskId = null;
            // 新附着到已有历史消息的会话时，若当前未处于活跃回合，将既有历史标记为已读防止弹出旧气泡
            if (!isTurnActiveNow(rt)) {
                syncSeenTurnIds(rt);
            } else {
                seenUserTurnId = null;
                seenAssistantTurnId = null;
            }
        }

        // 1. 全屏通话页/启动页在前台：用户已在主界面阅览完整字幕，实时推进已读水位并清空残留气泡
        if (surfaceHidden) {
            syncSeenTurnIds(rt);
            clearHold();
            clearProactiveBubble();
            activeTurnInProgress = isTurnActiveNow(rt);
            if (!activeTurnInProgress) {
                activeTurnUserText = null;
                activeTurnAssistantText = null;
            }
            phase = Phase.HIDDEN;
            return BubbleContent.EMPTY;
        }

        AgentUiActivity act = rt.activity();

        // 2. 最高优先级：ERROR 告警
        if (act == AgentUiActivity.ERROR) {
            clearHold();
            activeTurnInProgress = false;
            activeTurnUserText = null;
            activeTurnAssistantText = null;
            AiFailureKind currentKind = rt.errorKind() != null ? rt.errorKind() : AiFailureKind.UNKNOWN;
            if (currentKind == dismissedErrorKind) {
                phase = Phase.HIDDEN;
                return BubbleContent.EMPTY;
            }
            String errText = clean(rt.errorDetail());
            if (errText == null) {
                errText = clean(hints.errorHint());
            }
            if (errText == null) {
                phase = Phase.HIDDEN;
                return BubbleContent.EMPTY;
            }
            phase = Phase.TRANSIENT_STATUS;
            return new BubbleContent(Phase.TRANSIENT_STATUS, null, false, errText, true, 0L);
        }
        dismissedErrorKind = null;

        // 3. 连接中
        if (act == AgentUiActivity.CONNECTING) {
            clearHold();
            activeTurnInProgress = false;
            String conn = clean(hints.connectingHint());
            if (conn == null || dismissedForCurrentTurn) {
                phase = Phase.HIDDEN;
                return BubbleContent.EMPTY;
            }
            phase = Phase.TRANSIENT_STATUS;
            return new BubbleContent(Phase.TRANSIENT_STATUS, null, false, conn, true, 0L);
        }

        // 4. 重连 / 暂停 / 静音：由悬浮球自身形态表达，不常驻气泡
        if (act == AgentUiActivity.SUSPENDED
                || rt.paused()
                || act == AgentUiActivity.PAUSED) {
            clearHold();
            activeTurnInProgress = false;
            activeTurnUserText = null;
            activeTurnAssistantText = null;
            phase = Phase.HIDDEN;
            return BubbleContent.EMPTY;
        }

        // 5. 活跃对话回合（用户正在说话 / 思考 / 播报），严格区分于“实时对话空闲开放麦克风”
        boolean isThinking = act == AgentUiActivity.THINKING;
        boolean isSpeaking = act == AgentUiActivity.SPEAKING;
        boolean userActivelySpeaking = isUserActivelySpeaking(rt);
        boolean isActiveTurn = isThinking || isSpeaking || userActivelySpeaking;

        if (isActiveTurn) {
            if (!activeTurnInProgress) {
                // 新回合上升沿：清除上一轮停留、主动微气泡与侧滑抑制
                activeTurnInProgress = true;
                dismissedForCurrentTurn = false;
                activeTurnUserText = null;
                activeTurnAssistantText = null;
                clearHold();
                clearProactiveBubble();
            }

            // 仅采集当前活文本或本轮新落盘（未消费）的用户/助手文本，严禁翻找历史旧回合
            String liveUser = clean(rt.liveUserText());
            if (liveUser != null) {
                activeTurnUserText = liveUser;
            } else {
                AgentTurnView unseenUser = findUnseenLatestFinalTurn(rt.turns(), AiRole.USER, seenUserTurnId);
                if (unseenUser != null) {
                    activeTurnUserText = clean(unseenUser.text());
                }
            }

            String liveAssistant = clean(rt.liveAssistantText());
            if (liveAssistant != null) {
                activeTurnAssistantText = liveAssistant;
            } else if (isSpeaking) {
                AgentTurnView unseenAssistant = findUnseenLatestFinalTurn(
                        rt.turns(), AiRole.ASSISTANT, seenAssistantTurnId);
                if (unseenAssistant != null) {
                    activeTurnAssistantText = clean(unseenAssistant.text());
                }
            }

            phase = Phase.ACTIVE_TURN;
            if (dismissedForCurrentTurn) {
                return BubbleContent.EMPTY;
            }

            if (isSpeaking) {
                String u = showUserBubbleWithReply ? activeTurnUserText : null;
                String a = activeTurnAssistantText;
                return new BubbleContent(
                        Phase.ACTIVE_TURN, u, u != null, a, a != null, 0L);
            }
            if (isThinking) {
                String u = showUserBubbleWithReply ? activeTurnUserText : null;
                String a = clean(hints.thinkingHint());
                return new BubbleContent(
                        Phase.ACTIVE_TURN, u, u != null, a, a != null, 0L);
            }
            // 用户正在说话（VAD 检测到人声 / 按住提问 / 流式转写中）
            if (showUserBubbleWithReply && activeTurnUserText != null) {
                return new BubbleContent(
                        Phase.ACTIVE_TURN, activeTurnUserText, true, null, false, 0L);
            }
            String listeningCue = clean(hints.listeningHint());
            if (listeningCue != null) {
                return new BubbleContent(
                        Phase.ACTIVE_TURN, null, false, listeningCue, true, 0L);
            }
            return BubbleContent.EMPTY;
        }

        // 6. 活跃回合刚刚结束 -> 进入有界 6s 阅读窗（覆盖实时对话 LISTENING 空闲、主动陪伴 SILENT_LISTENING、触摸时 CONNECTED_READY）
        if (activeTurnInProgress) {
            activeTurnInProgress = false;
            AgentTurnView unseenUser = findUnseenLatestFinalTurn(rt.turns(), AiRole.USER, seenUserTurnId);
            if (unseenUser != null && activeTurnUserText == null) {
                activeTurnUserText = clean(unseenUser.text());
            }
            AgentTurnView unseenAssistant = findUnseenLatestFinalTurn(
                    rt.turns(), AiRole.ASSISTANT, seenAssistantTurnId);
            if (unseenAssistant != null) {
                String finalA = clean(unseenAssistant.text());
                if (finalA != null) {
                    activeTurnAssistantText = finalA;
                }
            }
            // 立即推进已读水位：确保本轮结束后无论过期或侧滑都绝不再被复活
            syncSeenTurnIds(rt);

            if (!dismissedForCurrentTurn && activeTurnAssistantText != null) {
                holdUserText = activeTurnUserText;
                holdAssistantText = activeTurnAssistantText;
                holdExpiresAtMs = nowMs + HOLD_REPLY_TTL_MS;
                phase = Phase.HOLDING_REPLY;
            } else {
                clearHold();
                phase = Phase.HIDDEN;
            }
            activeTurnUserText = null;
            activeTurnAssistantText = null;
        }

        // 7. 若处于 6s 阅读停留窗，严格按时钟到期收敛为 HIDDEN
        if (phase == Phase.HOLDING_REPLY) {
            if (nowMs >= holdExpiresAtMs || holdAssistantText == null) {
                clearHold();
                phase = Phase.HIDDEN;
            } else {
                String u = showUserBubbleWithReply ? holdUserText : null;
                return new BubbleContent(
                        Phase.HOLDING_REPLY, u, u != null, holdAssistantText, true, holdExpiresAtMs);
            }
        }

        // 7.5 主动陪伴微气泡（8s 自动收敛，可侧滑立即关闭）
        BubbleContent proactiveBubble = resolveProactiveBubble(nowMs);
        if (proactiveBubble.hasVisibleContent()) {
            syncSeenTurnIds(rt);
            return proactiveBubble;
        }

        // 8. 静默/空闲待机态下，仅在 System 2 慢脑存在活跃后台任务时展示紧凑进度（可侧滑关闭）
        AgentDualBrainView.TaskItem activeSlowTask = snapshot.dualBrain().primaryActiveTask();
        if (activeSlowTask != null && !activeSlowTask.taskId().equals(dismissedSlowTaskId)) {
            String summary = clean(activeSlowTask.progressSummary() != null
                    ? activeSlowTask.progressSummary()
                    : activeSlowTask.goal());
            if (summary != null) {
                phase = Phase.TRANSIENT_STATUS;
                return new BubbleContent(Phase.TRANSIENT_STATUS, null, false, summary, true, 0L);
            }
        }

        // 9. 其余所有稳态空闲态（包括实时对话空闲开放麦 LISTENING、主动陪伴 SILENT_LISTENING、触摸时 CONNECTED_READY、MUTED）：
        //    气泡必须彻底隐藏，仅由悬浮球本体传达实时状态，绝不常驻遮挡底层页面！
        syncSeenTurnIds(rt);
        phase = Phase.HIDDEN;
        return BubbleContent.EMPTY;
    }

    @NonNull
    private BubbleContent resolveProactiveBubble(long nowMs) {
        if (proactiveMessage == null) {
            phase = Phase.HIDDEN;
            return BubbleContent.EMPTY;
        }
        if (nowMs >= proactiveExpiresAtMs) {
            clearProactiveBubble();
            phase = Phase.HIDDEN;
            return BubbleContent.EMPTY;
        }
        phase = Phase.PROACTIVE_MICRO_BUBBLE;
        return new BubbleContent(
                Phase.PROACTIVE_MICRO_BUBBLE,
                null,
                false,
                proactiveMessage,
                true,
                proactiveExpiresAtMs);
    }

    private void clearHold() {
        holdUserText = null;
        holdAssistantText = null;
        holdExpiresAtMs = 0L;
    }

    private void syncSeenTurnIds(@NonNull AgentRealtimeView rt) {
        String latestU = latestFinalTurnId(rt.turns(), AiRole.USER);
        if (latestU != null) {
            seenUserTurnId = latestU;
        }
        String latestA = latestFinalTurnId(rt.turns(), AiRole.ASSISTANT);
        if (latestA != null) {
            seenAssistantTurnId = latestA;
        }
    }

    private static boolean isTurnActiveNow(@NonNull AgentRealtimeView rt) {
        AgentUiActivity act = rt.activity();
        return act == AgentUiActivity.THINKING
                || act == AgentUiActivity.SPEAKING
                || isUserActivelySpeaking(rt);
    }

    private static boolean isUserActivelySpeaking(@NonNull AgentRealtimeView rt) {
        return rt.userSpeaking()
                || rt.explicitTurnActive()
                || clean(rt.liveUserText()) != null;
    }

    @Nullable
    private static String latestFinalTurnId(@NonNull List<AgentTurnView> turns, @NonNull AiRole role) {
        for (int i = turns.size() - 1; i >= 0; i--) {
            AgentTurnView t = turns.get(i);
            if (t.role() == role && t.finalTranscript() && !t.text().isBlank()) {
                return t.id();
            }
        }
        return null;
    }

    @Nullable
    private static AgentTurnView findUnseenLatestFinalTurn(
            @NonNull List<AgentTurnView> turns,
            @NonNull AiRole role,
            @Nullable String seenId) {
        for (int i = turns.size() - 1; i >= 0; i--) {
            AgentTurnView t = turns.get(i);
            if (t.role() != role || !t.finalTranscript() || t.text().isBlank()) {
                continue;
            }
            if (t.id().equals(seenId)) {
                return null;
            }
            return t;
        }
        return null;
    }

    @Nullable
    private static String clean(@Nullable String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
