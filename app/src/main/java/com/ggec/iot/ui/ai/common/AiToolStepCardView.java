package com.ggec.iot.ui.ai.common;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentToolAction;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.ui.ai.AiTheme;

import java.util.Locale;

/**
 * 统一 Agent 工具调用过程胶囊组件（供实时语音字幕与文本对话流复用，严禁向用户裸露原始 JSON）：
 * <ul>
 *   <li><b>默认档（{@link AgentToolPresentation.WorkflowSummary}）</b>：单轮或多轮连续工具调用收敛为单一简洁状态提示
 *       （执行中显示“工具调用中…”，结束后显示“工具调用完成 / 未完成”及简洁步数或本地化原因）；</li>
 *   <li><b>详细档（{@link AgentToolPresentation.WorkflowStep}）</b>：逐轮呈现具体调用了什么工具动作与执行状态
 *       （语义动作名 + 来源/状态/耗时或本地化失败原因，底层 JSON 参数与返回值默认封装不展示）。</li>
 * </ul>
 */
public final class AiToolStepCardView extends LinearLayout {

    private static final float CARD_RADIUS_DP = 14f;

    private static final int COLOR_RUNNING = 0xFF38B6FF;
    private static final int COLOR_COMPLETED = 0xFF2CE5A7;
    private static final int COLOR_APPROVAL = 0xFFFFB020;
    private static final int COLOR_FAILED = 0xFFFF5C72;
    private static final int COLOR_CANCELLED = 0xFF8C96A8;

    private final AiTheme theme;
    private final FrameLayout statusBadge;
    private final ImageView statusIcon;
    private final TextView titleView;
    private final TextView metaView;

    @Nullable
    private ObjectAnimator pulseAnimator;

    public AiToolStepCardView(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);

