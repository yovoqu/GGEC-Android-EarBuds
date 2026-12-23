package com.ggec.iot.ui.device.home;

import android.graphics.PorterDuff;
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
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.DesignPrimitives;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.yohu.youi.api.containers.YoSheet;

import java.util.List;

/**
 * 设备切换底部面板（{@link YoSheet}）：替代旧版贴浮在主图上的狭小 {@code YoMenu} 弹窗。
 *
 * <p>采用全宽圆角卡片列表展示全部台账设备（名称 + MAC·型号 + 清晰状态胶囊 + 离线遗忘按钮），
 * 底部固定哑光墨黑「添加新设备」主行动钮，选中设备后立即收起并由首页状态机平滑切入连接态。</p>
 */
final class DeviceSwitcherSheet {

    interface Listener {
        void onSelectDevice(@NonNull String key);

        void onDeleteDevice(@NonNull String key);

        void onAddNewDevice();
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final Listener listener;
    @Nullable
    private YoSheet sheet;

    private DeviceSwitcherSheet(@NonNull AppCompatActivity activity,
                                @NonNull DeviceTheme theme,
                                @NonNull Listener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;
    }

    @NonNull
    static DeviceSwitcherSheet show(@NonNull AppCompatActivity activity,
                                    @NonNull DeviceTheme theme,
                                    @NonNull List<DeviceHomeUiState.Choice> choices,
                                    @NonNull Listener listener) {
        DeviceSwitcherSheet instance = new DeviceSwitcherSheet(activity, theme, listener);
        instance.present(choices);
        return instance;
    }

    void dismiss() {
        if (sheet != null) {
            sheet.dismiss();
            sheet = null;
        }
    }

    private void present(@NonNull List<DeviceHomeUiState.Choice> choices) {
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int padH = theme.dp(20f);
        container.setPadding(padH, theme.dp(8f), padH, theme.dp(20f));

        // 标题行
        TextView title = theme.text(DeviceTheme.TEXT_HEADLINE, theme.text1, DeviceTheme.Weight.BOLD);
        title.setText(R.string.device_switcher_title);
        container.addView(title, DeviceLayouts.matchWrap());

        TextView subtitle = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        subtitle.setText(R.string.device_switcher_subtitle);
        LinearLayout.LayoutParams subLp = DeviceLayouts.matchWrap();
        subLp.topMargin = theme.dp(4f);
        container.addView(subtitle, subLp);

        // 可滚动设备列表
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, theme.dp(16f), 0, theme.dp(8f));
        for (int i = 0; i < choices.size(); i++) {
            DeviceHomeUiState.Choice choice = choices.get(i);
            View row = buildChoiceRow(choice);
            LinearLayout.LayoutParams rowLp = DeviceLayouts.matchWrap();
            if (i > 0) {
                rowLp.topMargin = theme.dp(10f);
            }
            list.addView(row, rowLp);
        }
        scroll.addView(list, DeviceLayouts.matchWrap());
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        container.addView(scroll, scrollLp);

        // 底部 Apple Blue 主行动按钮
        TextView addBtn = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.onBrand, DeviceTheme.Weight.MEDIUM);
        addBtn.setText(R.string.device_switcher_add_new);
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setMinimumHeight(theme.dp(48f));
        GradientDrawable btnBg = theme.rounded(theme.brand, AppTokens.RADIUS_PILL);
        addBtn.setBackground(theme.base.pressable(btnBg, AppTokens.RADIUS_PILL));
        addBtn.setClickable(true);
        addBtn.setFocusable(true);
        AppMotion.attachPressFeedback(addBtn, AppTokens.PRESS_SCALE_PILL);
        addBtn.setOnClickListener(v -> {
            dismiss();
            listener.onAddNewDevice();
        });
        LinearLayout.LayoutParams addLp = DeviceLayouts.matchWrap();
        addLp.topMargin = theme.dp(12f);
        container.addView(addBtn, addLp);

