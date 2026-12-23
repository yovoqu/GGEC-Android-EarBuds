package com.ggec.iot.ui.device.settings;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.ggec.iot.ui.design.motion.StatusPulseAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.settings.section.AboutSettingsView;
import com.ggec.iot.ui.device.settings.section.AlignedSettingsView;
import com.ggec.iot.ui.device.settings.section.ControlSettingsView;
import com.ggec.iot.ui.device.settings.section.SettingsInteractionListener;
import com.ggec.iot.ui.device.settings.section.SettingsRowsView;
import com.ggec.iot.ui.device.settings.section.SettingsSectionView;
import com.yohu.youi.api.platform.YoSystemBar;

/**
 * 二级设置页视图骨架：页头、滚动容器、未连接空态与行渲染宿主。
 * 行由 {@link SettingsRowsView} 按能力描述渲染，本类不含任何具体控件排布。
 */
public final class DeviceSettingsScreen {

    public interface Listener extends SettingsInteractionListener {
        void onBack();
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;

    private final LinearLayout root;
    private final TextView title;
    private final LinearLayout reconnectingBanner;
    private final View reconnectingDot;
    private final NestedScrollView scroll;
    private final AppAmbientEmptyView empty;
    private final LinearLayout content;
    private final SettingsSectionView rows;

    public DeviceSettingsScreen(@NonNull AppCompatActivity activity,
                                @NonNull DeviceCapabilityGroup group,
                                @NonNull Listener listener) {
        this.activity = activity;
        this.theme = DeviceTheme.of(activity);

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.page);

        title = theme.text(DeviceTheme.TEXT_HEADLINE, theme.text1, DeviceTheme.Weight.MEDIUM);
        LinearLayout headerBlock = new LinearLayout(activity);
        headerBlock.setOrientation(LinearLayout.VERTICAL);
        headerBlock.setBackgroundColor(theme.page);
        headerBlock.addView(buildHeader(listener), matchWrap());
        View headerHairline = ScrollEdgeController.createHairline(theme.base);
        headerBlock.addView(headerHairline);
        root.addView(headerBlock, matchWrap());

        reconnectingBanner = new LinearLayout(activity);
        reconnectingBanner.setOrientation(LinearLayout.HORIZONTAL);
        reconnectingBanner.setGravity(Gravity.CENTER_VERTICAL);
        reconnectingBanner.setBackgroundColor(theme.brandSoft);
        reconnectingBanner.setPadding(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S));
        reconnectingDot = new View(activity);
        SurfaceEdgeAnimator.apply(reconnectingDot, SurfaceEdgeSpec.oval(theme.brand, 0, 0f, 0f), false);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                theme.dp(DeviceTheme.STATUS_DOT), theme.dp(DeviceTheme.STATUS_DOT));
        dotLp.setMarginEnd(theme.dp(DeviceTheme.SPACE_S));
        reconnectingBanner.addView(reconnectingDot, dotLp);
        TextView reconnectingLabel = theme.text(DeviceTheme.TEXT_CAPTION, theme.brand, DeviceTheme.Weight.MEDIUM);
        reconnectingLabel.setText(R.string.device_settings_reconnecting);
        reconnectingBanner.addView(reconnectingLabel, matchWrap());
        reconnectingBanner.setVisibility(View.GONE);
        root.addView(reconnectingBanner, matchWrap());

        FrameLayout host = new FrameLayout(activity);
        root.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVisibility(View.GONE);
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, theme.dp(DeviceTheme.SPACE_S), 0, theme.dp(DeviceTheme.SPACE_XL));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ScrollEdgeController.attach(scroll, headerBlock, headerHairline, 2f);

        empty = buildEmptyState(listener);
        empty.setVisibility(View.GONE);
        host.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = YoSystemBar.systemBarsAndCutout(insets);
            view.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);

        rows = buildSectionView(group, listener);
        content.addView(rows.view(), matchWrap());
    }

    private SettingsSectionView buildSectionView(@NonNull DeviceCapabilityGroup group,
                                                 @NonNull Listener listener) {
        if (group == DeviceCapabilityGroup.CONTROL) {
            return new ControlSettingsView(activity, theme, listener);
        }
        if (group == DeviceCapabilityGroup.ABOUT) {
            return new AboutSettingsView(activity, theme, listener);
        }
        if (group == DeviceCapabilityGroup.MUSIC
                || group == DeviceCapabilityGroup.WEAR
                || group == DeviceCapabilityGroup.FUNCTION) {
            return new AlignedSettingsView(activity, theme, listener, group);
        }
        return new SettingsRowsView(activity, theme, listener);
    }

    @NonNull
    public View view() {
        return root;
    }

    public void render(@NonNull DeviceSettingsUiState state) {
        title.setText(state.titleRes());
        boolean connected = state.connected();
        boolean reconnecting = connected && !state.interactive();
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        StatusPulseAnimator.setPulsing(reconnectingDot, reconnecting);
        HeightRevealAnimator.setExpanded(reconnectingBanner, reconnecting, animate);
        if (connected) {
            AppMotion.crossfadeSwitch(scroll, empty, animate);
            rows.render(state);
        } else {
            AppMotion.crossfadeSwitch(empty, scroll, animate);
            empty.playEntranceOnce();
        }
    }

    public void destroy() {
        StatusPulseAnimator.setPulsing(reconnectingDot, false);
        rows.destroy();
    }

    private AppAmbientEmptyView buildEmptyState(@NonNull Listener listener) {
        AppAmbientEmptyView view = new AppAmbientEmptyView(activity, theme.base);
        int padH = theme.dp(DeviceTheme.PAGE_INSET);
        view.setPadding(padH, 0, padH, theme.dp(DeviceTheme.SPACE_XL));
        view.setEmblem(R.drawable.ic_device_earbuds_placeholder, theme.brand, theme.brand);
        view.setTitle(R.string.device_empty_title);
        view.setAction(R.string.device_settings_back_to_reconnect, v -> listener.onBack());
        return view;
    }

    private View buildHeader(Listener listener) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(DeviceTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0, theme.dp(DeviceTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.device_back)
                .onClick(v -> listener.onBack());
        row.addView(back, back.createLinearLayoutParams());

        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(DeviceTheme.SPACE_M));
        row.addView(title, titleParams);
        return row;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
