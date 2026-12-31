package com.ggec.iot.ui.ai.common;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.ToolMediaAttachment;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 统一 Agent 工具调用过程胶囊组件（供实时语音字幕与文本对话流复用，严禁向用户裸露原始 JSON）：
 * <ul>
 *   <li><b>默认档（{@link AgentToolPresentation.WorkflowSummary}）</b>：单轮或多轮连续工具调用（含拍照）
 *       收敛为单一简洁状态卡片，并在卡片内嵌缩略图区展示全部图片附件；</li>
 *   <li><b>详细档（{@link AgentToolPresentation.WorkflowStep}）</b>：逐轮呈现具体调用的工具标题、
 *       来源/状态/耗时或本地化失败原因，以及该步骤产出的图片缩略图。</li>
 * </ul>
 */
public final class AiToolStepCardView extends LinearLayout {

    private static final float CARD_RADIUS_DP = 14f;
    private static final float MEDIA_WIDTH_DP = 160f;
    private static final float MEDIA_HEIGHT_DP = 108f;
    private static final float MEDIA_RADIUS_DP = 12f;
    private static final float MEDIA_GAP_DP = 8f;
    private static final int IMAGE_DECODE_MAX_PX = 480;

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
    private final HorizontalScrollView mediaScrollView;
    private final LinearLayout mediaStrip;

    @Nullable
    private ObjectAnimator pulseAnimator;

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

