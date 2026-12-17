package com.ggec.iot.ui.ai.settings;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 两个模式面板的切换宿主：保留预测量零整树重测优势，同时支持切换时的高度连续插值与轻滑交叉渐变。
 *
 * <p>非切换期只测量、绘制与触摸当前块，另一块移出屏外并关闭无障碍可见性；
 * 切换期在 {@link #onMeasure} 内插值高度，并在 {@link #dispatchDraw} 中同步渲染旧/新面板交叉滑移。</p>
 */
final class ModePanelSwitcher extends FrameLayout {

    private static final float SLIDE_OFFSET_DP = 18f;

    private int activeIndex = -1;
    private int previousIndex = -1;
    private float transitionProgress = 1f;
    private int startHeight;
    private int targetHeight;
    @Nullable
    private ValueAnimator switchAnimator;

    public ModePanelSwitcher(@NonNull Context context) {
        super(context);
    }

    public ModePanelSwitcher(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    void addPanel(@NonNull View panel) {
        addView(panel, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        panel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (activeIndex < 0) {
            activeIndex = 0;
            panel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
        applyRestPositions();
    }

    void setActive(int index) {
        if (index < 0 || index >= getChildCount() || index == activeIndex) {
            return;
        }
        if (switchAnimator != null) {
            switchAnimator.cancel();
            switchAnimator = null;
        }
        int prev = activeIndex;
        boolean forward = index > prev;
        activeIndex = index;

        if (!isAttachedToWindow() || !isLaidOut() || prev < 0 || getWidth() <= 0) {
            previousIndex = -1;
            transitionProgress = 1f;
            applyRestPositions();
            requestLayout();
            invalidate();
            return;
        }

        View prevView = getChildAt(prev);
        View nextView = getChildAt(activeIndex);
        int widthSpec = MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY);
        int heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        nextView.measure(widthSpec, heightSpec);

        startHeight = getHeight() > 0 ? getHeight() : prevView.getMeasuredHeight();
        targetHeight = nextView.getMeasuredHeight();
        previousIndex = prev;
        transitionProgress = 0f;

        float slidePx = SLIDE_OFFSET_DP * getResources().getDisplayMetrics().density;
        float dir = forward ? 1f : -1f;

        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(AppTokens.DURATION_PANEL);
        animator.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            transitionProgress = (float) anim.getAnimatedValue();
            prevView.setAlpha(1f - AppMotionSpecs.clamp01(transitionProgress / 0.7f));
            prevView.setTranslationX(-dir * slidePx * transitionProgress);
            nextView.setAlpha(AppMotionSpecs.clamp01(transitionProgress));
            nextView.setTranslationX(dir * slidePx * (1f - transitionProgress));
            requestLayout();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (switchAnimator == animation) {
                    switchAnimator = null;
                }
                if (cancelled[0]) {
                    return;
                }
                previousIndex = -1;
                transitionProgress = 1f;
                applyRestPositions();
                requestLayout();
                invalidate();
            }
        });
        switchAnimator = animator;
        animator.start();
    }

    void setActiveView(@NonNull View panel) {
        int index = indexOfChild(panel);
        if (index >= 0) {
            setActive(index);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (switchAnimator != null) {
            switchAnimator.cancel();
            switchAnimator = null;
        }
        previousIndex = -1;
        transitionProgress = 1f;
        applyRestPositions();
        super.onDetachedFromWindow();
    }

    private void applyRestPositions() {
        int width = getWidth();
        float offscreen = width > 0 ? -width * 2f : -10000f;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            boolean active = i == activeIndex;
            child.setTranslationX(active ? 0f : offscreen);
            child.setAlpha(1f);
            child.setImportantForAccessibility(active
                    ? IMPORTANT_FOR_ACCESSIBILITY_YES
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (previousIndex < 0) {
            applyRestPositions();
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int count = getChildCount();
        if (activeIndex < 0 || activeIndex >= count) {
            super.onMeasure(widthSpec, heightSpec);
            return;
        }
        View active = getChildAt(activeIndex);
        int width = MeasureSpec.getSize(widthSpec);
        int childWidthSpec = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                : MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        active.measure(childWidthSpec, childHeightSpec);
        int desiredHeight = active.getMeasuredHeight();
        if (previousIndex >= 0 && previousIndex < count && transitionProgress < 1f) {
            desiredHeight = AppMotionSpecs.lerpInt(startHeight, targetHeight, transitionProgress);
        }
        setMeasuredDimension(
                resolveSize(active.getMeasuredWidth(), widthSpec),
                resolveSize(desiredHeight, heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            child.layout(0, 0, child.getMeasuredWidth(), child.getMeasuredHeight());
        }
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        int count = getChildCount();
        if (activeIndex < 0 || activeIndex >= count) {
            super.dispatchDraw(canvas);
            return;
        }
        if (previousIndex >= 0 && previousIndex < count && transitionProgress < 1f) {
            drawChild(canvas, getChildAt(previousIndex), getDrawingTime());
        }
        drawChild(canvas, getChildAt(activeIndex), getDrawingTime());
    }
}
