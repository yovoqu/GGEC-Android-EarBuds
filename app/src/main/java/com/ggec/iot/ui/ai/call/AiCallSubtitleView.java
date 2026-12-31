package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItemView;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleLayoutMath;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleScrollEngine;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;

import java.util.ArrayList;
import java.util.List;

/**
 * 通话实时流式字幕卡片复合容器 (AiCallSubtitleView)。
 *
 * <p>严格遵循高内聚低耦合与 MVVM 架构：
 * <ul>
 *   <li><b>数据层解耦</b>：仅依赖不可变 {@link AiSubtitleItem} 列表，单一真实数据源；</li>
 *   <li><b>行为层解耦</b>：滚动判定与防弹回状态机交由 {@link AiSubtitleScrollEngine} 独立驱动；</li>
 *   <li><b>视图层解耦</b>：单条消息卡片由独立组件 {@link AiSubtitleItemView} 负责排版折行；</li>
 *   <li><b>零抖动展开/收起</b>：展开与收起动画全程通过 GPU 轮廓裁切与绘制边界驱动（零逐帧
 *       {@code requestLayout}、零文本重排折行跳动、零异步滚动回弹）。</li>
 * </ul>
 * </p>
 */
public final class AiCallSubtitleView extends FrameLayout {

    public interface OnExpandToggleListener {
        void onToggleExpand();
    }

    public static final float MAX_HEIGHT_DP = 280f;
    private static final float HANDLE_BAR_HEIGHT_DP = 32f;
    private static final float HANDLE_PILL_WIDTH_DP = 44f;
    private static final float HANDLE_PILL_HEIGHT_DP = 20f;
    private static final float HANDLE_ICON_SIZE_DP = 16f;

    private final AiTheme theme;
    private final GradientDrawable cardBackground;
    private final LinearLayout contentColumn;
    private final FrameLayout expandHandleBar;
    private final FrameLayout expandPill;
    private final ImageView expandChevronIcon;
    private final ScrollView scrollView;
    private final LinearLayout textContainer;
    private final TextView scrollPill;
    private final AiSubtitleScrollEngine scrollEngine;
    private final List<AiSubtitleItemView> itemViews = new ArrayList<>();
    private final Rect scrollClipRect = new Rect();

    @Nullable
    private OnExpandToggleListener expandToggleListener;
    private List<AiSubtitleItem> lastRenderedItems = List.of();
    private boolean lastCaptionsEnabled = false;
    private int forcedHeightPx = -1;
    private float cornerRadiusDp = AiSubtitleLayoutMath.COLLAPSED_CORNER_RADIUS_DP;
    private float visualTopClipPx = 0f;
    private float visualSideInsetPx = 0f;
    private boolean boundsAnimationActive = false;

    public AiCallSubtitleView(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;

        int padH = theme.dp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
        int padBottom = theme.dp(12f);

        // 1. 歌词式轻盈半透明磨砂层：自绘于动态裁切边界内，支持零 requestLayout 丝滑形变
        int cardBgColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.card, 0x8C)
                : ColorUtils.setAlphaComponent(AiTheme.MEDIA_WHITE, 0xEE);
        cardBackground = theme.roundedStroke(cardBgColor, cornerRadiusDp, theme.glassStroke, 1f);
        setWillNotDraw(false);
        setPadding(padH, 0, padH, padBottom);

