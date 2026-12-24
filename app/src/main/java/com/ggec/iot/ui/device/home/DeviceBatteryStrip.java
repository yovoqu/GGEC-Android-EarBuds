package com.ggec.iot.ui.device.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.transition.ChangeBounds;
import android.transition.Fade;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 自适应展开式瓷白电量遥测条：
 * <ul>
 *   <li><b>未连接 / 无电量数据</b>：居中收敛为紧凑胶囊（仅占一小块宽度），不铺满整行空框；</li>
 *   <li><b>连接并收到真实电量</b>：以 {@link ChangeBounds} + {@link Fade} 平滑展开至对应槽位宽度
 *       （单槽吊坠自适应居中展宽，三槽耳机撑满全宽），并驱动绿色电量条从 0 平滑填充至目标电量；</li>
 *   <li>正常电量保持绿色（{@code theme.confirm}），低电量（≤20%）为警示红（{@code theme.alert}），
 *       全量数值启用 {@code tnum} 等宽数字。</li>
 * </ul>
 */
final class DeviceBatteryStrip {

    private final Context context;
    private final DeviceTheme theme;
    private final FrameLayout container;
    private final LinearLayout strip;
    private final List<SlotHolder> holders = new ArrayList<>();

    private boolean lastCompact = true;
    private int lastSlotCount = -1;
    private boolean initialized;

