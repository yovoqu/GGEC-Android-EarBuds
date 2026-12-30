package com.ggec.iot.ui.ai.common;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Typeface;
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
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.ui.ai.AiTheme;

import java.util.Locale;

/**
 * 统一 Agent 工具调用过程步骤卡片组件（供实时语音字幕与文本对话流复用）：
 * <ul>
 *   <li><b>默认档（{@link AiProcessDisplayMode#DEFAULT}）</b>：单行半透明玻璃步骤胶囊（状态徽标 + 语义动作名 + 精简摘要/耗时 + 展开箭头），支持轻触单条按需展开；</li>
 *   <li><b>详细档（{@link AiProcessDisplayMode#DETAILED}）</b>：默认展开完整工作流卡片（来源徽标、工具短名、引擎阶段、重试次数、格式化入参、格式化结果或错误，带安全字符截断）；</li>
 *   <li><b>职责边界</b>：仅承接结构化工具执行步骤展示；拍照类工具成功回传照片时由消息视图直接以简洁图片消息呈现，避免参数/结果 JSON 干扰视觉阅读。</li>
 * </ul>
 */
public final class AiToolStepCardView extends LinearLayout {

    private static final float CARD_RADIUS_DP = 14f;
    private static final int MAX_DETAIL_CHARS = 480;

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
    private final ImageView chevronView;
    private final LinearLayout detailsContainer;
    private final TextView originChipView;
    private final TextView toolShortNameView;
    private final TextView stageChipView;
    private final TextView argsLabelView;
    private final TextView argsCodeView;
    private final TextView resultLabelView;
    private final TextView resultCodeView;

    @Nullable
    private ObjectAnimator pulseAnimator;
    @Nullable
    private Runnable onToggleExpand;

    public AiToolStepCardView(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);