        // Row 1: [statusBadge] + [titleView, metaView]
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        statusBadge = new FrameLayout(context);
        int badgeSize = theme.dp(20f);
        statusIcon = theme.icon(R.drawable.ic_ai_bolt, COLOR_RUNNING);
        int iconSize = theme.dp(12f);
        statusBadge.addView(statusIcon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
        LayoutParams badgeLp = new LayoutParams(badgeSize, badgeSize);
        badgeLp.setMarginEnd(theme.dp(8f));
        headerRow.addView(statusBadge, badgeLp);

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

        headerRow.addView(textCol, textColLp);
        addView(headerRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: mediaScrollView -> mediaStrip (GONE when no attachments with bytes)
        mediaScrollView = new HorizontalScrollView(context);
        mediaScrollView.setHorizontalScrollBarEnabled(false);
        mediaScrollView.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        mediaScrollView.setVisibility(GONE);

        mediaStrip = new LinearLayout(context);
        mediaStrip.setOrientation(HORIZONTAL);
        mediaStrip.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        mediaScrollView.addView(mediaStrip, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams mediaLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mediaLp.topMargin = theme.dp(8f);
        addView(mediaScrollView, mediaLp);
    }

    /** 唯一统一绑定入口：穷举分发默认汇总态与详细步骤态，并在卡片内联动渲染全部多模态缩略图。 */
    public void bind(
            @NonNull AgentToolPresentation presentation,
            @Nullable Runnable onMediaHeightChanged) {
        setVisibility(VISIBLE);
        switch (presentation) {
            case AgentToolPresentation.WorkflowSummary summary -> bindSummary(summary, onMediaHeightChanged);
            case AgentToolPresentation.WorkflowStep step -> bindStep(step, onMediaHeightChanged);
        }
    }

    /** 视图被复用为普通非工具消息时清理动画与缩略图槽位。 */
    public void clear() {
        stopPulse();
        clearMediaStrip();
        setVisibility(GONE);
    }

    private void bindSummary(
            @NonNull AgentToolPresentation.WorkflowSummary summary,
            @Nullable Runnable onMediaHeightChanged) {
        applyStatusVisual(summary.status());
        if (summary.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        titleView.setText(resolveSummaryTitle(ctx, summary.status()));
        bindMeta(buildSummaryMeta(ctx, summary));
        bindMediaStrip(summary.mediaAttachments(), onMediaHeightChanged);
    }

    private void bindStep(
            @NonNull AgentToolPresentation.WorkflowStep step,
            @Nullable Runnable onMediaHeightChanged) {
        AgentToolTraceView trace = step.trace();
        applyStatusVisual(trace.status());
        if (trace.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        titleView.setText(resolveActionTitle(ctx, trace));
        bindMeta(buildStepMeta(ctx, trace));
        bindMediaStrip(step.mediaAttachments(), onMediaHeightChanged);
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    private void bindMediaStrip(
            @NonNull List<ToolMediaAttachment> attachments,
            @Nullable Runnable onMediaHeightChanged) {
        List<ToolMediaAttachment> renderable = new ArrayList<>();
        for (ToolMediaAttachment attachment : attachments) {
            if (attachment.hasBytes()) {
                renderable.add(attachment);
            }
        }
        if (renderable.isEmpty()) {
            clearMediaStrip();
            return;
        }
        boolean wasHidden = mediaScrollView.getVisibility() != VISIBLE;
        if (wasHidden) {
            mediaScrollView.scrollTo(0, 0);
        }
        mediaScrollView.setVisibility(VISIBLE);
        int widthPx = theme.dp(MEDIA_WIDTH_DP);
        int heightPx = theme.dp(MEDIA_HEIGHT_DP);
        int gapPx = theme.dp(MEDIA_GAP_DP);
        int radiusPx = theme.dp(MEDIA_RADIUS_DP);

        for (int i = 0; i < renderable.size(); i++) {
            ImageView thumb;
            if (i < mediaStrip.getChildCount()) {
                thumb = (ImageView) mediaStrip.getChildAt(i);
            } else {
                thumb = createThumbnailView(getContext(), radiusPx);
                LayoutParams lp = new LayoutParams(widthPx, heightPx);
                if (i > 0) {
                    lp.setMarginStart(gapPx);
                }
                mediaStrip.addView(thumb, lp);
            }
            ToolMediaAttachment att = renderable.get(i);
            byte[] bytes = att.bytes();
            String expectedCacheKey = AiMessageImageLoader.cacheKey(
                    att.attachmentId(), att.sizeBytes(), IMAGE_DECODE_MAX_PX);
            if (bytes != null && bytes.length > 0) {
                thumb.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    AiImagePreviewDialog.show(v.getContext(), att.attachmentId(), bytes);
                });
            } else {
                thumb.setOnClickListener(null);
            }
            if (expectedCacheKey.equals(thumb.getTag()) && thumb.getDrawable() != null) {
                if (thumb.getVisibility() != VISIBLE) {
                    thumb.setVisibility(VISIBLE);
                    if (onMediaHeightChanged != null) {
                        onMediaHeightChanged.run();
                    }
                }
                continue;
            }
            if (bytes != null && bytes.length > 0) {
                AiMessageImageLoader.bind(
                        thumb,
                        att.attachmentId(),
                        bytes,
                        IMAGE_DECODE_MAX_PX,
                        onMediaHeightChanged);
            } else {
                AiMessageImageLoader.clear(thumb);
            }
        }
        for (int i = renderable.size(); i < mediaStrip.getChildCount(); i++) {
            ImageView extra = (ImageView) mediaStrip.getChildAt(i);
            extra.setOnClickListener(null);
            AiMessageImageLoader.clear(extra);
        }
        if (wasHidden && onMediaHeightChanged != null) {
            onMediaHeightChanged.run();
        }
    }

    private void clearMediaStrip() {
        for (int i = 0; i < mediaStrip.getChildCount(); i++) {
            ImageView thumb = (ImageView) mediaStrip.getChildAt(i);
            thumb.setOnClickListener(null);
            AiMessageImageLoader.clear(thumb);
        }
        mediaScrollView.scrollTo(0, 0);
        mediaScrollView.setVisibility(GONE);
    }

    @NonNull
    private static ImageView createThumbnailView(@NonNull Context context, int radiusPx) {
        ImageView imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setClickable(true);
        imageView.setFocusable(true);
        imageView.setContentDescription(context.getString(R.string.ai_call_subtitle_image_desc));
        imageView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        imageView.setClipToOutline(true);
        AppMotion.attachPressFeedback(imageView, AppTokens.PRESS_SCALE_CARD);
        imageView.setVisibility(GONE);
        return imageView;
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
        String displayName = trace.displayName().trim();
        if (isHumanReadableDisplayName(displayName)) {
            return displayName;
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
        return ctx.getString(fallbackRes);
    }

    private static boolean isHumanReadableDisplayName(@NonNull String name) {
        if (name.isEmpty()) {
            return false;
        }
        boolean hasUppercase = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c > 0x7F || Character.isWhitespace(c)) {
                return true;
            }
            if (c == '_' || c == ':' || c == '.' || c == '/') {
                return false;
            }
            if (c >= 'A' && c <= 'Z') {
                hasUppercase = true;
            }
        }
        return hasUppercase;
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