        // 2. 柔光裁切轮廓（边界与圆角随展开态在 GPU 合成层实时平滑过渡）
        setClipChildren(true);
        setClipToPadding(true);
        setElevation(theme.dp(2f));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int left = Math.round(visualSideInsetPx);
                int top = Math.round(visualTopClipPx);
                int right = Math.max(left, view.getWidth() - left);
                int bottom = Math.max(top, view.getHeight());
                outline.setRoundRect(left, top, right, bottom, theme.dp(cornerRadiusDp));
                outline.setAlpha(1.0f);
            }
        });
        setClipToOutline(true);

        int subShadowColor = theme.isDark() ? AiTheme.MEDIA_BLACK : theme.text1;
        setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(subShadowColor, theme.isDark() ? 0x50 : 0x16));
        setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(subShadowColor, theme.isDark() ? 0x28 : 0x0B));

        // 3. 主垂直内容列（顶部展开/收起图标条 + 字幕滚动区）
        contentColumn = new LinearLayout(context);
        contentColumn.setOrientation(LinearLayout.VERTICAL);
        contentColumn.setClipChildren(false);
        contentColumn.setClipToPadding(false);

        // 3a. 面板上方展开/收回图标条
        expandHandleBar = new FrameLayout(context);
        expandHandleBar.setClickable(true);
        expandHandleBar.setFocusable(true);
        expandHandleBar.setContentDescription(context.getString(R.string.ai_call_subtitle_expand));

        expandPill = new FrameLayout(context);
        int pillFill = ColorUtils.setAlphaComponent(theme.text1, theme.isDark() ? 0x14 : 0x0E);
        GradientDrawable handlePillBg = theme.roundedStroke(pillFill, 999f, theme.glassStroke, 0.75f);
        GradientDrawable handleRippleMask = new GradientDrawable();
        handleRippleMask.setCornerRadius(theme.dp(999f));
        handleRippleMask.setColor(AiTheme.MEDIA_WHITE);
        expandPill.setBackground(new RippleDrawable(
                ColorStateList.valueOf(theme.brandSoft), handlePillBg, handleRippleMask));

        expandChevronIcon = new ImageView(context);
        expandChevronIcon.setImageResource(R.drawable.ic_ai_chevron_down);
        expandChevronIcon.setColorFilter(theme.text2);
        expandChevronIcon.setRotation(AiSubtitleLayoutMath.computeChevronRotation(0f));
        int iconPx = theme.dp(HANDLE_ICON_SIZE_DP);
        LayoutParams iconLp = new LayoutParams(iconPx, iconPx);
        iconLp.gravity = Gravity.CENTER;
        expandPill.addView(expandChevronIcon, iconLp);

        LayoutParams handlePillLp = new LayoutParams(
                theme.dp(HANDLE_PILL_WIDTH_DP), theme.dp(HANDLE_PILL_HEIGHT_DP));
        handlePillLp.gravity = Gravity.CENTER;
        expandHandleBar.addView(expandPill, handlePillLp);

        AppMotion.attachPressFeedback(expandHandleBar, expandPill, AppTokens.PRESS_SCALE_PILL);
        expandHandleBar.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (expandToggleListener != null) {
                expandToggleListener.onToggleExpand();
            }
        });

        contentColumn.addView(expandHandleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(HANDLE_BAR_HEIGHT_DP)));

        // 3b. 滚动视图容器
        scrollView = new ScrollView(context);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        scrollView.setClipChildren(true);
        scrollView.setClipToPadding(true);
        scrollView.setVerticalFadingEdgeEnabled(true);
        scrollView.setFadingEdgeLength(theme.dp(24f));

        // 4. 消息回合垂直列表容器
        textContainer = new LinearLayout(context);
        textContainer.setOrientation(LinearLayout.VERTICAL);

        scrollView.addView(textContainer, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentColumn.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addView(contentColumn, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 5. 【↓ 最新】智能悬浮胶囊：在上滑阅读历史时轻巧呼出，支持一键平滑归位
        scrollPill = new TextView(context);
        scrollPill.setText("↓ 最新");
        scrollPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        scrollPill.setTypeface(Typeface.DEFAULT_BOLD);
        scrollPill.setTextColor(theme.brand);
        scrollPill.setGravity(Gravity.CENTER);
        int pillPadH = theme.dp(10f);
        int pillPadV = theme.dp(4f);
        scrollPill.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);

        GradientDrawable pillBg = theme.roundedStroke(
                theme.base.pillElevated,
                13f,
                theme.brandSoft,
                1f
        );
        scrollPill.setBackground(pillBg);
        scrollPill.setElevation(theme.dp(4f));
        scrollPill.setVisibility(GONE);

        LayoutParams pillParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillParams.gravity = Gravity.BOTTOM | Gravity.END;
        pillParams.bottomMargin = theme.dp(4f);
        pillParams.rightMargin = theme.dp(4f);
        addView(scrollPill, pillParams);

        // 6. 构造独立防弹回智能滚动引擎
        scrollEngine = new AiSubtitleScrollEngine(
                new AiSubtitleScrollEngine.ScrollTarget() {
                    @Override
                    public int getContentHeight() {
                        View content = scrollView.getChildAt(0);
                        return content != null ? content.getHeight() : 0;
                    }

                    @Override
                    public int getViewportScrollY() {
                        return scrollView.getScrollY();
                    }

                    @Override
                    public int getViewportHeight() {
                        return Math.max(0, scrollView.getHeight()
                                - scrollView.getPaddingTop()
                                - scrollView.getPaddingBottom());
                    }

                    @Override
                    public void scrollToBottomImmediate() {
                        long token = scrollEngine.programmaticToken();
                        if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
                            scrollView.scrollTo(0, computeMaxScrollY());
                        }
                        scrollView.post(() -> {
                            if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
                                scrollView.scrollTo(0, computeMaxScrollY());
                            }
                            scrollView.post(() -> scrollEngine.onProgrammaticScrollFinished(token));
                        });
                    }

                    @Override
                    public void smoothScrollToBottom() {
                        long token = scrollEngine.programmaticToken();
                        scrollView.smoothScrollTo(0, computeMaxScrollY());
                        scrollView.postDelayed(() -> scrollEngine.onProgrammaticScrollFinished(token),
                                AiTheme.DURATION_SCROLL_SETTLE);
                    }
                },
                this::animatePillVisibility,
                theme.dp(24f)
        );

        textContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!boundsAnimationActive && (bottom - top) != (oldBottom - oldTop)) {
                scrollEngine.onLayoutHeightChanged();
            }
        });
        scrollView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!boundsAnimationActive && (bottom - top) != (oldBottom - oldTop)) {
                scrollEngine.onLayoutHeightChanged();
            }
        });

        scrollPill.setClickable(true);
        scrollPill.setFocusable(true);
        scrollPill.setOnClickListener(v -> scrollEngine.onScrollToLatestClicked());
        AppMotion.attachPressFeedback(scrollPill, AppTokens.PRESS_SCALE_PILL);

        scrollView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                scrollEngine.onTouchDownOrMove();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                scrollEngine.onTouchUpOrCancel();
            }
            return false;
        });

        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (!boundsAnimationActive) {
                scrollEngine.onScrollChanged(scrollY);
            }
        });

        setVisibility(GONE);
    }

    public void setOnExpandToggleListener(@Nullable OnExpandToggleListener listener) {
        this.expandToggleListener = listener;
    }

    /**
     * 标记展开/收起动画是否进行中：动画期间禁止异步 {@code scrollView.post()} 回弹，
     * 改为布局阶段同步贴底，彻底消除展开/收起时的上下抖动。
     */
    public void setBoundsAnimationActive(boolean active) {
        boundsAnimationActive = active;
    }

    /**
     * 零 {@code requestLayout} 的 GPU 边界裁切与手柄/内容联动更新：
     * 展开与收起动画逐帧调用此方法，彻底规避逐帧重测、文本重排折行与滚动跳动。
     */
    public void setAnimatedVisualCrop(
            float topClipPx,
            float sideInsetPx,
            float nextCornerRadiusDp,
            float expandProgress) {
        visualTopClipPx = Math.max(0f, topClipPx);
        visualSideInsetPx = Math.max(0f, sideInsetPx);
        if (Math.abs(cornerRadiusDp - nextCornerRadiusDp) >= 0.05f) {
            cornerRadiusDp = nextCornerRadiusDp;
            cardBackground.setCornerRadius(theme.dp(nextCornerRadiusDp));
        }
        setExpandVisualProgress(expandProgress);

        expandHandleBar.setTranslationY(visualTopClipPx);
        scrollPill.setTranslationX(-visualSideInsetPx);
        applyScrollVisualAnchor();

        invalidateOutline();
        invalidate();
    }

    /** 清除动画态临时裁切偏移，归位至静止布局态。 */
    public void clearAnimatedVisualCrop(float finalCornerRadiusDp, float finalExpandProgress) {
        visualTopClipPx = 0f;
        visualSideInsetPx = 0f;
        if (Math.abs(cornerRadiusDp - finalCornerRadiusDp) >= 0.05f) {
            cornerRadiusDp = finalCornerRadiusDp;
            cardBackground.setCornerRadius(theme.dp(finalCornerRadiusDp));
        }
        setExpandVisualProgress(finalExpandProgress);
        expandHandleBar.setTranslationY(0f);
        scrollPill.setTranslationX(0f);
        scrollView.setTranslationY(0f);
        scrollView.setClipBounds(null);
        invalidateOutline();
        invalidate();
    }

    /**
     * 切换卡片左右内边距（与外边距互补，确保展开/收起前后文本排版宽度严格恒定、零折行刷新）。
     */
    public void setHorizontalInnerPaddingDp(float padDp) {
        int padPx = theme.dp(padDp);
        if (getPaddingLeft() != padPx || getPaddingRight() != padPx) {
            setPadding(padPx, getPaddingTop(), padPx, getPaddingBottom());
        }
    }

    /**
     * 设置展开态下的固定高度；传入 {@code < 0} 恢复收起态自适应包裹测量。
     */
    public void setForcedHeightPx(int heightPx) {
        int normalized = heightPx < 0 ? -1 : heightPx;
        if (forcedHeightPx != normalized) {
            forcedHeightPx = normalized;
            requestLayout();
        }
    }

    /**
     * 同步展开进度对应的视觉状态（顶部箭头平滑 180° 旋转及无障碍文案切换）。
     */
    public void setExpandVisualProgress(float expandProgress) {
        expandChevronIcon.setRotation(AiSubtitleLayoutMath.computeChevronRotation(expandProgress));
        expandHandleBar.setContentDescription(getContext().getString(
                expandProgress >= 0.5f ? R.string.ai_call_subtitle_collapse : R.string.ai_call_subtitle_expand));
    }

    /**
     * 同步卡片圆角半径，配合展开宽度变化呈现细腻形变。
     */
    public void setCardCornerRadiusDp(float radiusDp) {
        if (Math.abs(cornerRadiusDp - radiusDp) < 0.05f) {
            return;
        }
        cornerRadiusDp = radiusDp;
        cardBackground.setCornerRadius(theme.dp(radiusDp));
        invalidateOutline();
        invalidate();
    }

    /**
     * 预估收起态下指定卡片宽度时的自然内容高度（上限 {@value #MAX_HEIGHT_DP}dp），
     * 供收起动画与首次显现动画精确对齐目标高度，消除落位瞬跳。
     */
    public int measureNaturalCollapsedHeight(int targetCardWidthPx) {
        int maxH = theme.dp(MAX_HEIGHT_DP);
        int collapsedPadH = theme.dp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
        int innerWidth = Math.max(0, targetCardWidthPx - collapsedPadH * 2);
        int verticalPad = getPaddingTop() + getPaddingBottom();
        int maxInnerH = Math.max(0, maxH - verticalPad);
        contentColumn.measure(
                MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(maxInnerH, MeasureSpec.AT_MOST)
        );
        int minH = theme.dp(HANDLE_BAR_HEIGHT_DP) + verticalPad;
        return Math.max(minH, Math.min(maxH, contentColumn.getMeasuredHeight() + verticalPad));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        int left = Math.round(visualSideInsetPx);
        int top = Math.round(visualTopClipPx);
        int right = Math.max(left, getWidth() - left);
        int bottom = Math.max(top, getHeight());
        cardBackground.setBounds(left, top, right, bottom);
        cardBackground.draw(canvas);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (forcedHeightPx >= 0) {
            int exactHSpec = MeasureSpec.makeMeasureSpec(forcedHeightPx, MeasureSpec.EXACTLY);
            super.onMeasure(widthMeasureSpec, exactHSpec);
            setMeasuredDimension(getMeasuredWidth(), forcedHeightPx);
            return;
        }

        int maxH = theme.dp(MAX_HEIGHT_DP);
        int mode = MeasureSpec.getMode(heightMeasureSpec);
        int size = MeasureSpec.getSize(heightMeasureSpec);

        if (mode == MeasureSpec.EXACTLY) {
            size = Math.min(size, maxH);
        } else if (mode == MeasureSpec.AT_MOST) {
            size = Math.min(size, maxH);
        } else {
            size = maxH;
            mode = MeasureSpec.AT_MOST;
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(size, mode));
        if (getMeasuredHeight() > maxH) {
            setMeasuredDimension(getMeasuredWidth(), maxH);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
            int maxScroll = computeMaxScrollY();
            if (scrollView.getScrollY() != maxScroll) {
                scrollView.setScrollY(maxScroll);
            }
        }
        if (visualTopClipPx > 0.01f) {
            applyScrollVisualAnchor();
        }
    }

    private void applyScrollVisualAnchor() {
        if (visualTopClipPx <= 0.01f) {
            scrollView.setTranslationY(0f);
            scrollView.setClipBounds(null);
            return;
        }
        int cardH = getHeight();
        int handleH = expandHandleBar.getHeight();
        int padBottom = getPaddingBottom();
        int fullScrollAreaH = Math.max(0, cardH - handleH - padBottom);
        int contentH = textContainer.getHeight();
        float scrollTransY;
        if (contentH <= 0 || fullScrollAreaH <= 0) {
            scrollTransY = visualTopClipPx;
        } else {
            scrollTransY = Math.min(visualTopClipPx, Math.max(0f, fullScrollAreaH - contentH));
        }
        scrollView.setTranslationY(scrollTransY);
        int clipTop = Math.max(0, Math.round(visualTopClipPx - scrollTransY));
        if (clipTop > 0 && scrollView.getWidth() > 0 && scrollView.getHeight() > 0) {
            scrollClipRect.set(0, clipTop, scrollView.getWidth(), scrollView.getHeight());
            scrollView.setClipBounds(scrollClipRect);
        } else {
            scrollView.setClipBounds(null);
        }
    }

    /**
     * 仅绑定非空字幕数据（不直接强制切换显隐，交由宿主编排丝滑入场/退场动画）。
     */
    public void bindItems(@NonNull List<AiSubtitleItem> items) {
        if (items.isEmpty()) {
            return;
        }
        if (lastCaptionsEnabled
                && (items == lastRenderedItems || items.equals(lastRenderedItems))) {
            return;
        }
        boolean wasVisible = getVisibility() == VISIBLE;
        int prevCount = lastRenderedItems.size();
        String prevLastId = prevCount > 0 ? lastRenderedItems.get(prevCount - 1).id() : "";
        lastRenderedItems = List.copyOf(items);
        lastCaptionsEnabled = true;

        int count = items.size();
        AiSubtitleItem newest = items.get(count - 1);
        boolean appendedNewUserTurn = count > prevCount
                && !newest.id().equals(prevLastId)
                && newest.isUser();
        boolean atFixedOrMaxHeight = boundsAnimationActive
                || forcedHeightPx >= 0
                || getHeight() >= theme.dp(MAX_HEIGHT_DP);
        if (wasVisible && count != itemViews.size() && !atFixedOrMaxHeight
                && isAttachedToWindow() && isLaidOut()) {
            LayoutBoundsChoreographer.beginHeightTransition(this, scrollPill, expandHandleBar);
        }

        while (itemViews.size() > count) {
            AiSubtitleItemView extra = itemViews.remove(itemViews.size() - 1);
            textContainer.removeView(extra);
        }

        for (int i = 0; i < count; i++) {
            AiSubtitleItem item = items.get(i);
            AiSubtitleItemView itemView;
            if (i < itemViews.size()) {
                itemView = itemViews.get(i);
            } else {
                itemView = new AiSubtitleItemView(getContext(), theme, scrollEngine::onLayoutHeightChanged);
                itemViews.add(itemView);
                textContainer.addView(itemView);
            }
            itemView.bind(item, i == count - 1);
        }

        scrollEngine.onContentUpdated(true, appendedNewUserTurn);
    }

    /** 清空字幕内容与滚动状态（建议在退场动画完成后调用，避免退场中途画面骤空）。 */
    public void clearItems() {
        lastRenderedItems = List.of();
        lastCaptionsEnabled = false;
        scrollEngine.onContentUpdated(false);
    }

    /**
     * 渲染结构化字幕项序列（所有默认/详细工具呈现策略均已由映射层收敛完毕）。
     */
    public void renderItems(@NonNull List<AiSubtitleItem> items, boolean visible) {
        if (!visible || items.isEmpty()) {
            setVisibility(GONE);
            clearItems();
            return;
        }
        setVisibility(VISIBLE);
        bindItems(items);
    }

    private int computeMaxScrollY() {
        View content = scrollView.getChildAt(0);
        if (content == null) {
            return 0;
        }
        int visibleHeight = Math.max(0, scrollView.getHeight()
                - scrollView.getPaddingTop()
                - scrollView.getPaddingBottom());
        return Math.max(0, content.getHeight() - visibleHeight);
    }

    private void animatePillVisibility(boolean visible) {
        if (scrollPill == null) {
            return;
        }
        AppMotion.setVisibilityScaleFade(scrollPill, visible,
                isAttachedToWindow() && isLaidOut());
    }
}