    DeviceBatteryStrip(@NonNull Context context, @NonNull DeviceTheme theme) {
        this.context = context;
        this.theme = theme;

        this.container = new FrameLayout(context);
        this.container.setClipChildren(false);
        this.container.setClipToPadding(false);

        this.strip = new LinearLayout(context);
        this.strip.setOrientation(LinearLayout.HORIZONTAL);
        this.strip.setGravity(Gravity.CENTER_VERTICAL);
        this.strip.setBackground(theme.base.dark
                ? theme.roundedStroke(theme.card, 16f, theme.base.stroke, 0.75f)
                : theme.rounded(theme.card, 16f));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL);
        this.container.addView(this.strip, lp);
    }

    @NonNull
    View view() {
        return container;
    }

    void bind(@NonNull List<DeviceHomeUiState.BatterySlot> slots) {
        boolean hasKnownData = hasKnownBattery(slots);
        boolean compact = !hasKnownData || slots.isEmpty();
        boolean animate = container.isAttachedToWindow() && container.isLaidOut();

        // 同处于展开态且槽位数未变：原地平滑更新数值与绿色进度条，零重建
        if (initialized && !compact && !lastCompact
                && slots.size() == lastSlotCount && holders.size() == slots.size()) {
            for (int i = 0; i < slots.size(); i++) {
                holders.get(i).bind(slots.get(i), animate);
            }
            return;
        }
        // 同处于紧凑未连接态：零重复操作
        if (initialized && compact && lastCompact) {
            return;
        }

        if (initialized && animate) {
            TransitionSet transition = new TransitionSet()
                    .setOrdering(TransitionSet.ORDERING_TOGETHER)
                    .addTransition(new ChangeBounds())
                    .addTransition(new Fade(Fade.IN).setStartDelay(60L))
                    .setDuration(320L)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
            TransitionManager.beginDelayedTransition(container, transition);
        }

        initialized = true;
        lastCompact = compact;
        lastSlotCount = compact ? 0 : slots.size();
        strip.removeAllViews();
        holders.clear();

        if (compact) {
            applyCompactLayout();
            return;
        }

        applyExpandedLayout(slots, animate);
    }

    private void applyCompactLayout() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL);
        strip.setLayoutParams(lp);
        strip.setPadding(theme.dp(16f), theme.dp(8f), theme.dp(16f), theme.dp(8f));

        View dot = new View(context);
        dot.setBackground(theme.circle(theme.hint));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(theme.dp(6f), theme.dp(6f));
        dotLp.setMarginEnd(theme.dp(8f));
        strip.addView(dot, dotLp);

        TextView text = theme.text(AppTokens.TEXT_CAPTION, theme.text3, DeviceTheme.Weight.MEDIUM);
        text.setFontFeatureSettings("tnum");
        text.setText(R.string.device_battery_unknown_pill);
        strip.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void applyExpandedLayout(@NonNull List<DeviceHomeUiState.BatterySlot> slots, boolean animate) {
        int targetWidth = slots.size() == 1
                ? theme.dp(188f)
                : ViewGroup.LayoutParams.MATCH_PARENT;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        strip.setLayoutParams(lp);
        strip.setPadding(theme.dp(8f), theme.dp(12f), theme.dp(8f), theme.dp(12f));

        for (int i = 0; i < slots.size(); i++) {
            if (i > 0) {
                View divider = new View(context);
                divider.setBackgroundColor(theme.base.divider);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                        Math.max(1, theme.dp(0.75f)), theme.dp(32f));
                strip.addView(divider, divLp);
            }
            SlotHolder holder = createHolder();
            holder.bind(slots.get(i), animate);
            holders.add(holder);
            strip.addView(holder.cell, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    private static boolean hasKnownBattery(@NonNull List<DeviceHomeUiState.BatterySlot> slots) {
        for (DeviceHomeUiState.BatterySlot slot : slots) {
            if (slot.level() >= 0) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private SlotHolder createHolder() {
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        int padH = theme.dp(12f);
        cell.setPadding(padH, 0, padH, 0);

        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER);

        TextView label = theme.text(AppTokens.TEXT_MICRO, theme.text3, DeviceTheme.Weight.MEDIUM);
        topRow.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView bolt = theme.icon(R.drawable.ic_ai_bolt, theme.confirm);
        bolt.setVisibility(View.GONE);
        LinearLayout.LayoutParams boltLp = new LinearLayout.LayoutParams(theme.dp(11f), theme.dp(11f));
        boltLp.setMarginStart(theme.dp(3f));
        topRow.addView(bolt, boltLp);
        cell.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView value = theme.text(17f, theme.text1, DeviceTheme.Weight.BOLD);
        value.setFontFeatureSettings("tnum");
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueLp.topMargin = theme.dp(4f);
        cell.addView(value, valueLp);

        MicroProgressBar bar = new MicroProgressBar(context);
        bar.setTrackColor(theme.base.surfaceTile);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(3.5f));
        barLp.topMargin = theme.dp(7f);
        cell.addView(bar, barLp);

        return new SlotHolder(cell, label, value, bolt, bar);
    }

    @ColorInt
    private static int tintFor(@NonNull DeviceTheme theme, int level) {
        if (level < 0) {
            return theme.hint;
        }
        if (level <= 20) {
            return theme.alert;
        }
        return theme.confirm;
    }

    private final class SlotHolder {
        private final LinearLayout cell;
        private final TextView label;
        private final TextView value;
        private final ImageView bolt;
        private final MicroProgressBar bar;
        @StringRes
        private int lastLabelRes;

        private SlotHolder(@NonNull LinearLayout cell,
                           @NonNull TextView label,
                           @NonNull TextView value,
                           @NonNull ImageView bolt,
                           @NonNull MicroProgressBar bar) {
            this.cell = cell;
            this.label = label;
            this.value = value;
            this.bolt = bolt;
            this.bar = bar;
        }

        private void bind(@NonNull DeviceHomeUiState.BatterySlot slot, boolean animate) {
            if (slot.labelRes() != lastLabelRes) {
                lastLabelRes = slot.labelRes();
                label.setText(slot.labelRes());
            }
            int level = slot.level();
            String nextText = DeviceFormats.battery(level);
            if (!nextText.contentEquals(value.getText())) {
                value.setText(nextText);
            }
            AppMotion.animateTextColor(value, level < 0 ? theme.text3 : theme.text1,
                    animate ? AppTokens.DURATION_EDGE : 0L);
            AppMotion.setVisibilityScaleFade(bolt, slot.charging(), animate);
            bar.setProgress(level, tintFor(theme, level), animate);
        }
    }

    /** 3.5dp 圆角绿色微进度条：数据到达时平滑插值填充，离屏自动取消。 */
    private static final class MicroProgressBar extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF fillRect = new RectF();
        private float animatedRatio;
        private float targetRatio;
        @Nullable
        private ValueAnimator animator;

        MicroProgressBar(@NonNull Context context) {
            super(context);
        }

        void setTrackColor(@ColorInt int color) {
            trackPaint.setColor(color);
            invalidate();
        }

        void setProgress(int level, @ColorInt int fillColor, boolean animate) {
            fillPaint.setColor(fillColor);
            float nextRatio = level <= 0 ? 0f : Math.min(1f, level / 100f);
            if (Math.abs(nextRatio - targetRatio) < 0.002f) {
                invalidate();
                return;
            }
            targetRatio = nextRatio;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
                animatedRatio = nextRatio;
                invalidate();
                return;
            }
            ValueAnimator created = ValueAnimator.ofFloat(animatedRatio, nextRatio);
            created.setDuration(360L);
            created.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
            created.addUpdateListener(anim -> {
                animatedRatio = (float) anim.getAnimatedValue();
                invalidate();
            });
            animator = created;
            created.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) {
                return;
            }
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, trackPaint);
            if (animatedRatio > 0.001f) {
                float fillW = Math.max(h, w * animatedRatio);
                fillRect.set(0f, 0f, fillW, h);
                canvas.drawRoundRect(fillRect, r, r, fillPaint);
            }
        }
    }
}
