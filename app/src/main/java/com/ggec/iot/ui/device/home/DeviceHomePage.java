package com.ggec.iot.ui.device.home;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.yohu.youi.api.navigation.YoMenu;
import com.yohu.youi.api.platform.YoSystemBar;

import java.util.List;

/**
 * 设备首页页面：只做装配。标题栏（{@link DeviceTitleView}）→ 概览（{@link DeviceHeroSectionView}）
 * → 双连接中心（{@link DeviceHomeDualConnectionView}）→ 分区版块（{@link DeviceHomeSectionsView}），或空态。
 * 分组策略在 {@link DeviceHomeUiMapper}。
 */
public final class DeviceHomePage {

    public interface Listener {
        void onOpenScan();

        void onSelectDevice(@NonNull String key);

        void onDeleteDevice(@NonNull String key);

        void onOpenEntry(@NonNull DeviceCapabilityGroup group);

        void onOpenPage(@NonNull String pageId);

        void onQuickToggle(@NonNull String capabilityId, boolean enabled);

        void onCheckAppUpdate();

        default void onRefreshPairedDevices() {
        }

        default void onConnectPairedDevice(@NonNull String address) {
        }

        default void onDisconnectPairedDevice(@NonNull String address) {
        }

        default void onSetPriorityPairedDevice(@NonNull String address) {
        }

        default void onForgetPairedDevice(@NonNull String address) {
        }
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final YoComponents components = new YoComponents();
    private final Listener listener;

    private final LinearLayout root;
    private final DeviceTitleView titleView;
    private AppHeaderButton addButton;
    private final NestedScrollView scroll;
    private final LinearLayout contentColumn;
    private final DeviceHeroSectionView heroSection;
    private final DeviceHomeDualConnectionView dualConnectionView;
    private final DeviceHomeSectionsView sections;
    private final View contentFooter;
    private final LinearLayout emptyBox;
    private final AppAmbientEmptyView emptyAmbient;

    private List<DeviceHomeUiState.Choice> choices = List.of();
    private int bottomInset;
    private int lastSystemBottom;

    public DeviceHomePage(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        this.activity = activity;
        this.theme = DeviceTheme.of(activity);
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.page);

        titleView = new DeviceTitleView(activity, theme, this::showDeviceMenu);
        LinearLayout header = buildHeader();
        View headerHairline = ScrollEdgeController.createHairline(theme.base);
        header.addView(headerHairline);
        root.addView(header, DeviceLayouts.matchWrap());

