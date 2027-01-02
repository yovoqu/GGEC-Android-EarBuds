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
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 统一 Agent 工具调用过程卡片组件（供实时语音字幕与文本对话流复用，严禁向用户裸露原始 JSON）：
 * <ul>
 *   <li><b>默认档（{@link AgentToolPresentation.WorkflowSummary}）</b>：默认折叠为简洁汇总头 + 聚合缩略图条，
 *       点击头部可原地平滑展开/收起完整多轮时间线步骤列表（含每步编号、状态、来源、耗时、本地化摘要与步骤缩略图）；</li>
 *   <li><b>详细档（{@link AgentToolPresentation.WorkflowStep}）</b>：逐轮呈现具体调用的工具标题、
 *       来源/状态/耗时或本地化失败原因、本地化结果摘要，以及该步骤产出的图片缩略图。</li>
 * </ul>
 */
public final class AiToolStepCardView extends LinearLayout {

    private static final float CARD_RADIUS_DP = 14f;
    private static final float MEDIA_WIDTH_DP = 160f;
    private static final float MEDIA_HEIGHT_DP = 108f;
    private static final float MEDIA_RADIUS_DP = 12f;
    private static final float MEDIA_GAP_DP = 8f;
    private static final float STEP_MEDIA_WIDTH_DP = 124f;
    private static final float STEP_MEDIA_HEIGHT_DP = 84f;
    private static final float STEP_MEDIA_RADIUS_DP = 10f;
    private static final float STEP_MEDIA_GAP_DP = 6f;
    private static final int IMAGE_DECODE_MAX_PX = 480;

    private static final int COLOR_RUNNING = 0xFF38B6FF;
    private static final int COLOR_COMPLETED = 0xFF2CE5A7;
    private static final int COLOR_APPROVAL = 0xFFFFB020;
    private static final int COLOR_FAILED = 0xFFFF5C72;
    private static final int COLOR_CANCELLED = 0xFF8C96A8;
    private static final Pattern RAW_KEY_VALUE_PATTERN =
            Pattern.compile("(?<![\\w])[A-Za-z][A-Za-z0-9_.-]{0,40}\\s*=\\s*[^\\s]+");

    /** 兜底视图级展开态存储（当调用方未传入适配器级 {@link ToolCardExpandState} 时使用，杜绝进程级 static 泄漏）。 */
    private final ToolCardExpandState fallbackExpandState = new ToolCardExpandState();
    @NonNull
    private ToolCardExpandState activeExpandState = fallbackExpandState;

    private final AiTheme theme;
    private final LinearLayout headerRow;
    private final FrameLayout statusBadge;
    private final ImageView statusIcon;
    private final TextView titleView;
    private final TextView metaView;
    private final ImageView chevronView;
    private final TextView stepSummaryView;
    private final HorizontalScrollView mediaScrollView;
    private final LinearLayout mediaStrip;
    private final LinearLayout stepsContainer;
    private final LinearLayout stepsList;
    private final List<StepRowHolder> stepRowHolders = new ArrayList<>();

    @Nullable
    private ObjectAnimator pulseAnimator;
    @Nullable
    private String currentCardKey;
    @Nullable
    private AgentToolPresentation.WorkflowSummary currentSummary;
    @Nullable
    private Runnable currentOnHeightChanged;
    @Nullable
    private Runnable pendingHeightNotify;
    private boolean expanded;
    private int renderedStepCount;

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

        // Row 1: [statusBadge] + [titleView, metaView] + [chevronView]
        headerRow = new LinearLayout(context);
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

        chevronView = theme.icon(R.drawable.ic_ai_chevron_down, theme.text3);
        int chevronSize = theme.dp(16f);
        LayoutParams chevronLp = new LayoutParams(chevronSize, chevronSize);
        chevronLp.setMarginStart(theme.dp(6f));
        chevronView.setVisibility(GONE);
        headerRow.addView(chevronView, chevronLp);