        int bgColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.cardElevated, 0xB8)
                : ColorUtils.setAlphaComponent(theme.card, 0xF2);
        int strokeColor = theme.isDark() ? theme.glassStroke : theme.cardStroke;
        setBackground(theme.roundedStroke(bgColor, CARD_RADIUS_DP, strokeColor, 1f));
        int padH = theme.dp(11f);
        int padV = theme.dp(9f);
        setPadding(padH, padV, padH, padV);

        statusBadge = new FrameLayout(context);
        int badgeSize = theme.dp(20f);
        statusIcon = theme.icon(R.drawable.ic_ai_bolt, COLOR_RUNNING);
        int iconSize = theme.dp(12f);
        statusBadge.addView(statusIcon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
        LayoutParams badgeLp = new LayoutParams(badgeSize, badgeSize);
        badgeLp.setMarginEnd(theme.dp(8f));
        addView(statusBadge, badgeLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(VERTICAL);
        LayoutParams textColLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        titleView = theme.text(12.5f, theme.text1, AiTheme.Weight.MEDIUM);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleView, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        metaView = theme.text(11f, theme.text3);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams metaLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = theme.dp(1.5f);
        textCol.addView(metaView, metaLp);

        addView(textCol, textColLp);
    }

    /** 绑定「默认」档位下的多轮工具汇总态。 */
    public void bindSummary(@NonNull AgentToolPresentation.WorkflowSummary summary) {
        setVisibility(VISIBLE);
        applyStatusVisual(summary.status());
        if (summary.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        titleView.setText(resolveSummaryTitle(ctx, summary.status()));
        String meta = buildSummaryMeta(ctx, summary);
        bindMeta(meta);
    }

    /** 绑定「详细」档位下的单轮具象工具步骤（清晰展示具体调用了什么工具，严禁透出原始 JSON）。 */
    public void bindStep(@NonNull AgentToolPresentation.WorkflowStep step) {
        AgentToolTraceView trace = step.trace();
        setVisibility(VISIBLE);
        applyStatusVisual(trace.status());
        if (trace.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        titleView.setText(resolveActionTitle(ctx, trace));
        bindMeta(buildStepMeta(ctx, trace));
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    private void bindMeta(@Nullable String meta) {
        if (meta == null || meta.isBlank()) {
            metaView.setVisibility(GONE);
            metaView.setText("");
        } else {
            metaView.setVisibility(VISIBLE);
            metaView.setText(meta);
        }
    }

    private void applyStatusVisual(@NonNull AgentToolTraceView.Status status) {
        int accent = switch (status) {
            case PREPARING, EXECUTING, RETRYING, DISPATCHED_BACKGROUND -> COLOR_RUNNING;
            case AWAITING_APPROVAL -> COLOR_APPROVAL;
            case COMPLETED -> COLOR_COMPLETED;
            case FAILED -> COLOR_FAILED;
            case CANCELLED -> COLOR_CANCELLED;
        };
        int iconRes = switch (status) {
            case PREPARING, EXECUTING, RETRYING, DISPATCHED_BACKGROUND -> R.drawable.ic_ai_bolt;
            case AWAITING_APPROVAL -> R.drawable.ic_ai_warning;
            case COMPLETED -> R.drawable.ic_ai_check;
            case FAILED, CANCELLED -> R.drawable.ic_ai_close;
        };
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(ColorUtils.setAlphaComponent(accent, theme.isDark() ? 0x33 : 0x22));
        statusBadge.setBackground(badgeBg);
        statusIcon.setImageResource(iconRes);
        statusIcon.setColorFilter(accent);
    }

    private void startPulse() {
        if (pulseAnimator != null && pulseAnimator.isRunning()) {
            return;
        }
        pulseAnimator = ObjectAnimator.ofFloat(statusBadge, View.ALPHA, 1f, 0.42f);
        pulseAnimator.setDuration(680L);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnimator.start();
    }

    private void stopPulse() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        statusBadge.setAlpha(1f);
    }

    @NonNull
    private static String resolveSummaryTitle(
            @NonNull Context ctx,
            @NonNull AgentToolTraceView.Status status) {
        return switch (status) {
            case PREPARING, EXECUTING, RETRYING -> ctx.getString(R.string.ai_tool_summary_running);
            case AWAITING_APPROVAL -> ctx.getString(R.string.ai_tool_summary_awaiting_approval);
            case DISPATCHED_BACKGROUND -> ctx.getString(R.string.ai_tool_summary_background);
            case COMPLETED -> ctx.getString(R.string.ai_tool_summary_completed);
            case FAILED -> ctx.getString(R.string.ai_tool_summary_failed);
            case CANCELLED -> ctx.getString(R.string.ai_tool_summary_cancelled);
        };
    }

    @Nullable
    private static String buildSummaryMeta(
            @NonNull Context ctx,
            @NonNull AgentToolPresentation.WorkflowSummary summary) {
        if (summary.isActive()
                || summary.status() == AgentToolTraceView.Status.CANCELLED
                || summary.status() == AgentToolTraceView.Status.DISPATCHED_BACKGROUND) {
            return null;
        }
        if (summary.status() == AgentToolTraceView.Status.FAILED) {
            return resolveFailureReason(ctx, summary.primaryFailure());
        }
        if (summary.stepCount() > 1) {
            if (summary.totalDurationMs() > 0L) {
                return ctx.getString(
                        R.string.ai_tool_summary_steps_duration,
                        summary.stepCount(),
                        formatDuration(summary.totalDurationMs()));
            }
            return ctx.getString(R.string.ai_tool_summary_steps_count, summary.stepCount());
        }
        if (summary.totalDurationMs() > 0L) {
            return ctx.getString(R.string.ai_tool_status_completed)
                    + " · " + formatDuration(summary.totalDurationMs());
        }
        return null;
    }

    @NonNull
    private static String resolveActionTitle(@NonNull Context ctx, @NonNull AgentToolTraceView trace) {
        AgentToolAction action = trace.action();
        int specificRes = switch (action) {
            case TAKE_PHOTO -> R.string.ai_tool_action_photo;
            case PENDANT_DEVICE_INFO -> R.string.ai_tool_action_pendant_info;
            case PENDANT_HALL_DETECTION -> R.string.ai_tool_action_pendant_hall;
            case PENDANT_TOUCH_DETECTION -> R.string.ai_tool_action_pendant_touch;
            case HEADSET_BATTERY -> R.string.ai_tool_action_headset_battery;
            case HEADSET_READ_SWITCHES -> R.string.ai_tool_action_headset_read;
            case HEADSET_WRITE_SWITCH -> R.string.ai_tool_action_headset_write;
            case HEADSET_DEVICE_INFO -> R.string.ai_tool_action_headset_info;
            case MEMORY_RECALL -> R.string.ai_tool_action_memory_recall;
            case MEMORY_SAVE -> R.string.ai_tool_action_memory_save;
            case MEMORY_FORGET -> R.string.ai_tool_action_memory_forget;
            case MEMORY_UPDATE_CORE -> R.string.ai_tool_action_memory_core;
            case SKILL_ACTIVATE -> R.string.ai_tool_action_skill_activate;
            case SKILL_READ_RESOURCE -> R.string.ai_tool_action_skill_resource;
            case SKILL_DEACTIVATE -> R.string.ai_tool_action_skill_deactivate;
            case READ_ARTIFACT -> R.string.ai_tool_action_read_artifact;
            case ESCALATE_REASONER -> R.string.ai_tool_action_escalate_reasoner;
            case STAY_SILENT -> R.string.ai_tool_action_stay_silent;
            case CUSTOM -> 0;
        };
        if (specificRes != 0) {
            return ctx.getString(specificRes);
        }
        int fallbackRes = switch (trace.category()) {
            case MEDIA_PERCEPTION -> R.string.ai_tool_action_photo;
            case ENDPOINT_TELEMETRY -> R.string.ai_tool_action_device_read;
            case ENDPOINT_CONTROL -> R.string.ai_tool_action_device_write;
            case COGNITION_MEMORY -> R.string.ai_tool_action_memory;
            case PERSONAL_DATA -> R.string.ai_tool_action_personal;
            case AGENT_ORCHESTRATION -> R.string.ai_tool_action_orchestration;
            case EXTERNAL_SERVICE -> R.string.ai_tool_action_external;
        };
        String base = ctx.getString(fallbackRes);
        String name = trace.displayName().trim();
        if (!name.isEmpty()) {
            return base + " · " + name;
        }
        return base;
    }

    @NonNull
    private static String buildStepMeta(@NonNull Context ctx, @NonNull AgentToolTraceView trace) {
        String origin = ctx.getString(originLabelRes(trace.origin()));
        if (trace.status() == AgentToolTraceView.Status.FAILED) {
            return origin + " · " + resolveFailureReason(ctx, trace.failure());
        }
        String statusText = statusLabel(ctx, trace.status(), trace.metrics().retryCount());
        if (!trace.isActive()
                && trace.status() == AgentToolTraceView.Status.COMPLETED
                && trace.metrics().durationMs() > 0L) {
            return origin + " · " + statusText + " · " + formatDuration(trace.metrics().durationMs());
        }
        return origin + " · " + statusText;
    }

    @NonNull
    private static String resolveFailureReason(
            @NonNull Context ctx,
            @Nullable AgentToolTraceView.Failure failure) {
        AgentToolTraceView.FailureKind kind = failure != null
                ? failure.kind()
                : AgentToolTraceView.FailureKind.EXECUTION_FAILED;
        return switch (kind) {
            case CAMERA_COVERED -> ctx.getString(R.string.ai_tool_fail_camera_covered);
            case DEVICE_DISCONNECTED -> ctx.getString(R.string.ai_tool_fail_device_disconnected);
            case DEVICE_BUSY_RECORDING -> ctx.getString(R.string.ai_tool_fail_device_busy_recording);
            case DEVICE_BUSY_AUDIO -> ctx.getString(R.string.ai_tool_fail_device_busy_audio);
            case TIMEOUT -> ctx.getString(R.string.ai_tool_fail_timeout);
            case PERMISSION_DENIED -> ctx.getString(R.string.ai_tool_fail_permission_denied);
            case RATE_LIMITED -> ctx.getString(R.string.ai_tool_fail_rate_limited);
            case CANCELLED -> ctx.getString(R.string.ai_tool_status_cancelled);
            case UNSUPPORTED -> ctx.getString(R.string.ai_tool_fail_unsupported);
            case EXECUTION_FAILED -> ctx.getString(R.string.ai_tool_fail_generic);
        };
    }

    @NonNull
    private static String statusLabel(
            @NonNull Context ctx,
            @NonNull AgentToolTraceView.Status status,
            int retryCount) {
        return switch (status) {
            case PREPARING -> ctx.getString(R.string.ai_tool_stage_validating);
            case AWAITING_APPROVAL -> ctx.getString(R.string.ai_tool_stage_awaiting_human);
            case EXECUTING -> ctx.getString(R.string.ai_tool_stage_executing);
            case RETRYING -> ctx.getString(R.string.ai_tool_stage_retry, Math.max(1, retryCount));
            case DISPATCHED_BACKGROUND -> ctx.getString(R.string.ai_tool_status_background);
            case COMPLETED -> ctx.getString(R.string.ai_tool_status_completed);
            case FAILED -> ctx.getString(R.string.ai_tool_status_failed);
            case CANCELLED -> ctx.getString(R.string.ai_tool_status_cancelled);
        };
    }

    private static int originLabelRes(@NonNull AgentToolTraceView.Origin origin) {
        return switch (origin) {
            case BUILTIN -> R.string.ai_tool_origin_builtin;
            case DEVICE -> R.string.ai_tool_origin_device;
            case MCP -> R.string.ai_tool_origin_mcp;
            case AGENT -> R.string.ai_tool_origin_agent;
        };
    }

    @NonNull
    private static String formatDuration(long durationMs) {
        if (durationMs < 1_000L) {
            return durationMs + "ms";
        }
        return String.format(Locale.US, "%.1fs", durationMs / 1000.0);
    }
}