        int bgColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.cardElevated, 0xB8)
                : ColorUtils.setAlphaComponent(theme.card, 0xF2);
        int strokeColor = theme.isDark() ? theme.glassStroke : theme.cardStroke;
        setBackground(theme.roundedStroke(bgColor, CARD_RADIUS_DP, strokeColor, 1f));
        int padH = theme.dp(11f);
        int padV = theme.dp(9f);
        setPadding(padH, padV, padH, padV);

        // 1. 紧凑单行步骤头（默认档核心形态，点击切换单条展开）
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setClickable(true);
        headerRow.setFocusable(true);
        headerRow.setOnClickListener(v -> {
            if (onToggleExpand != null) {
                onToggleExpand.run();
            }
        });

        statusBadge = new FrameLayout(context);
        int badgeSize = theme.dp(20f);
        statusIcon = theme.icon(R.drawable.ic_ai_bolt, COLOR_RUNNING);
        int iconSize = theme.dp(12f);
        statusBadge.addView(statusIcon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
        LayoutParams badgeLp = new LayoutParams(badgeSize, badgeSize);
        badgeLp.setMarginEnd(theme.dp(8f));
        headerRow.addView(statusBadge, badgeLp);

        LinearLayout headerTextCol = new LinearLayout(context);
        headerTextCol.setOrientation(VERTICAL);
        LayoutParams headerTextLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        headerTextLp.setMarginEnd(theme.dp(6f));

        titleView = theme.text(12.5f, theme.text1, AiTheme.Weight.MEDIUM);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        headerTextCol.addView(titleView, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        metaView = theme.text(11f, theme.text3);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams metaLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = theme.dp(1.5f);
        headerTextCol.addView(metaView, metaLp);

        headerRow.addView(headerTextCol, headerTextLp);

        chevronView = theme.icon(R.drawable.ic_ai_chevron_down, theme.text3);
        headerRow.addView(chevronView, new LayoutParams(theme.dp(15f), theme.dp(15f)));

        addView(headerRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. 详细工作流展开区（来源徽标、工具短名、阶段标签、格式化入参、格式化结果/错误）
        detailsContainer = new LinearLayout(context);
        detailsContainer.setOrientation(VERTICAL);
        detailsContainer.setVisibility(GONE);
        LayoutParams detailsLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailsLp.topMargin = theme.dp(8f);

        View divider = new View(context);
        divider.setBackgroundColor(theme.divider);
        LayoutParams divLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f)));
        divLp.bottomMargin = theme.dp(7f);
        detailsContainer.addView(divider, divLp);

        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);

        originChipView = theme.text(10f, theme.brand, AiTheme.Weight.MEDIUM);
        originChipView.setSingleLine(true);
        originChipView.setPadding(theme.dp(6f), theme.dp(2f), theme.dp(6f), theme.dp(2f));
        originChipView.setBackground(theme.rounded(
                ColorUtils.setAlphaComponent(theme.brand, theme.isDark() ? 0x2E : 0x1A), 6f));
        LayoutParams originLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        originLp.setMarginEnd(theme.dp(6f));
        chipRow.addView(originChipView, originLp);

        toolShortNameView = theme.text(11f, theme.text2);
        toolShortNameView.setTypeface(Typeface.MONOSPACE);
        toolShortNameView.setSingleLine(true);
        toolShortNameView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams toolNameLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        toolNameLp.setMarginEnd(theme.dp(6f));
        chipRow.addView(toolShortNameView, toolNameLp);

        stageChipView = theme.text(10f, theme.text3, AiTheme.Weight.MEDIUM);
        stageChipView.setSingleLine(true);
        chipRow.addView(stageChipView, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        detailsContainer.addView(chipRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        argsLabelView = theme.text(10.5f, theme.text3, AiTheme.Weight.MEDIUM);
        argsLabelView.setText(R.string.ai_tool_label_args);
        LayoutParams argsLabelLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        argsLabelLp.topMargin = theme.dp(7f);
        detailsContainer.addView(argsLabelView, argsLabelLp);

        argsCodeView = createCodeBlockTextView(context);
        LayoutParams argsCodeLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        argsCodeLp.topMargin = theme.dp(3f);
        detailsContainer.addView(argsCodeView, argsCodeLp);

        resultLabelView = theme.text(10.5f, theme.text3, AiTheme.Weight.MEDIUM);
        LayoutParams resultLabelLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resultLabelLp.topMargin = theme.dp(7f);
        detailsContainer.addView(resultLabelView, resultLabelLp);

        resultCodeView = createCodeBlockTextView(context);
        LayoutParams resultCodeLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resultCodeLp.topMargin = theme.dp(3f);
        detailsContainer.addView(resultCodeView, resultCodeLp);

        addView(detailsContainer, detailsLp);
    }

    public void bind(
            @NonNull AgentToolPresentation.WorkflowStep step,
            @NonNull AiProcessDisplayMode displayMode,
            @Nullable Boolean manualExpandedOverride,
            @Nullable Runnable onToggleExpand) {
        AgentToolTraceView trace = step.trace();
        boolean expandable = !step.forceCompact() && onToggleExpand != null;
        this.onToggleExpand = expandable ? onToggleExpand : null;

        setVisibility(VISIBLE);

        boolean expanded = !step.forceCompact() && (manualExpandedOverride != null
                ? manualExpandedOverride
                : displayMode == AiProcessDisplayMode.DETAILED);

        applyStatusVisual(trace.status());
        if (trace.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        titleView.setText(resolveSemanticTitle(getContext(), trace));
        metaView.setText(buildCompactMeta(getContext(), trace));

        chevronView.setVisibility(expandable ? VISIBLE : GONE);
        chevronView.setRotation(expanded ? 180f : 0f);

        detailsContainer.setVisibility(expanded ? VISIBLE : GONE);
        if (expanded) {
            bindDetails(trace);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    private void bindDetails(@NonNull AgentToolTraceView trace) {
        Context ctx = getContext();
        originChipView.setText(originLabelRes(trace.origin()));
        toolShortNameView.setText(trace.displayName());
        stageChipView.setText(buildDetailStageText(ctx, trace));

        if (trace.hasArguments()) {
            argsCodeView.setText(formatPayload(ctx, trace.payload().argumentsJson()));
        } else {
            argsCodeView.setText(R.string.ai_tool_label_empty_args);
        }

        AgentToolTraceView.Failure failure = trace.failure();
        boolean hasError = trace.status() == AgentToolTraceView.Status.FAILED
                || (failure != null && failure.hasContent());
        String resultJson = trace.payload().resultJson();
        String summary = trace.payload().summary();
        if (hasError) {
            resultLabelView.setVisibility(VISIBLE);
            resultCodeView.setVisibility(VISIBLE);
            resultLabelView.setText(R.string.ai_tool_label_error);
            resultLabelView.setTextColor(COLOR_FAILED);
            StringBuilder errSb = new StringBuilder();
            if (failure != null && failure.code() != null && !failure.code().isBlank()) {
                errSb.append('[').append(failure.code()).append("] ");
            }
            if (failure != null && failure.message() != null && !failure.message().isBlank()) {
                errSb.append(failure.message());
            } else if (resultJson != null && !resultJson.isBlank()) {
                errSb.append(formatPayload(ctx, resultJson));
            } else {
                errSb.append(ctx.getString(R.string.ai_tool_status_failed));
            }
            resultCodeView.setText(errSb.toString());
        } else if (resultJson != null && !resultJson.isBlank()) {
            resultLabelView.setVisibility(VISIBLE);
            resultCodeView.setVisibility(VISIBLE);
            resultLabelView.setText(R.string.ai_tool_label_result);
            resultLabelView.setTextColor(theme.text3);
            resultCodeView.setText(formatPayload(ctx, resultJson));
        } else if (summary != null && !summary.isBlank()) {
            resultLabelView.setVisibility(VISIBLE);
            resultCodeView.setVisibility(VISIBLE);
            resultLabelView.setText(R.string.ai_tool_label_result);
            resultLabelView.setTextColor(theme.text3);
            resultCodeView.setText(summary);
        } else {
            resultLabelView.setVisibility(GONE);
            resultCodeView.setVisibility(GONE);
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
    private TextView createCodeBlockTextView(@NonNull Context context) {
        TextView tv = theme.text(11f, theme.text2);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(theme.dp(1.5f), 1.15f);
        int codeBg = theme.isDark()
                ? ColorUtils.setAlphaComponent(AiTheme.MEDIA_BLACK, 0x4C)
                : ColorUtils.setAlphaComponent(theme.text1, 0x0A);
        tv.setBackground(theme.rounded(codeBg, 8f));
        tv.setPadding(theme.dp(8f), theme.dp(6f), theme.dp(8f), theme.dp(6f));
        return tv;
    }

    @NonNull
    private static String resolveSemanticTitle(@NonNull Context ctx, @NonNull AgentToolTraceView trace) {
        int baseRes = switch (trace.category()) {
            case MEDIA_PERCEPTION -> R.string.ai_tool_action_photo;
            case ENDPOINT_TELEMETRY -> R.string.ai_tool_action_device_read;
            case ENDPOINT_CONTROL -> R.string.ai_tool_action_device_write;
            case COGNITION_MEMORY -> R.string.ai_tool_action_memory;
            case PERSONAL_DATA -> R.string.ai_tool_action_personal;
            case AGENT_ORCHESTRATION -> R.string.ai_tool_action_orchestration;
            case EXTERNAL_SERVICE -> R.string.ai_tool_action_external;
        };
        String base = ctx.getString(baseRes);
        if (trace.category() == AgentToolCategory.EXTERNAL_SERVICE && !trace.displayName().isBlank()) {
            return base + " · " + trace.displayName();
        }
        return base;
    }

    @NonNull
    private static String buildCompactMeta(@NonNull Context ctx, @NonNull AgentToolTraceView trace) {
        if (trace.isActive()) {
            return statusLabel(ctx, trace.status(), trace.metrics().retryCount());
        }
        String statusText = statusLabel(ctx, trace.status(), trace.metrics().retryCount());
        StringBuilder sb = new StringBuilder(statusText);
        if (trace.metrics().durationMs() > 0L) {
            sb.append(" · ").append(formatDuration(trace.metrics().durationMs()));
        }
        String summary = trace.payload().summary();
        if (summary != null && !summary.isBlank()) {
            sb.append(" · ").append(summary);
        }
        return sb.toString();
    }

    @NonNull
    private static String buildDetailStageText(@NonNull Context ctx, @NonNull AgentToolTraceView trace) {
        String stage = statusLabel(ctx, trace.status(), trace.metrics().retryCount());
        if (trace.metrics().durationMs() > 0L) {
            return stage + " · " + formatDuration(trace.metrics().durationMs());
        }
        return stage;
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

    /** 零外部依赖的安全 JSON 美化与截断器（遵循 UI 层禁 import org.json 架构门禁）。 */
    @NonNull
    private static String formatPayload(@NonNull Context ctx, @NonNull String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return ctx.getString(R.string.ai_tool_label_empty_args);
        }
        String formatted = (trimmed.startsWith("{") || trimmed.startsWith("["))
                ? prettyPrintJsonLightweight(trimmed)
                : trimmed;
        if (formatted.length() <= MAX_DETAIL_CHARS) {
            return formatted;
        }
        return formatted.substring(0, MAX_DETAIL_CHARS).trim()
                + ctx.getString(R.string.ai_tool_truncated_hint, trimmed.length());
    }

    @NonNull
    private static String prettyPrintJsonLightweight(@NonNull String raw) {
        StringBuilder out = new StringBuilder(Math.min(raw.length() + 64, MAX_DETAIL_CHARS + 128));
        int indent = 0;
        boolean inString = false;
        boolean escaped = false;
        int limit = Math.min(raw.length(), MAX_DETAIL_CHARS * 2);
        for (int i = 0; i < limit; i++) {
            char c = raw.charAt(i);
            if (escaped) {
                out.append(c);
                escaped = false;
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                out.append(c);
                continue;
            }
            switch (c) {
                case '"' -> {
                    inString = true;
                    out.append(c);
                }
                case '{', '[' -> {
                    out.append(c);
                    int next = nextNonWhitespace(raw, i + 1, limit);
                    if (next >= 0 && (raw.charAt(next) == '}' || raw.charAt(next) == ']')) {
                        out.append(raw.charAt(next));
                        i = next;
                    } else {
                        indent++;
                        appendIndent(out, indent);
                    }
                }
                case '}', ']' -> {
                    indent = Math.max(0, indent - 1);
                    appendIndent(out, indent);
                    out.append(c);
                }
                case ',' -> {
                    out.append(c);
                    appendIndent(out, indent);
                }
                case ':' -> out.append(": ");
                case ' ', '\t', '\r', '\n' -> {
                }
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static int nextNonWhitespace(@NonNull String s, int from, int limit) {
        for (int i = from; i < limit; i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') {
                return i;
            }
        }
        return -1;
    }

    private static void appendIndent(@NonNull StringBuilder sb, int level) {
        sb.append('\n');
        int spaces = Math.min(level, 6) * 2;
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
    }
}