        FrameLayout host = new FrameLayout(activity);
        root.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        contentColumn = new LinearLayout(activity);
        contentColumn.setOrientation(LinearLayout.VERTICAL);
        contentColumn.setClipChildren(false);
        contentColumn.setClipToPadding(false);
        scroll.addView(contentColumn, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ScrollEdgeController.attach(scroll, header, headerHairline, 2f);

        heroSection = new DeviceHeroSectionView(activity, theme);
        dualConnectionView = new DeviceHomeDualConnectionView(activity, theme, listener);
        sections = new DeviceHomeSectionsView(activity, theme, listener);
        contentFooter = DeviceHomeFooterView.create(activity, theme, components,
                listener::onCheckAppUpdate);

        contentColumn.addView(heroSection.view(),
                DeviceLayouts.pageInset(theme, DeviceTheme.SPACE_S, 0f));
        contentColumn.addView(dualConnectionView.view(),
                DeviceLayouts.verticalOnly(theme, DeviceTheme.SPACE_XL, 0f));
        contentColumn.addView(sections.view(),
                DeviceLayouts.verticalOnly(theme, 0f, DeviceTheme.SPACE_L));
        contentColumn.addView(contentFooter, DeviceLayouts.matchWrap());

        emptyBox = new LinearLayout(activity);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyBox.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0,
                theme.dp(DeviceTheme.PAGE_INSET), 0);
        emptyBox.addView(new Space(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.85f));
        emptyAmbient = new AppAmbientEmptyView(activity, theme.base);
        emptyAmbient.setEmblem(R.drawable.ic_device_earbuds_placeholder, theme.brand, theme.brand);
        emptyAmbient.setAction(R.string.device_add, v -> listener.onOpenScan());
        emptyBox.addView(emptyAmbient, DeviceLayouts.matchWrap());
        emptyBox.addView(new Space(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        emptyBox.addView(DeviceHomeFooterView.create(activity, theme, components,
                listener::onCheckAppUpdate), DeviceLayouts.matchWrap());
        emptyBox.setVisibility(View.GONE);
        host.addView(emptyBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = YoSystemBar.systemBarsAndCutout(insets);
            view.setPadding(0, bars.top, 0, 0);
            applyScrollBottom(bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    @NonNull
    public View view() {
        return root;
    }

    public void setBottomInset(int px) {
        bottomInset = px;
        applyScrollBottom(lastSystemBottom);
    }

    public void render(@NonNull DeviceHomeUiState state) {
        choices = state.devices();
        titleView.render(state);

        boolean hasContent = !state.title().isEmpty();
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        AppMotion.setVisibilityScaleFade(addButton, hasContent, animate);

        if (!hasContent) {
            AppMotion.crossfadeSwitch(emptyBox, scroll, animate);
            emptyAmbient.setTitle(state.emptyTitleRes());
            emptyAmbient.playEntranceOnce();
            dualConnectionView.dismissMenus();
            if (!animate) {
                dualConnectionView.dispose();
                sections.dispose();
            }
            return;
        }
        AppMotion.crossfadeSwitch(scroll, emptyBox, animate);
        rebuild(state);
    }

    public void destroy() {
        dualConnectionView.dispose();
        sections.dispose();
        components.close();
    }

    private void showDeviceMenu() {
        if (choices.isEmpty()) {
            return;
        }
        YoMenu.Builder builder = YoMenu.create(activity).setAnchorView(titleView.anchor());
        for (int index = 0; index < choices.size(); index++) {
            DeviceHomeUiState.Choice choice = choices.get(index);
            YoMenu.Item item = YoMenu.Item.of(index, choice.name())
                    .subtitle(choice.address() + DeviceFormats.META_SEPARATOR + choice.modelName());
            if (choice.connected()) {
                item.endIcon(R.drawable.ic_device_status_connected).endIconTinted(false);
            } else {
                String key = choice.key();
                item.endIcon(R.drawable.ic_ai_delete)
                        .onEndIconClick(() -> listener.onDeleteDevice(key));
            }
            builder.addItem(item);
        }
        builder.setOnItemClickListener(id -> {
                    if (id >= 0 && id < choices.size()) {
                        listener.onSelectDevice(choices.get(id).key());
                    }
                })
                .show();
    }

    private void rebuild(@NonNull DeviceHomeUiState state) {
        boolean animate = contentColumn.isAttachedToWindow() && contentColumn.isLaidOut();
        heroSection.bind(state);

        boolean dualPresent = state.dualConnection().isPresent();
        dualConnectionView.render(state.dualConnection());
        HeightRevealAnimator.setExpanded(dualConnectionView.view(), dualPresent, animate);

        sections.render(state.sections());
    }

    private void applyScrollBottom(int systemBottom) {
        lastSystemBottom = systemBottom;
        int bottom = Math.max(systemBottom, bottomInset) + theme.dp(DeviceTheme.SPACE_XL);
        scroll.setPadding(0, 0, 0, bottom);
        emptyBox.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0,
                theme.dp(DeviceTheme.PAGE_INSET), bottom);
    }

    private LinearLayout buildHeader() {
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(theme.page);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(DeviceTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_XS),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S));

        row.addView(titleView.view(), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        addButton = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_plus)
                .contentDesc(R.string.device_add)
                .onClick(v -> listener.onOpenScan());
        LinearLayout.LayoutParams addParams = addButton.createLinearLayoutParams();
        addParams.setMarginStart(theme.dp(DeviceTheme.SPACE_XS));
        row.addView(addButton, addParams);

        header.addView(row, DeviceLayouts.matchWrap());
        return header;
    }
}
