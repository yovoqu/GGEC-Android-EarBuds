package com.ggec.iot.ui.ai.call.subtitle;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 字幕抽屉顶部专属实底手柄栏（支持轻触切换 + 垂直连续拖拽）：
 * <ul>
 *   <li>拥有高不透明度专属表面色与底部微弱发丝分隔线，作为列表之上的独立遮罩层，
 *       彻底杜绝字幕图文穿透或手柄栏发虚“透明”的问题；</li>
 *   <li>高辨识度中央药丸按钮 + 随展开进度连续 180° 旋转的清晰箭头；</li>
 *   <li>原生处理垂直拖拽手势（含 {@link VelocityTracker} 速度采集）与点击切换，不吞噬无障碍语义。</li>
 * </ul>
 */
public final class AiSubtitleHandleBar extends FrameLayout {

    public interface GestureListener {
        void onTapToggle();

        void onDragStart();

        void onDragDelta(float totalDyPx);

        void onDragEnd(float velocityYPxPerSec, boolean cancelled);
    }

    public static final float BAR_HEIGHT_DP = 36f;
    private static final float PILL_WIDTH_DP = 52f;
    private static final float PILL_HEIGHT_DP = 22f;
    private static final float ICON_SIZE_DP = 16f;

    private final FrameLayout pillButton;
    private final ImageView chevronIcon;
    private final View bottomDivider;
    private final GradientDrawable surfaceBg;
    private final GradientDrawable pillBg;
    private final float touchSlopPx;

    @Nullable
    private GestureListener gestureListener;
    private boolean dragging;
    private float downRawY;
    @Nullable
    private VelocityTracker velocityTracker;

    public AiSubtitleHandleBar(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.touchSlopPx = Math.max(theme.dpf(8f), ViewConfiguration.get(context).getScaledTouchSlop());

        setClickable(true);
        setFocusable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setContentDescription(context.getString(R.string.ai_call_subtitle_expand));

        // 独立高不透明度表层（顶部圆角与卡片无缝咬合），严禁全透明导致下方图文穿透
        int headerSurfaceColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.cardElevated, 0xF5)
                : ColorUtils.setAlphaComponent(AiTheme.MEDIA_WHITE, 0xFC);
        surfaceBg = new GradientDrawable();
        surfaceBg.setColor(headerSurfaceColor);
        setBackground(surfaceBg);

        // 中央高对比度胶囊按钮（明确视觉落点 + 波纹反馈）
        pillButton = new FrameLayout(context);
        int pillFill = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.text1, 0x1F)
                : ColorUtils.setAlphaComponent(theme.text1, 0x12);
        int pillStroke = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.text1, 0x26)
                : ColorUtils.setAlphaComponent(theme.text1, 0x18);
        pillBg = theme.roundedStroke(pillFill, 999f, pillStroke, 0.9f);
        GradientDrawable rippleMask = new GradientDrawable();
        rippleMask.setCornerRadius(theme.dp(999f));
        rippleMask.setColor(AiTheme.MEDIA_WHITE);
        pillButton.setBackground(new RippleDrawable(
                ColorStateList.valueOf(theme.brandSoft), pillBg, rippleMask));

        chevronIcon = new ImageView(context);
        chevronIcon.setImageResource(R.drawable.ic_ai_chevron_down);
        chevronIcon.setColorFilter(theme.text1);
        chevronIcon.setAlpha(0.88f);
        chevronIcon.setRotation(AiSubtitleLayoutMath.computeChevronRotation(0f));
        int iconPx = theme.dp(ICON_SIZE_DP);
        LayoutParams iconLp = new LayoutParams(iconPx, iconPx, Gravity.CENTER);
        pillButton.addView(chevronIcon, iconLp);

        LayoutParams pillLp = new LayoutParams(theme.dp(PILL_WIDTH_DP), theme.dp(PILL_HEIGHT_DP), Gravity.CENTER);
        addView(pillButton, pillLp);

        // 底部精致分隔发丝线，清晰界定顶栏与滚动字幕区
        bottomDivider = new View(context);
        int dividerColor = theme.isDark()
                ? ColorUtils.setAlphaComponent(theme.text1, 0x24)
                : theme.divider;
        bottomDivider.setBackgroundColor(dividerColor);
        bottomDivider.setAlpha(0.25f);
        LayoutParams divLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f)), Gravity.BOTTOM);
        addView(bottomDivider, divLp);

        installTouchHandling();
    }

    public void setGestureListener(@Nullable GestureListener listener) {
        this.gestureListener = listener;
    }

    /** 同步抽屉帧状态：更新顶部圆角、箭头旋转、分隔线浓度及无障碍说明。 */
    public void applyFrame(
            float expandProgress,
            float cornerRadiusPx,
            float chevronRotationDeg,
            float dividerAlpha) {
        surfaceBg.setCornerRadii(new float[]{
                cornerRadiusPx, cornerRadiusPx,
                cornerRadiusPx, cornerRadiusPx,
                0f, 0f,
                0f, 0f
        });
        chevronIcon.setRotation(chevronRotationDeg);
        bottomDivider.setAlpha(Math.max(0f, Math.min(1f, dividerAlpha)));
        setContentDescription(getContext().getString(
                expandProgress >= 0.5f
                        ? R.string.ai_call_subtitle_collapse
                        : R.string.ai_call_subtitle_expand));
    }

    @Override
    protected void onDetachedFromWindow() {
        recycleVelocityTracker();
        super.onDetachedFromWindow();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void installTouchHandling() {
        setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    downRawY = event.getRawY();
                    dragging = false;
                    recycleVelocityTracker();
                    velocityTracker = VelocityTracker.obtain();
                    velocityTracker.addMovement(event);
                    pillButton.animate().cancel();
                    pillButton.animate()
                            .scaleX(AppTokens.PRESS_SCALE_PILL)
                            .scaleY(AppTokens.PRESS_SCALE_PILL)
                            .setDuration(AppTokens.DURATION_XS)
                            .start();
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (velocityTracker != null) {
                        velocityTracker.addMovement(event);
                    }
                    float dy = event.getRawY() - downRawY;
                    if (!dragging && Math.abs(dy) > touchSlopPx) {
                        dragging = true;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        pillButton.animate().cancel();
                        pillButton.animate().scaleX(1.04f).scaleY(1.04f)
                                .setDuration(AppTokens.DURATION_XS).start();
                        if (gestureListener != null) {
                            gestureListener.onDragStart();
                        }
                    }
                    if (dragging && gestureListener != null) {
                        gestureListener.onDragDelta(dy);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    float vy = 0f;
                    if (velocityTracker != null) {
                        velocityTracker.addMovement(event);
                        velocityTracker.computeCurrentVelocity(1000);
                        vy = velocityTracker.getYVelocity();
                        recycleVelocityTracker();
                    }
                    restorePillScale();
                    if (dragging) {
                        dragging = false;
                        if (gestureListener != null) {
                            gestureListener.onDragEnd(vy, false);
                        }
                    } else {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (gestureListener != null) {
                            gestureListener.onTapToggle();
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker();
                    restorePillScale();
                    if (dragging) {
                        dragging = false;
                        if (gestureListener != null) {
                            gestureListener.onDragEnd(0f, true);
                        }
                    }
                    return true;
                }
                default -> {
                    return false;
                }
            }
        });
    }

    private void restorePillScale() {
        pillButton.animate().cancel();
        pillButton.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(AppTokens.DURATION_FAST)
                .start();
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }
}
