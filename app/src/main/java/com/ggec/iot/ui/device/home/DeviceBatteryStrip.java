package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 精密一体式瓷白电量遥测条：将左耳 / 右耳 / 充电盒（或整机）收拢进单张紧凑瓷白胶囊卡，
 * 内部以 1px 暖石发丝线分隔，配备粗体数字与 3dp 精密微进度条，极大压缩垂直占用。
 */
final class DeviceBatteryStrip {

    private final Context context;
    private final DeviceTheme theme;
    private final LinearLayout strip;
    private final List<SlotHolder> holders = new ArrayList<>();
    private int lastSlotCount = -1;

    DeviceBatteryStrip(@NonNull Context context, @NonNull DeviceTheme theme) {
        this.context = context;
        this.theme = theme;
        this.strip = new LinearLayout(context);
        this.strip.setOrientation(LinearLayout.HORIZONTAL);
        this.strip.setGravity(Gravity.CENTER_VERTICAL);
        this.strip.setBackground(theme.roundedStroke(theme.card, 18f, theme.base.stroke, 1f));
        this.strip.setPadding(theme.dp(6f), theme.dp(12f), theme.dp(6f), theme.dp(12f));
    }

    @NonNull
    View view() {
        return strip;
    }

    void bind(@NonNull List<DeviceHomeUiState.BatterySlot> slots) {
        boolean animate = strip.isAttachedToWindow() && strip.isLaidOut();
        if (slots.size() == lastSlotCount && holders.size() == slots.size()) {
            for (int i = 0; i < slots.size(); i++) {
                holders.get(i).bind(slots.get(i), animate);
            }
            return;
        }
        lastSlotCount = slots.size();
        strip.removeAllViews();
        holders.clear();
        for (int i = 0; i < slots.size(); i++) {
            if (i > 0) {
                View divider = new View(context);
                divider.setBackgroundColor(theme.base.divider);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                        Math.max(1, theme.dp(0.75f)), theme.dp(32f));
                strip.addView(divider, divLp);
            }
            SlotHolder holder = createHolder();
            holder.bind(slots.get(i), false);
            holders.add(holder);
            strip.addView(holder.cell, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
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

        ImageView bolt = theme.icon(R.drawable.ic_ai_bolt, theme.brand);
        bolt.setVisibility(View.GONE);
        LinearLayout.LayoutParams boltLp = new LinearLayout.LayoutParams(theme.dp(11f), theme.dp(11f));
        boltLp.setMarginStart(theme.dp(3f));
        topRow.addView(bolt, boltLp);
        cell.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView value = theme.text(17f, theme.text1, DeviceTheme.Weight.BOLD);
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueLp.topMargin = theme.dp(3f);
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
            return theme.brand;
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
            bar.setProgress(level, tintFor(theme, level));
        }
    }

    private static final class MicroProgressBar extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF fillRect = new RectF();
        private int level = -1;

        MicroProgressBar(@NonNull Context context) {
            super(context);
        }

        void setTrackColor(@ColorInt int color) {
            trackPaint.setColor(color);
            invalidate();
        }

        void setProgress(int level, @ColorInt int fillColor) {
            this.level = level;
            fillPaint.setColor(fillColor);
            invalidate();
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
            if (level > 0) {
                float ratio = Math.min(1f, level / 100f);
                float fillW = Math.max(h, w * ratio);
                fillRect.set(0f, 0f, fillW, h);
                canvas.drawRoundRect(fillRect, r, r, fillPaint);
            }
        }
    }
}