        addView(headerRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 1.5: single-step localized summary (DETAILED mode only)
        stepSummaryView = theme.text(11.5f, theme.text2);
        stepSummaryView.setMaxLines(2);
        stepSummaryView.setEllipsize(TextUtils.TruncateAt.END);
        stepSummaryView.setVisibility(GONE);
        LayoutParams stepSummaryLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stepSummaryLp.topMargin = theme.dp(5f);
        addView(stepSummaryView, stepSummaryLp);

        // Row 2: mediaScrollView -> mediaStrip (aggregated when collapsed, or single-step media)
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

        // Row 3: inline expanded chronological multi-turn steps container
        stepsContainer = new LinearLayout(context);
        stepsContainer.setOrientation(VERTICAL);
        stepsContainer.setVisibility(GONE);

        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(
                theme.divider, theme.isDark() ? 0x70 : 0x88));
        LayoutParams dividerLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f)));
        dividerLp.bottomMargin = theme.dp(8f);
        stepsContainer.addView(divider, dividerLp);

        stepsList = new LinearLayout(context);
        stepsList.setOrientation(VERTICAL);
        stepsContainer.addView(stepsList, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams stepsLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stepsLp.topMargin = theme.dp(8f);
        addView(stepsContainer, stepsLp);
    }

    /** 兼容旧双参调用入口：自动推导稳定 key 后委托至 {@link #bind(String, AgentToolPresentation, ToolCardExpandState, Runnable)}。 */
    public void bind(
            @NonNull AgentToolPresentation presentation,
            @Nullable Runnable onMediaHeightChanged) {
        bind(deriveFallbackKey(presentation), presentation, null, onMediaHeightChanged);
    }

    /** 兼容三参调用入口：使用当前视图私有展开态，不产生跨页面静态缓存泄漏。 */
    public void bind(
            @NonNull String cardKey,
            @NonNull AgentToolPresentation presentation,
            @Nullable Runnable onMediaHeightChanged) {
        bind(cardKey, presentation, null, onMediaHeightChanged);
    }

    /** 唯一统一绑定入口：通过页面/适配器级 {@link ToolCardExpandState} 保留多轮时间线展开状态，并联动渲染全部多模态缩略图。 */
    public void bind(
            @NonNull String cardKey,
            @NonNull AgentToolPresentation presentation,
            @Nullable ToolCardExpandState expandStateStore,
            @Nullable Runnable onMediaHeightChanged) {
        setVisibility(VISIBLE);
        boolean sameCard = cardKey.equals(currentCardKey);
        currentCardKey = cardKey;
        activeExpandState = expandStateStore != null ? expandStateStore : fallbackExpandState;
        currentOnHeightChanged = onMediaHeightChanged;

        switch (presentation) {
            case AgentToolPresentation.WorkflowSummary summary ->
                    bindSummary(cardKey, summary, sameCard, onMediaHeightChanged);
            case AgentToolPresentation.WorkflowStep step ->
                    bindStep(step, onMediaHeightChanged);
        }
    }

    /** 视图被复用为普通非工具消息时清理动画、展开态容器与缩略图槽位。 */
    public void clear() {
        cancelPendingHeightNotify();
        stopPulse();
        currentCardKey = null;
        currentSummary = null;
        activeExpandState = fallbackExpandState;
        currentOnHeightChanged = null;
        expanded = false;
        renderedStepCount = 0;

        headerRow.setOnClickListener(null);
        headerRow.setClickable(false);
        headerRow.setFocusable(false);
        headerRow.setContentDescription(null);

        chevronView.animate().cancel();
        chevronView.setRotation(0f);
        chevronView.setVisibility(GONE);

        stepSummaryView.setVisibility(GONE);
        stepSummaryView.setText("");

        clearMediaStrip();
        clearStepsContainer();
        setVisibility(GONE);
    }

    private void bindSummary(
            @NonNull String cardKey,
            @NonNull AgentToolPresentation.WorkflowSummary summary,
            boolean sameCard,
            @Nullable Runnable onMediaHeightChanged) {
        currentSummary = summary;
        stepSummaryView.setVisibility(GONE);
        stepSummaryView.setText("");

        applyStatusVisual(statusBadge, statusIcon, summary.status());
        if (summary.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        titleView.setText(resolveSummaryTitle(ctx, summary));
        String meta = buildSummaryMeta(ctx, summary);
        bindMeta(meta, summary.status() == AgentToolTraceView.Status.FAILED && !summary.isActive());

        boolean expandable = summary.isExpandable();
        if (expandable) {
            expanded = activeExpandState.isExpanded(cardKey);
            chevronView.setVisibility(VISIBLE);
            headerRow.setClickable(true);
            headerRow.setFocusable(true);
            headerRow.setOnClickListener(v -> toggleExpanded());
        } else {
            expanded = false;
            chevronView.setVisibility(GONE);
            headerRow.setOnClickListener(null);
            headerRow.setClickable(false);
            headerRow.setFocusable(false);
            headerRow.setContentDescription(null);
        }

        int prevSteps = renderedStepCount;
        applyExpansionVisuals(summary, expanded, false, onMediaHeightChanged);
        if (sameCard && expanded && prevSteps != renderedStepCount && onMediaHeightChanged != null) {
            onMediaHeightChanged.run();
        }
    }

    private void bindStep(
            @NonNull AgentToolPresentation.WorkflowStep step,
            @Nullable Runnable onMediaHeightChanged) {
        currentSummary = null;
        expanded = false;
        renderedStepCount = 0;

        headerRow.setOnClickListener(null);
        headerRow.setClickable(false);
        headerRow.setFocusable(false);
        headerRow.setContentDescription(null);

        chevronView.animate().cancel();
        chevronView.setRotation(0f);
        chevronView.setVisibility(GONE);
        clearStepsContainer();

        AgentToolTraceView trace = step.trace();
        applyStatusVisual(statusBadge, statusIcon, trace.status());
        if (trace.isActive()) {
            startPulse();
        } else {
            stopPulse();
        }

        Context ctx = getContext();
        String title = resolveActionTitle(ctx, trace);
        String meta = buildStepMeta(ctx, trace);
        titleView.setText(title);
        bindMeta(meta, trace.status() == AgentToolTraceView.Status.FAILED);

        String displaySummary = (trace.status() == AgentToolTraceView.Status.FAILED
                || trace.status() == AgentToolTraceView.Status.CANCELLED)
                ? null
                : sanitizeDisplaySummary(trace.payload().summary(), title, meta);
        if (displaySummary != null) {
            stepSummaryView.setText(displaySummary);
            stepSummaryView.setVisibility(VISIBLE);
        } else {
            stepSummaryView.setText("");
            stepSummaryView.setVisibility(GONE);
        }

        bindMediaStrip(
                mediaScrollView,
                mediaStrip,
                step.mediaAttachments(),
                MEDIA_WIDTH_DP,
                MEDIA_HEIGHT_DP,
                MEDIA_RADIUS_DP,
                MEDIA_GAP_DP,
                onMediaHeightChanged);
    }

    private void toggleExpanded() {
        if (currentSummary == null || !currentSummary.isExpandable() || currentCardKey == null) {
            return;
        }
        expanded = activeExpandState.toggle(currentCardKey);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);

        boolean animate = isAttachedToWindow() && isLaidOut();
        applyExpansionVisuals(currentSummary, expanded, animate, currentOnHeightChanged);
        notifyHeightChanged(currentOnHeightChanged, animate);
    }

    private void applyExpansionVisuals(
            @NonNull AgentToolPresentation.WorkflowSummary summary,
            boolean isExpanded,
            boolean animate,
            @Nullable Runnable onMediaHeightChanged) {
        if (summary.isExpandable()) {
            headerRow.setContentDescription(getContext().getString(
                    isExpanded ? R.string.ai_tool_step_collapse : R.string.ai_tool_step_expand));
            chevronView.animate().cancel();
            float targetRotation = isExpanded ? 180f : 0f;
            if (animate) {
                chevronView.animate()
                        .rotation(targetRotation)
                        .setDuration(AppTokens.DURATION_EDGE)
                        .setInterpolator(AppMotionSpecs.Curves.STANDARD)
                        .start();
            } else {
                chevronView.setRotation(targetRotation);
            }

            if (isExpanded) {
                bindStepsList(summary.steps(), onMediaHeightChanged);
                HeightRevealAnimator.setExpanded(stepsContainer, true, animate, AppTokens.DURATION_EDGE);
            } else {
                releaseStepHoldersMedia();
                renderedStepCount = 0;
                if (animate) {
                    HeightRevealAnimator.setExpanded(stepsContainer, false, true, AppTokens.DURATION_EDGE);
                } else {
                    clearStepsContainer();
                }
            }
        } else {
            clearStepsContainer();
        }

        // 展开态下各步骤已各自展示其关联缩略图，仅在折叠态（或汇总附件未归属具体步骤时）显示顶部汇总缩略图条
        boolean hideTopMediaForExpandedSteps =
                isExpanded && summary.isExpandable() && anyStepHasRenderableMedia(summary.steps());
        if (hideTopMediaForExpandedSteps) {
            clearMediaStrip();
        } else {
            bindMediaStrip(
                    mediaScrollView,
                    mediaStrip,
                    summary.mediaAttachments(),
                    MEDIA_WIDTH_DP,
                    MEDIA_HEIGHT_DP,
                    MEDIA_RADIUS_DP,
                    MEDIA_GAP_DP,
                    onMediaHeightChanged);
        }
    }

    private void bindStepsList(
            @NonNull List<AgentToolTraceView> steps,
            @Nullable Runnable onMediaHeightChanged) {
        Context ctx = getContext();
        int count = steps.size();
        renderedStepCount = count;

        for (int i = 0; i < count; i++) {
            StepRowHolder holder;
            if (i < stepRowHolders.size()) {
                holder = stepRowHolders.get(i);
            } else {
                holder = new StepRowHolder(ctx, theme);
                stepRowHolders.add(holder);
                stepsList.addView(holder.root, new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            holder.root.setVisibility(VISIBLE);
            holder.bind(ctx, i, steps.get(i), i == count - 1, onMediaHeightChanged);
        }
        for (int i = count; i < stepRowHolders.size(); i++) {
            StepRowHolder extra = stepRowHolders.get(i);
            extra.clearMedia();
            extra.root.setVisibility(GONE);
        }
    }

    private void releaseStepHoldersMedia() {
        for (StepRowHolder holder : stepRowHolders) {
            holder.clearMedia();
        }
    }

    private void clearStepsContainer() {
        HeightRevealAnimator.setExpanded(stepsContainer, false, false);
        stepsContainer.setVisibility(GONE);
        renderedStepCount = 0;
        for (StepRowHolder holder : stepRowHolders) {
            holder.clearMedia();
            holder.root.setVisibility(GONE);
        }
    }

    private void notifyHeightChanged(@Nullable Runnable callback, boolean animate) {
        cancelPendingHeightNotify();
        if (callback == null) {
            return;
        }
        callback.run();
        if (animate) {
            pendingHeightNotify = () -> {
                pendingHeightNotify = null;
                if (isAttachedToWindow()) {
                    callback.run();
                }
            };
            postDelayed(pendingHeightNotify, AppTokens.DURATION_EDGE + 24L);
        }
    }

    private void cancelPendingHeightNotify() {
        if (pendingHeightNotify != null) {
            removeCallbacks(pendingHeightNotify);
            pendingHeightNotify = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPendingHeightNotify();
        stopPulse();
        for (StepRowHolder holder : stepRowHolders) {
            holder.stopRowPulse();
        }
        super.onDetachedFromWindow();
    }

    private void bindMediaStrip(
            @NonNull HorizontalScrollView scrollView,
            @NonNull LinearLayout strip,
            @NonNull List<ToolMediaAttachment> attachments,
            float widthDp,
            float heightDp,
            float radiusDp,
            float gapDp,
            @Nullable Runnable onMediaHeightChanged) {
        List<ToolMediaAttachment> renderable = new ArrayList<>();
        for (ToolMediaAttachment attachment : attachments) {
            if (attachment.hasBytes()) {
                renderable.add(attachment);
            }
        }
        if (renderable.isEmpty()) {
            clearMediaStrip(scrollView, strip);
            return;
        }
        boolean wasHidden = scrollView.getVisibility() != VISIBLE;
        if (wasHidden) {
            scrollView.scrollTo(0, 0);
        }
        scrollView.setVisibility(VISIBLE);
        int widthPx = theme.dp(widthDp);
        int heightPx = theme.dp(heightDp);
        int gapPx = theme.dp(gapDp);
        int radiusPx = theme.dp(radiusDp);

        for (int i = 0; i < renderable.size(); i++) {
            ImageView thumb;
            if (i < strip.getChildCount()) {
                thumb = (ImageView) strip.getChildAt(i);
            } else {
                thumb = createThumbnailView(getContext(), radiusPx);
                LayoutParams lp = new LayoutParams(widthPx, heightPx);
                if (i > 0) {
                    lp.setMarginStart(gapPx);
                }
                strip.addView(thumb, lp);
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
        for (int i = renderable.size(); i < strip.getChildCount(); i++) {
            ImageView extra = (ImageView) strip.getChildAt(i);
            extra.setOnClickListener(null);
            AiMessageImageLoader.clear(extra);
        }
        if (wasHidden && onMediaHeightChanged != null) {
            onMediaHeightChanged.run();
        }
    }

    private void clearMediaStrip() {
        clearMediaStrip(mediaScrollView, mediaStrip);
    }

    private static void clearMediaStrip(
            @NonNull HorizontalScrollView scrollView,
            @NonNull LinearLayout strip) {
        for (int i = 0; i < strip.getChildCount(); i++) {
            ImageView thumb = (ImageView) strip.getChildAt(i);
            thumb.setOnClickListener(null);
            AiMessageImageLoader.clear(thumb);
        }
        scrollView.scrollTo(0, 0);
        scrollView.setVisibility(GONE);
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

    private void bindMeta(@Nullable String meta, boolean errorTone) {
        if (meta == null || meta.isBlank()) {
            metaView.setVisibility(GONE);
            metaView.setText("");
        } else {
            metaView.setVisibility(VISIBLE);
            metaView.setTextColor(errorTone ? COLOR_FAILED : theme.text3);
            metaView.setText(meta);
        }
    }

    private void applyStatusVisual(
            @NonNull FrameLayout badge,
            @NonNull ImageView icon,
            @NonNull AgentToolTraceView.Status status) {
        int accent = statusAccentColor(status);
        int iconRes = statusIconRes(status);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(ColorUtils.setAlphaComponent(accent, theme.isDark() ? 0x33 : 0x22));
        badge.setBackground(badgeBg);
        icon.setImageResource(iconRes);
        icon.setColorFilter(accent);
    }

    private static int statusAccentColor(@NonNull AgentToolTraceView.Status status) {
        return switch (status) {
            case PREPARING, EXECUTING, RETRYING, DISPATCHED_BACKGROUND -> COLOR_RUNNING;
            case AWAITING_APPROVAL -> COLOR_APPROVAL;
            case COMPLETED -> COLOR_COMPLETED;
            case FAILED -> COLOR_FAILED;
            case CANCELLED -> COLOR_CANCELLED;
        };
    }

    private static int statusIconRes(@NonNull AgentToolTraceView.Status status) {
        return switch (status) {
            case PREPARING, EXECUTING, RETRYING, DISPATCHED_BACKGROUND -> R.drawable.ic_ai_bolt;
            case AWAITING_APPROVAL -> R.drawable.ic_ai_warning;
            case COMPLETED -> R.drawable.ic_ai_check;
            case FAILED, CANCELLED -> R.drawable.ic_ai_close;
        };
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
    private static String deriveFallbackKey(@NonNull AgentToolPresentation presentation) {
        return switch (presentation) {
            case AgentToolPresentation.WorkflowSummary summary -> summary.steps().isEmpty()
                    ? "summary:anonymous"
                    : "summary:" + summary.steps().get(0).callId();
            case AgentToolPresentation.WorkflowStep step -> "step:" + step.trace().callId();
        };
    }

    private static boolean anyStepHasRenderableMedia(@NonNull List<AgentToolTraceView> steps) {
        for (AgentToolTraceView step : steps) {
            if (step.hasRenderableMedia()) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static String resolveSummaryTitle(
            @NonNull Context ctx,
            @NonNull AgentToolPresentation.WorkflowSummary summary) {
        AgentToolTraceView.Status status = summary.status();
        if (status == AgentToolTraceView.Status.PREPARING
                || status == AgentToolTraceView.Status.EXECUTING
                || status == AgentToolTraceView.Status.RETRYING) {
            AgentToolTraceView active = summary.activeStep();
            if (active != null) {
                return ctx.getString(
                        R.string.ai_tool_summary_running_step,
                        resolveActionTitle(ctx, active));
            }
            return ctx.getString(R.string.ai_tool_summary_running);
        }
        if (status == AgentToolTraceView.Status.COMPLETED
                && summary.stepCount() == 1
                && !summary.steps().isEmpty()) {
            return resolveActionTitle(ctx, summary.steps().get(0));
        }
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
        if (summary.isActive()) {
            if (summary.stepCount() > 1) {
                int activeIndex = summary.runningStepIndex();
                int currentStepNumber = activeIndex >= 0
                        ? activeIndex + 1
                        : Math.min(summary.completedCount() + 1, summary.stepCount());
                return ctx.getString(
                        R.string.ai_tool_summary_running_progress,
                        currentStepNumber,
                        summary.stepCount());
            }
            AgentToolTraceView active = summary.activeStep();
            if (active != null) {
                return buildStepMeta(ctx, active);
            }
            return null;
        }
        if (summary.status() == AgentToolTraceView.Status.CANCELLED
                || summary.status() == AgentToolTraceView.Status.DISPATCHED_BACKGROUND) {
            return null;
        }
        if (summary.status() == AgentToolTraceView.Status.FAILED) {
            String reason = resolveFailureReason(ctx, summary.primaryFailure());
            if (summary.stepCount() > 1 && summary.completedCount() > 0) {
                return ctx.getString(
                        R.string.ai_tool_summary_failed_progress,
                        summary.completedCount(),
                        summary.stepCount(),
                        reason);
            }
            return reason;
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
        return ctx.getString(R.string.ai_tool_status_completed);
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

    @Nullable
    static String sanitizeDisplaySummary(
            @Nullable String raw,
            @NonNull String title,
            @NonNull String meta) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (looksLikeRawJson(trimmed)
                || looksLikeRawException(trimmed)
                || looksLikeRawKeyValueDump(trimmed)) {
            return null;
        }
        if (trimmed.equals(title) || meta.contains(trimmed)) {
            return null;
        }
        return trimmed;
    }

    private static boolean looksLikeRawKeyValueDump(@NonNull String text) {
        if (text.indexOf('=') < 0 || containsCjk(text)) {
            return false;
        }
        return RAW_KEY_VALUE_PATTERN.matcher(text).find();
    }

    private static boolean containsCjk(@NonNull String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= '\u4E00' && c <= '\u9FFF')
                    || (c >= '\u3400' && c <= '\u4DBF')
                    || (c >= '\uF900' && c <= '\uFAFF')) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeRawJson(@NonNull String text) {
        if (text.startsWith("{") || text.startsWith("[")) {
            return true;
        }
        return text.contains("\":") && (text.contains("{") || text.contains("}"));
    }

    private static boolean looksLikeRawException(@NonNull String text) {
        return text.contains("Exception:")
                || text.contains("Throwable:")
                || text.contains("\tat ")
                || text.startsWith("java.")
                || text.startsWith("android.");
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

    /** 展开态多轮时间线内的单个步骤行视图容器（带左侧垂直时间轴轨与步骤内缩略图条）。 */
    private final class StepRowHolder {

        final LinearLayout root;
        final FrameLayout miniBadge;
        final ImageView miniIcon;
        final View railLine;
        final LinearLayout contentCol;
        final TextView rowTitle;
        final TextView rowMeta;
        final TextView rowSummary;
        final HorizontalScrollView rowMediaScroll;
        final LinearLayout rowMediaStrip;
        @Nullable
        private ObjectAnimator rowPulseAnimator;

        StepRowHolder(@NonNull Context context, @NonNull AiTheme theme) {
            root = new LinearLayout(context);
            root.setOrientation(HORIZONTAL);
            root.setBaselineAligned(false);

            // 左侧垂直时间轴轨：[miniBadge] + [railLine]
            LinearLayout railCol = new LinearLayout(context);
            railCol.setOrientation(VERTICAL);
            railCol.setGravity(Gravity.CENTER_HORIZONTAL);

            miniBadge = new FrameLayout(context);
            int miniSize = theme.dp(15f);
            miniIcon = theme.icon(R.drawable.ic_ai_check, COLOR_COMPLETED);
            int miniIconSize = theme.dp(9f);
            miniBadge.addView(miniIcon, new FrameLayout.LayoutParams(
                    miniIconSize, miniIconSize, Gravity.CENTER));
            LayoutParams miniLp = new LayoutParams(miniSize, miniSize);
            miniLp.topMargin = theme.dp(2f);
            railCol.addView(miniBadge, miniLp);

            railLine = new View(context);
            int railColor = ColorUtils.setAlphaComponent(
                    theme.text3, theme.isDark() ? 0x3D : 0x33);
            railLine.setBackground(theme.rounded(railColor, 1f));
            LayoutParams railLineLp = new LayoutParams(Math.max(2, theme.dp(1.5f)), 0, 1f);
            railLineLp.topMargin = theme.dp(3f);
            railLineLp.bottomMargin = theme.dp(2f);
            railCol.addView(railLine, railLineLp);

            LayoutParams railColLp = new LayoutParams(
                    theme.dp(18f), ViewGroup.LayoutParams.MATCH_PARENT);
            root.addView(railCol, railColLp);

            // 右侧内容列：标题 -> 来源/状态/耗时 -> 本地化摘要 -> 缩略图条
            contentCol = new LinearLayout(context);
            contentCol.setOrientation(VERTICAL);
            LayoutParams contentLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            contentLp.setMarginStart(theme.dp(8f));

            rowTitle = theme.text(12f, theme.text1, AiTheme.Weight.MEDIUM);
            rowTitle.setMaxLines(2);
            rowTitle.setEllipsize(TextUtils.TruncateAt.END);
            contentCol.addView(rowTitle, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            rowMeta = theme.text(11f, theme.text3);
            rowMeta.setMaxLines(2);
            rowMeta.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams rowMetaLp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowMetaLp.topMargin = theme.dp(1.5f);
            contentCol.addView(rowMeta, rowMetaLp);

            rowSummary = theme.text(11f, theme.text2);
            rowSummary.setMaxLines(2);
            rowSummary.setEllipsize(TextUtils.TruncateAt.END);
            rowSummary.setVisibility(GONE);
            LayoutParams rowSummaryLp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowSummaryLp.topMargin = theme.dp(2.5f);
            contentCol.addView(rowSummary, rowSummaryLp);

            rowMediaScroll = new HorizontalScrollView(context);
            rowMediaScroll.setHorizontalScrollBarEnabled(false);
            rowMediaScroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
            rowMediaScroll.setVisibility(GONE);

            rowMediaStrip = new LinearLayout(context);
            rowMediaStrip.setOrientation(HORIZONTAL);
            rowMediaStrip.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            rowMediaScroll.addView(rowMediaStrip, new HorizontalScrollView.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LayoutParams rowMediaLp = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowMediaLp.topMargin = theme.dp(6f);
            contentCol.addView(rowMediaScroll, rowMediaLp);

            root.addView(contentCol, contentLp);
        }

        void bind(
                @NonNull Context ctx,
                int index,
                @NonNull AgentToolTraceView trace,
                boolean isLast,
                @Nullable Runnable onMediaHeightChanged) {
            applyStatusVisual(miniBadge, miniIcon, trace.status());
            if (trace.isActive()) {
                startRowPulse();
            } else {
                stopRowPulse();
            }
            railLine.setVisibility(isLast ? GONE : VISIBLE);
            contentCol.setPadding(0, 0, 0, isLast ? 0 : theme.dp(10f));

            String actionTitle = resolveActionTitle(ctx, trace);
            rowTitle.setText((index + 1) + ". " + actionTitle);

            String meta = buildStepMeta(ctx, trace);
            rowMeta.setText(meta);
            rowMeta.setTextColor(trace.status() == AgentToolTraceView.Status.FAILED
                    ? COLOR_FAILED
                    : theme.text3);

            String summaryText = (trace.status() == AgentToolTraceView.Status.FAILED
                    || trace.status() == AgentToolTraceView.Status.CANCELLED)
                    ? null
                    : sanitizeDisplaySummary(trace.payload().summary(), actionTitle, meta);
            if (summaryText != null) {
                rowSummary.setText(summaryText);
                rowSummary.setVisibility(VISIBLE);
            } else {
                rowSummary.setText("");
                rowSummary.setVisibility(GONE);
            }

            bindMediaStrip(
                    rowMediaScroll,
                    rowMediaStrip,
                    trace.mediaAttachments(),
                    STEP_MEDIA_WIDTH_DP,
                    STEP_MEDIA_HEIGHT_DP,
                    STEP_MEDIA_RADIUS_DP,
                    STEP_MEDIA_GAP_DP,
                    onMediaHeightChanged);
        }

        private void startRowPulse() {
            if (rowPulseAnimator != null && rowPulseAnimator.isRunning()) {
                return;
            }
            rowPulseAnimator = ObjectAnimator.ofFloat(miniBadge, View.ALPHA, 1f, 0.42f);
            rowPulseAnimator.setDuration(680L);
            rowPulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
            rowPulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
            rowPulseAnimator.start();
        }

        void stopRowPulse() {
            if (rowPulseAnimator != null) {
                rowPulseAnimator.cancel();
                rowPulseAnimator = null;
            }
            miniBadge.setAlpha(1f);
        }

        void clearMedia() {
            stopRowPulse();
            clearMediaStrip(rowMediaScroll, rowMediaStrip);
        }
    }
}