        sheet = YoSheet.create(activity)
                .setContent(container)
                .setHeight(YoSheet.Height.medium())
                .setScrollSizeMode(YoSheet.ScrollSizeMode.FOLLOW_DETENT)
                .setCloseActionVisible(true)
                .setDismissOnBack(true)
                .setDismissOnDrag(true)
                .setDismissOnOutsideTap(true)
                .setListener(new YoSheet.Listener() {
                    @Override
                    public void onDismissed(@NonNull YoSheet.DismissReason reason) {
                        sheet = null;
                    }
                })
                .build();
        sheet.show();
    }

    @NonNull
    private View buildChoiceRow(@NonNull DeviceHomeUiState.Choice choice) {
        boolean connected = choice.connected();
        boolean connecting = choice.connecting();

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(14f), theme.dp(14f), theme.dp(14f), theme.dp(14f));
        int bgColor = connected
                ? ColorUtils.setAlphaComponent(theme.confirm, theme.base.dark ? 0x1E : 0x10)
                : theme.base.surfaceTile;
        int strokeColor = connected
                ? ColorUtils.setAlphaComponent(theme.confirm, 0x55)
                : (connecting ? ColorUtils.setAlphaComponent(theme.brand, 0x55)
                : ColorUtils.setAlphaComponent(theme.text1, theme.base.dark ? 0x18 : 0x0A));
        GradientDrawable bg = theme.roundedStroke(bgColor, 16f, strokeColor, 1f);
        row.setBackground(theme.base.pressable(bg, 16f));
        row.setClickable(true);
        row.setFocusable(true);
        AppMotion.attachPressFeedback(row, AppTokens.PRESS_SCALE_CARD);
        row.setOnClickListener(v -> {
            dismiss();
            listener.onSelectDevice(choice.key());
        });

        // 左侧设备图标容器
        FrameLayout iconBox = new FrameLayout(activity);
        int iconBoxPx = theme.dp(42f);
        iconBox.setBackground(theme.circle(theme.card));
        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.ic_device_earbuds_placeholder);
        icon.setColorFilter(connected ? theme.text1 : theme.text3, PorterDuff.Mode.SRC_IN);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconBox.addView(icon, new FrameLayout.LayoutParams(
                theme.dp(22f), theme.dp(22f), Gravity.CENTER));
        row.addView(iconBox, new LinearLayout.LayoutParams(iconBoxPx, iconBoxPx));

        // 中间名称 + 副标题
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = theme.text(DeviceTheme.TEXT_TITLE, theme.text1, DeviceTheme.Weight.MEDIUM);
        name.setText(choice.name());
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name, DeviceLayouts.matchWrap());

        TextView meta = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        meta.setText(choice.address() + DeviceFormats.META_SEPARATOR + choice.modelName());
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams metaLp = DeviceLayouts.matchWrap();
        metaLp.topMargin = theme.dp(2f);
        info.addView(meta, metaLp);

        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.setMarginStart(theme.dp(12f));
        infoLp.setMarginEnd(theme.dp(8f));
        row.addView(info, infoLp);

        // 右侧状态胶囊或删除按钮
        if (connected || connecting) {
            TextView badge = theme.text(AppTokens.TEXT_MICRO,
                    connected ? theme.confirm : theme.brand, DeviceTheme.Weight.MEDIUM);
            badge.setText(connected ? R.string.device_state_ready : R.string.device_connect_in_progress);
            badge.setPadding(theme.dp(10f), theme.dp(4f), theme.dp(10f), theme.dp(4f));
            badge.setBackground(theme.rounded(
                    ColorUtils.setAlphaComponent(connected ? theme.confirm : theme.brand,
                            theme.base.dark ? 0x26 : 0x16),
                    AppTokens.RADIUS_PILL));
            row.addView(badge, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            FrameLayout delBtn = new FrameLayout(activity);
            int delSize = theme.dp(34f);
            delBtn.setBackground(theme.base.pressable(theme.circle(theme.card), 17f));
            delBtn.setClickable(true);
            delBtn.setFocusable(true);
            ImageView delIcon = theme.icon(R.drawable.ic_ai_delete, theme.text3);
            delBtn.addView(delIcon, new FrameLayout.LayoutParams(
                    theme.dp(16f), theme.dp(16f), Gravity.CENTER));
            delBtn.setOnClickListener(v -> {
                dismiss();
                listener.onDeleteDevice(choice.key());
            });
            row.addView(delBtn, new LinearLayout.LayoutParams(delSize, delSize));
        }
        return row;
    }
}
