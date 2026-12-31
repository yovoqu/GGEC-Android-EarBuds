package com.ggec.iot.ui.device.home;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;

/**
 * 极简单一设备入口标题胶囊：左侧设备名 + 轻下拉箭头。
 *
 * <p>消除旧版「标题下拉 + 右上角 + 号 + 离线扫描按钮」多重入口冗余：所有设备切换、回连、管理与添加
 * 统一从本胶囊进入 {@link DeviceSwitcherSheet}；MAC/型号等低频参数归入面板与「关于设备」，保持主舞台纯净。</p>
 */
public final class DeviceTitleView {

    public interface Listener {
        void onOpenMenu();
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final LinearLayout pill;
    private final TextView titleView;
    private final ImageView chevron;

    private boolean menuAvailable;

    public DeviceTitleView(@NonNull AppCompatActivity activity, @NonNull DeviceTheme theme,
                           @NonNull Listener listener) {
        this.activity = activity;
        this.theme = theme;

        pill = new LinearLayout(activity);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(theme.dp(14f), theme.dp(8f), theme.dp(12f), theme.dp(8f));
        pill.setBackground(theme.base.pressable(
                theme.roundedStroke(theme.card, AppTokens.RADIUS_PILL, theme.base.stroke, 1f),
                AppTokens.RADIUS_PILL));
        pill.setOnClickListener(v -> {
            if (menuAvailable) {
                listener.onOpenMenu();
            }
        });
        AppMotion.attachPressFeedback(pill, AppTokens.PRESS_SCALE_PILL);

        titleView = theme.text(DeviceTheme.TEXT_TITLE, theme.text1, DeviceTheme.Weight.BOLD);
        titleView.setText(R.string.tab_device);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        pill.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        chevron = theme.icon(R.drawable.ic_ai_chevron_down, theme.text2);
        chevron.setVisibility(View.GONE);
        LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(
                theme.dp(14f), theme.dp(14f));
        chevronLp.setMarginStart(theme.dp(6f));
        pill.addView(chevron, chevronLp);
    }

    @NonNull
    public View view() {
        return pill;
    }

    @NonNull
    public View anchor() {
        return pill;
    }

    public void render(@NonNull DeviceHomeUiState state) {
        int maxWidth = availableTextWidth();
        titleView.setMaxWidth(maxWidth);
        String nextTitle = state.phase().isEmpty()
                ? activity.getString(R.string.tab_device)
                : DeviceFormats.textOrUnknown(state.title());
        boolean nextMenuAvailable = !state.devices().isEmpty();
        boolean animate = pill.isAttachedToWindow() && pill.isLaidOut();

        if (!nextTitle.contentEquals(titleView.getText())) {
            titleView.setText(nextTitle);
        }
        menuAvailable = nextMenuAvailable;
        AppMotion.setVisibilityScaleFade(chevron, menuAvailable, animate);
        pill.setClickable(menuAvailable);
        pill.setEnabled(menuAvailable);
    }

    private int availableTextWidth() {
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        return Math.max(theme.dp(140f), screen - theme.dp(180f));
    }
}
