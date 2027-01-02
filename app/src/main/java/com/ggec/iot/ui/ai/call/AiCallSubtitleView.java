package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleAdapter;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleHandleBar;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItemView;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleLayoutMath;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleScrollEngine;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;

import java.util.List;

/**
 * 通话实时流式字幕抽屉容器（零抖动 + 精确贴底检测 + 实底手柄栏分层架构）：
 *
 * <p>核心工程不变量：
 * <ul>
 *   <li><b>1. 像素级真实贴底检测</b>：不依赖 {@code LinearLayoutManager.computeVerticalScrollRange()} 的
 *       均高估算值（图文混排场景下估算偏差可达数百像素，会导致“↓ 最新”误亮常驻）；改为基于末条
 *       {@code ViewHolder} 的真实底部像素坐标 + {@code canScrollVertically(1)} 精确判定，并仅在用户
 *       真正产生手势滑动（{@code SCROLL_STATE_DRAGGING}）时才允许进入上滑锁定态；</li>
 *   <li><b>2. 展开/收起零抖动</b>：全流程单次展开高度布局、零 {@code contentParallaxY} 伪位移、
 *       禁用垂直方向自动回弹抢控，过渡期间列表内容纹丝不动，由顶部实底手柄栏与 GPU 轮廓平滑揭开/合拢；</li>
 *   <li><b>3. 不遮挡、不截断底部文字</b>：关闭底部渐隐遮罩避免末行文字变暗发灰；“↓ 最新”胶囊仅在
 *       列表真正可向下滚动且用户上滑浏览历史时居中轻浮于底部安全槽位，绝不遮盖常规末行正文与点击热区。</li>
 * </ul></p>
 */
public final class AiCallSubtitleView extends FrameLayout {

    public interface SheetInteractionListener {
        void onToggleExpand();

        void onDragStart();

        void onDragDelta(float totalDyPx);

        void onDragEnd(float velocityYPxPerSec, boolean cancelled);
    }

    public static final float MAX_HEIGHT_DP = 280f;
    private static final float CONTENT_TOP_PADDING_DP = 10f;
    private static final float CONTENT_BOTTOM_PADDING_DP = 14f;

    private final AiTheme theme;
    private final GradientDrawable cardSurfaceBg;
    private final GradientDrawable cardBorderOverlay;
    private final RecyclerView recyclerView;
    private final LinearLayoutManager layoutManager;
    private final AiSubtitleAdapter adapter;
    private final AiSubtitleHandleBar handleBar;
    private final TextView scrollPill;
    private final AiSubtitleScrollEngine scrollEngine;
    private final AiSubtitleItemView measureScratchView;
    private final Rect viewportClipRect = new Rect();
    private final Rect handleClipRect = new Rect();

    private final int handleBarHeightPx;
    private final int contentTopPadPx;
    private final int contentBottomPadPx;
    private final int maxCollapsedHeightPx;
    private final int bottomTolerancePx;

    @Nullable
    private SheetInteractionListener interactionListener;
    private List<AiSubtitleItem> lastRenderedItems = List.of();
    private boolean lastCaptionsEnabled;

    private int forcedHeightPx = -1;
    private float currentHorizontalInnerPadPx;
    private float cornerRadiusDp = AiSubtitleLayoutMath.COLLAPSED_CORNER_RADIUS_DP;
    private float visualTopInsetPx;
    private float visualSideInsetPx;
    private boolean sheetTransitionActive;

    public AiCallSubtitleView(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;
        this.handleBarHeightPx = theme.dp(AiSubtitleHandleBar.BAR_HEIGHT_DP);
        this.contentTopPadPx = theme.dp(CONTENT_TOP_PADDING_DP);
        this.contentBottomPadPx = theme.dp(CONTENT_BOTTOM_PADDING_DP);
        this.maxCollapsedHeightPx = theme.dp(MAX_HEIGHT_DP);
        this.bottomTolerancePx = theme.dp(24f);
        this.currentHorizontalInnerPadPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);

        // 1. 卡片表面底色 + 顶层一体化边框（禁用半透明阴影内渗）
        int surfaceColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.card, 0xCC)
                : ColorUtils.setAlphaComponent(AiTheme.MEDIA_WHITE, 0xF2);
        int borderColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.text1, 0x1E)
                : theme.cardStroke;
        cardSurfaceBg = theme.rounded(surfaceColor, cornerRadiusDp);
        cardBorderOverlay = new GradientDrawable();
        cardBorderOverlay.setColor(0x00000000);
        cardBorderOverlay.setCornerRadius(theme.dpf(cornerRadiusDp));
        cardBorderOverlay.setStroke(Math.max(1, theme.dp(1f)), borderColor);

        setWillNotDraw(false);
        setClipChildren(true);
        setClipToPadding(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int left = Math.round(visualSideInsetPx);
                int top = Math.round(visualTopInsetPx);
                int right = Math.max(left, view.getWidth() - left);
                int bottom = Math.max(top, view.getHeight());
                outline.setRoundRect(left, top, right, bottom, theme.dpf(cornerRadiusDp));
                outline.setAlpha(0f);
            }
        });
        setClipToOutline(true);

        // 2. 独立内容滚动视口（严禁使用垂直 fadingEdge 以防压暗末行文字）
        recyclerView = new RecyclerView(context);
        recyclerView.setVerticalScrollBarEnabled(false);
        recyclerView.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        recyclerView.setClipToPadding(false);
        recyclerView.setClipChildren(true);
        recyclerView.setItemAnimator(null);
        recyclerView.setVerticalFadingEdgeEnabled(false);
        int initPadH = Math.round(currentHorizontalInnerPadPx);
        recyclerView.setPadding(initPadH, contentTopPadPx, initPadH, contentBottomPadPx);

        layoutManager = new LinearLayoutManager(context, RecyclerView.VERTICAL, false);
        layoutManager.setStackFromEnd(true);
        recyclerView.setLayoutManager(layoutManager);

        // 3. 像素级精确贴底度量的智能滚动引擎（彻底摆脱 LinearLayoutManager 均高估算误差）
        scrollEngine = new AiSubtitleScrollEngine(
                new AiSubtitleScrollEngine.ScrollTarget() {
                    @Override
                    public int getContentHeight() {
                        // 返回“距底部的真实剩余像素距离”作为虚拟 contentHeight，配合 viewport=0 精确判断贴底
                        return computeDistanceToBottomPx();
                    }

                    @Override
                    public int getViewportScrollY() {
                        return 0;
                    }

                    @Override
                    public int getViewportHeight() {
                        return 0;
                    }

                    @Override
                    public void scrollToBottomImmediate() {
                        long token = scrollEngine.programmaticToken();
                        if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
                            scrollRecyclerToBottomImmediate();
                        }
                        recyclerView.post(() -> {
                            if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
                                scrollRecyclerToBottomImmediate();
                            }
                            recyclerView.post(() -> scrollEngine.onProgrammaticScrollFinished(token));
                        });
                    }

                    @Override
                    public void smoothScrollToBottom() {
                        long token = scrollEngine.programmaticToken();
                        int count = adapter.getItemCount();
                        if (count > 0) {
                            recyclerView.smoothScrollToPosition(count - 1);
                        }
                        recyclerView.postDelayed(
                                () -> scrollEngine.onProgrammaticScrollFinished(token),
                                AiTheme.DURATION_SCROLL_SETTLE);
                    }
                },
                this::animatePillVisibility,
                bottomTolerancePx);

        adapter = new AiSubtitleAdapter(theme, () -> {
            if (!sheetTransitionActive) {
                requestCollapsedHeightRecompute();
                scrollEngine.onLayoutHeightChanged();
            }
        });
        this.measureScratchView = new AiSubtitleItemView(context, theme, null, adapter.toolExpandState());
        recyclerView.setAdapter(adapter);

        LayoutParams listLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        listLp.topMargin = handleBarHeightPx;
        addView(recyclerView, listLp);

        // 4. 顶部专属实底手柄栏（Z 轴高于列表，彻底隔离顶栏与滚动图文）
        handleBar = new AiSubtitleHandleBar(context, theme);
        handleBar.setGestureListener(new AiSubtitleHandleBar.GestureListener() {
            @Override
            public void onTapToggle() {
                if (interactionListener != null) {
                    interactionListener.onToggleExpand();
                }
            }

            @Override
            public void onDragStart() {
                if (interactionListener != null) {
                    interactionListener.onDragStart();
                }
            }

            @Override
            public void onDragDelta(float totalDyPx) {
                if (interactionListener != null) {
                    interactionListener.onDragDelta(totalDyPx);
                }
            }

            @Override
            public void onDragEnd(float velocityYPxPerSec, boolean cancelled) {
                if (interactionListener != null) {
                    interactionListener.onDragEnd(velocityYPxPerSec, cancelled);
                }
            }
        });
        handleBar.applyFrame(0f, theme.dpf(cornerRadiusDp), AiSubtitleLayoutMath.computeChevronRotation(0f), 0.25f);
        LayoutParams handleLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, handleBarHeightPx, Gravity.TOP);
        addView(handleBar, handleLp);

        // 5. 【↓ 最新】智能悬浮胶囊：仅在真正上滑查看历史时居中轻浮于底部，且隐藏时不占点击热区
        scrollPill = new TextView(context);
        scrollPill.setText("↓ 最新");
        scrollPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scrollPill.setTypeface(Typeface.DEFAULT_BOLD);
        scrollPill.setTextColor(theme.brand);
        scrollPill.setGravity(Gravity.CENTER);
        scrollPill.setPadding(theme.dp(12f), theme.dp(5f), theme.dp(12f), theme.dp(5f));
        int pillBgColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.cardElevated, 0xF2)
                : theme.base.pillElevated;
        scrollPill.setBackground(theme.roundedStroke(pillBgColor, 999f, theme.brandBorder, 1f));
        scrollPill.setElevation(theme.dp(6f));
        scrollPill.setVisibility(GONE);
        scrollPill.setClickable(true);
        scrollPill.setFocusable(true);
        scrollPill.setOnClickListener(v -> scrollEngine.onScrollToLatestClicked());
        AppMotion.attachPressFeedback(scrollPill, AppTokens.PRESS_SCALE_PILL);

        LayoutParams pillLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pillLp.bottomMargin = theme.dp(10f);
        addView(scrollPill, pillLp);

        // 6. 仅由真实列表滚动手势（SCROLL_STATE_DRAGGING）驱动滚动引擎，点击图片/条目绝不误触发“↓ 最新”
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (sheetTransitionActive) {
                    return;
                }
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    scrollEngine.onTouchDownOrMove();
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    scrollEngine.onTouchUpOrCancel();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (!sheetTransitionActive) {
                    scrollEngine.onScrollChanged(computeDistanceToBottomPx());
                }
            }
        });
        recyclerView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!sheetTransitionActive && (b - t) != (ob - ot)) {
                scrollEngine.onLayoutHeightChanged();
                // 视口变高后（例如刚展开完毕，所有消息已尽收眼底）立刻复核是否已在底部，避免残留旧“↓ 最新”胶囊
                if (scrollEngine.isScrolledUp() && computeDistanceToBottomPx() <= bottomTolerancePx) {
                    scrollEngine.evaluateScrollPosition();
                }
            }
        });
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                requestCollapsedHeightRecompute();
            }

            @Override
            public void onItemRangeChanged(int positionStart, int itemCount, @Nullable Object payload) {
                requestCollapsedHeightRecompute();
            }

            @Override
            public void onItemRangeInserted(int positionStart, int itemCount) {
                requestCollapsedHeightRecompute();
            }

            @Override
            public void onItemRangeRemoved(int positionStart, int itemCount) {
                requestCollapsedHeightRecompute();
            }
        });

        setVisibility(GONE);
    }

    /**
     * 计算列表内容距底部的真实像素距离（零估算误差）：
     * <ul>
     *   <li>若不可继续向下滚动（{@code !canScrollVertically(1)}）直接返回 {@code 0}；</li>
     *   <li>若末条消息已在屏幕内，返回其真实下沿与视口内底部的精确像素差；</li>
     *   <li>若末条消息在屏幕下方不可见，返回大于容差的确定正值。</li>
     * </ul>
     */
    private int computeDistanceToBottomPx() {
        int count = adapter.getItemCount();
        if (count <= 0 || !recyclerView.isLaidOut()) {
            return 0;
        }
        if (!recyclerView.canScrollVertically(1)) {
            return 0;
        }
        View lastView = layoutManager.findViewByPosition(count - 1);
        if (lastView == null) {
            return bottomTolerancePx * 4;
        }
        int viewportBottom = recyclerView.getHeight() - recyclerView.getPaddingBottom();
        return Math.max(0, lastView.getBottom() - viewportBottom);
    }

    private void requestCollapsedHeightRecompute() {
        if (forcedHeightPx < 0 && !sheetTransitionActive && getVisibility() == VISIBLE) {
            post(() -> {
                if (forcedHeightPx < 0 && !sheetTransitionActive && getVisibility() == VISIBLE) {
                    requestLayout();
                }
            });
        }
    }

    public void setSheetInteractionListener(@Nullable SheetInteractionListener listener) {
        this.interactionListener = listener;
    }

    /** 标记抽屉展开/收起/拖拽过渡是否进行中：期间冻结滚动引擎与高度重测，保证画面绝对稳定。 */
    public void setSheetTransitionActive(boolean active) {
        this.sheetTransitionActive = active;
    }

    /**
     * 应用单帧抽屉视觉状态（零 {@code requestLayout}、零文本折行刷新、零内容上下抖动）：
     * 内容列表保持物理静止，仅由卡片轮廓、顶栏位置与内容上沿裁切平滑揭开或收拢历史消息。
     */
    public void applySheetFrame(@NonNull AiSubtitleLayoutMath.SheetFrame frame) {
        visualTopInsetPx = Math.max(0f, frame.topInsetPx());
        visualSideInsetPx = Math.max(0f, frame.sideInsetPx());

        if (Math.abs(cornerRadiusDp - frame.cornerRadiusDp()) >= 0.05f) {
            cornerRadiusDp = frame.cornerRadiusDp();
            float rPx = theme.dpf(cornerRadiusDp);
            cardSurfaceBg.setCornerRadius(rPx);
            cardBorderOverlay.setCornerRadius(rPx);
        }

        float rPx = theme.dpf(cornerRadiusDp);
        handleBar.applyFrame(
                frame.expandProgress(),
                rPx,
                frame.chevronRotationDeg(),
                frame.headerDividerAlpha());

        handleBar.setTranslationY(visualTopInsetPx);
        applyClipBounds();
        invalidateOutline();
        invalidate();
    }

    /** 清理过渡期间临时裁切，归位至静止展开态或收起态，并同步复核贴底状态。 */
    public void clearSheetTransition(float finalExpandProgress) {
        visualTopInsetPx = 0f;
        visualSideInsetPx = 0f;
        float finalCornerDp = AiSubtitleLayoutMath.computeCornerRadiusDp(finalExpandProgress);
        cornerRadiusDp = finalCornerDp;
        float rPx = theme.dpf(finalCornerDp);
        cardSurfaceBg.setCornerRadius(rPx);
        cardBorderOverlay.setCornerRadius(rPx);
        handleBar.applyFrame(
                finalExpandProgress,
                rPx,
                AiSubtitleLayoutMath.computeChevronRotation(finalExpandProgress),
                finalExpandProgress >= 0.5f ? 0.65f : 0.25f);
        handleBar.setTranslationY(0f);
        handleBar.setClipBounds(null);
        recyclerView.setTranslationY(0f);
        recyclerView.setClipBounds(null);
        invalidateOutline();
        invalidate();

        post(() -> {
            if (!sheetTransitionActive) {
                if (scrollEngine.isScrolledUp() && computeDistanceToBottomPx() <= bottomTolerancePx) {
                    scrollEngine.evaluateScrollPosition();
                } else if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching()) {
                    scrollRecyclerToBottomImmediate();
                }
            }
        });
    }

    /**
     * 切换内容区水平内边距（与宿主外边距之和恒定为 34dp，保证展开/收起前后文本折行宽度严格一致）。
     */
    public void setHorizontalInnerPaddingDp(float padDp) {
        int padPx = theme.dp(padDp);
        if (Math.round(currentHorizontalInnerPadPx) != padPx
                || recyclerView.getPaddingLeft() != padPx
                || recyclerView.getPaddingRight() != padPx) {
            currentHorizontalInnerPadPx = padPx;
            recyclerView.setPadding(padPx, contentTopPadPx, padPx, contentBottomPadPx);
        }
    }

    /**
     * 设置固定高度（展开态或过渡态）；传入 {@code < 0} 恢复收起态自然内容高度（上限 {@value #MAX_HEIGHT_DP}dp）。
     */
    public void setForcedHeightPx(int heightPx) {
        int normalized = heightPx < 0 ? -1 : heightPx;
        if (forcedHeightPx != normalized) {
            forcedHeightPx = normalized;
            requestLayout();
        }
    }

    /**
     * 精确预估收起态下当前字幕内容在指定宽度下的自然高度（含顶栏，范围 [minCollapsed, MAX_HEIGHT_DP]），
     * 供展开/收起物理动画精确计算起点与终点，彻底消除落位跳变。
     */
    public int measureNaturalCollapsedHeight(int targetCardWidthPx) {
        int minH = handleBarHeightPx + contentTopPadPx + contentBottomPadPx + theme.dp(36f);
        int count = lastRenderedItems.size();
        if (count == 0 || targetCardWidthPx <= 0) {
            return Math.min(maxCollapsedHeightPx, minH);
        }

        // 优先直接采样 RecyclerView 已真实布局的条目高度总和（含异步解码后的图片真实高度，零误差）
        int padH = theme.dp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
        int expectedInnerW = Math.max(1, targetCardWidthPx - padH * 2);
        int currentInnerW = recyclerView.getWidth() - recyclerView.getPaddingLeft() - recyclerView.getPaddingRight();
        if (recyclerView.isLaidOut() && Math.abs(currentInnerW - expectedInnerW) <= 2) {
            int childCount = recyclerView.getChildCount();
            if (childCount == count && childCount > 0) {
                int measuredContent = contentTopPadPx + contentBottomPadPx;
                for (int i = 0; i < childCount; i++) {
                    View child = recyclerView.getChildAt(i);
                    measuredContent += child.getHeight();
                }
                return Math.max(minH, Math.min(maxCollapsedHeightPx, handleBarHeightPx + measuredContent));
            }
            if (recyclerView.canScrollVertically(-1) || recyclerView.canScrollVertically(1)) {
                return maxCollapsedHeightPx;
            }
        }

        int contentH = contentTopPadPx + contentBottomPadPx;
        int start = Math.max(0, count - 6);
        int wSpec = MeasureSpec.makeMeasureSpec(expectedInnerW, MeasureSpec.EXACTLY);
        int hSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        for (int i = start; i < count; i++) {
            measureScratchView.bind(lastRenderedItems.get(i), i == count - 1);
            measureScratchView.measure(wSpec, hSpec);
            contentH += measureScratchView.getMeasuredHeight();
            if (handleBarHeightPx + contentH >= maxCollapsedHeightPx) {
                return maxCollapsedHeightPx;
            }
        }
        return Math.max(minH, Math.min(maxCollapsedHeightPx, handleBarHeightPx + contentH));
    }

    /** 仅绑定非空字幕数据（宿主负责统筹显隐动效）。 */
    public void bindItems(@NonNull List<AiSubtitleItem> items) {
        if (items.isEmpty()) {
            return;
        }
        if (lastCaptionsEnabled && (items == lastRenderedItems || items.equals(lastRenderedItems))) {
            return;
        }
        int prevCount = lastRenderedItems.size();
        String prevLastId = prevCount > 0 ? lastRenderedItems.get(prevCount - 1).id() : "";
        lastRenderedItems = List.copyOf(items);
        lastCaptionsEnabled = true;

        int count = items.size();
        AiSubtitleItem newest = items.get(count - 1);
        boolean appendedNewUserTurn = count > prevCount
                && !newest.id().equals(prevLastId)
                && newest.isUser();

        adapter.submitItems(lastRenderedItems);
        scrollEngine.onContentUpdated(true, appendedNewUserTurn);
    }

    /** 清空字幕内容与滚动状态。 */
    public void clearItems() {
        lastRenderedItems = List.of();
        lastCaptionsEnabled = false;
        adapter.clear();
        scrollEngine.onContentUpdated(false);
    }

    public void renderItems(@NonNull List<AiSubtitleItem> items, boolean visible) {
        if (!visible || items.isEmpty()) {
            setVisibility(GONE);
            clearItems();
            return;
        }
        setVisibility(VISIBLE);
        bindItems(items);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        int left = Math.round(visualSideInsetPx);
        int top = Math.round(visualTopInsetPx);
        int right = Math.max(left, getWidth() - left);
        int bottom = Math.max(top, getHeight());
        cardSurfaceBg.setBounds(left, top, right, bottom);
        cardSurfaceBg.draw(canvas);
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        super.dispatchDraw(canvas);
        int left = Math.round(visualSideInsetPx);
        int top = Math.round(visualTopInsetPx);
        int right = Math.max(left, getWidth() - left);
        int bottom = Math.max(top, getHeight());
        cardBorderOverlay.setBounds(left, top, right, bottom);
        cardBorderOverlay.draw(canvas);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        if (forcedHeightPx >= 0) {
            int exactH = MeasureSpec.makeMeasureSpec(forcedHeightPx, MeasureSpec.EXACTLY);
            super.onMeasure(widthMeasureSpec, exactH);
            setMeasuredDimension(getMeasuredWidth(), forcedHeightPx);
            return;
        }

        int mode = MeasureSpec.getMode(heightMeasureSpec);
        int availH = MeasureSpec.getSize(heightMeasureSpec);
        int capH = (mode == MeasureSpec.UNSPECIFIED)
                ? maxCollapsedHeightPx
                : Math.min(availH, maxCollapsedHeightPx);

        int naturalH = measureNaturalCollapsedHeight(widthSize);
        int targetH = Math.min(capH, naturalH);
        int exactH = MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY);
        super.onMeasure(widthMeasureSpec, exactH);
        setMeasuredDimension(getMeasuredWidth(), targetH);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // 展开/收起过渡期间由单次展开布局锚定位置，禁止 onLayout 触发额外滚跳
        if (!sheetTransitionActive
                && !scrollEngine.isScrolledUp()
                && !scrollEngine.isUserTouching()
                && !recyclerView.isInLayout()) {
            scrollRecyclerToBottomImmediate();
        }
        if (sheetTransitionActive || visualTopInsetPx > 0.01f || visualSideInsetPx > 0.01f) {
            applyClipBounds();
        }
    }

    private void applyClipBounds() {
        int rvW = recyclerView.getWidth();
        int rvH = recyclerView.getHeight();
        if (rvW > 0 && rvH > 0) {
            int clipTop = Math.max(0, Math.round(visualTopInsetPx));
            int clipLeft = Math.max(0, Math.round(visualSideInsetPx));
            int clipRight = Math.max(clipLeft, rvW - clipLeft);
            int clipBottom = Math.max(clipTop, rvH);
            if (clipTop > 0 || clipLeft > 0) {
                viewportClipRect.set(clipLeft, clipTop, clipRight, clipBottom);
                recyclerView.setClipBounds(viewportClipRect);
            } else {
                recyclerView.setClipBounds(null);
            }
        }
        int hostW = getWidth();
        if (hostW > 0 && handleBar.getWidth() > 0) {
            int inset = Math.round(visualSideInsetPx);
            if (inset > 0) {
                handleClipRect.set(inset, 0, Math.max(inset, hostW - inset), handleBar.getHeight());
                handleBar.setClipBounds(handleClipRect);
            } else {
                handleBar.setClipBounds(null);
            }
        }
    }

    private void scrollRecyclerToBottomImmediate() {
        int count = adapter.getItemCount();
        if (count <= 0) {
            return;
        }
        layoutManager.scrollToPositionWithOffset(count - 1, Integer.MIN_VALUE / 2);
    }

    /** 展开/收起过渡期间若处于跟随最新态，在展开布局的首帧同步锚定底部一次（绝不重复跳动）。 */
    public void anchorBottomForSheetTransition() {
        if (!scrollEngine.isScrolledUp() && !scrollEngine.isUserTouching() && !recyclerView.isInLayout()) {
            scrollRecyclerToBottomImmediate();
        }
    }

    private void animatePillVisibility(boolean visible) {
        AppMotion.setVisibilityScaleFade(scrollPill, visible, isAttachedToWindow() && isLaidOut());
    }
}
