package com.ggec.iot.ui.device.home;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.DesignPrimitives;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.ggec.iot.ui.design.motion.StatusPulseAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceFailureText;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.yohu.youi.api.platform.YoSystemBar;

import java.util.List;

/**
 * 设备首页（从零重构：单一入口 + 无边框硬件舞台 + 确定性单槽 {@link BodySlot} 状态机）。
 *
 * <p>消除全部双重入口：</p>
 * <ul>
 *   <li>顶部栏仅保留左侧唯一设备切换胶囊（{@link DeviceTitleView} → {@link DeviceSwitcherSheet}，
 *       切换/回连/删除/添加新设备全部归口于此）与右侧实时状态胶囊，删除右上角冗余 {@code +} 钮；</li>
 *   <li>离线/失败面板仅保留唯一主行动按钮（「一键回连」/「重试连接」），不放重复扫描入口；</li>
 *   <li>单槽互斥容器彻底杜绝心跳刷新时版块塌缩消失。</li>
 * </ul>
 */
public final class DeviceHomePage {

    private enum BodySlot {
        NONE,
        OFFLINE,
        CONNECTING,
        ONLINE
    }

    public interface Listener {
        void onOpenScan();

        void onSelectDevice(@NonNull String key);

        void onDeleteDevice(@NonNull String key);

        void onOpenEntry(@NonNull DeviceCapabilityGroup group);

        void onOpenPage(@NonNull String pageId);

        void onQuickToggle(@NonNull String capabilityId, boolean enabled);

        void onCheckAppUpdate();

        default void onCancelConnect() {
        }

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
    private final LinearLayout headerStatusPill;
    private final View headerStatusDot;
    private final TextView headerStatusLabel;

    private final NestedScrollView scroll;
    private final DeviceHeroSectionView heroSection;

    private final FrameLayout bodyHost;
    private final LinearLayout offlinePanel;
    private final TextView offlineMessageView;
    private final TextView offlinePrimaryBtn;

    private final LinearLayout connectingPanel;
    private final DeviceHomeSkeletonView skeletonView;

    private final LinearLayout onlinePanel;
    private final DeviceHomeDualConnectionView dualConnectionView;
    private final DeviceHomeSectionsView sections;

    private final LinearLayout emptyBox;
    private final AppAmbientEmptyView emptyAmbient;

    private List<DeviceHomeUiState.Choice> choices = List.of();
    @NonNull
    private String currentTargetKey = "";
    @NonNull
    private BodySlot currentSlot = BodySlot.NONE;
    @Nullable
    private DeviceHomePhase lastPhase;
    private int lastStatusTextRes;
    @Nullable
    private DeviceSwitcherSheet activeSheet;
    private int bottomInset;
    private int lastSystemBottom;

    public DeviceHomePage(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        this.activity = activity;
        this.theme = DeviceTheme.of(activity);
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.page);

        titleView = new DeviceTitleView(activity, theme, this::showDeviceSwitcher);
        headerStatusPill = new LinearLayout(activity);
        headerStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        headerStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        headerStatusPill.setPadding(theme.dp(10f), theme.dp(6f), theme.dp(12f), theme.dp(6f));
        headerStatusDot = new View(activity);
        headerStatusPill.addView(headerStatusDot, new LinearLayout.LayoutParams(
                theme.dp(7f), theme.dp(7f)));
        headerStatusLabel = theme.text(AppTokens.TEXT_CAPTION, theme.text2, DeviceTheme.Weight.MEDIUM);
        LinearLayout.LayoutParams statusLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLabelLp.setMarginStart(theme.dp(6f));
        headerStatusPill.addView(headerStatusLabel, statusLabelLp);
        SurfaceEdgeAnimator.apply(headerStatusPill, statusPillSpec(false, false, false), false);
        SurfaceEdgeAnimator.apply(headerStatusDot, SurfaceEdgeSpec.oval(theme.hint, 0, 0f, 0f), false);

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
        LinearLayout contentColumn = new LinearLayout(activity);
        contentColumn.setOrientation(LinearLayout.VERTICAL);
        contentColumn.setClipChildren(false);
        contentColumn.setClipToPadding(false);
        scroll.addView(contentColumn, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ScrollEdgeController.attach(scroll, header, headerHairline, 2f);

        // 1. 无边框硬件舞台 + 一体式遥测电量条
        heroSection = new DeviceHeroSectionView(activity, theme);
        contentColumn.addView(heroSection.view(),
                DeviceLayouts.pageInset(theme, DeviceTheme.SPACE_XS, 0f));

        // 2. 单槽互斥主体区
        bodyHost = new FrameLayout(activity);
        bodyHost.setClipChildren(false);
        bodyHost.setClipToPadding(false);
        contentColumn.addView(bodyHost, DeviceLayouts.matchWrap());

        // 槽位 A：离线 / 失败行动卡（单一主行动按钮，零重复扫描入口）
        offlinePanel = new LinearLayout(activity);
        offlinePanel.setOrientation(LinearLayout.VERTICAL);
        offlinePanel.setVisibility(View.GONE);
        LinearLayout offlineCard = new LinearLayout(activity);
        offlineCard.setOrientation(LinearLayout.VERTICAL);
        offlineCard.setGravity(Gravity.CENTER_HORIZONTAL);
        offlineCard.setPadding(theme.dp(18f), theme.dp(16f), theme.dp(18f), theme.dp(18f));
        offlineCard.setBackground(theme.roundedStroke(theme.card, 20f, theme.base.stroke, 1f));

        offlineMessageView = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        offlineMessageView.setGravity(Gravity.CENTER);
        offlineMessageView.setPadding(theme.dp(12f), theme.dp(6f), theme.dp(12f), theme.dp(6f));
        offlineCard.addView(offlineMessageView, DeviceLayouts.matchWrap());

        offlinePrimaryBtn = buildMattePillButton();
        LinearLayout.LayoutParams primaryLp = DeviceLayouts.matchWrap();
        primaryLp.topMargin = theme.dp(12f);
        offlineCard.addView(offlinePrimaryBtn, primaryLp);

        offlinePanel.addView(offlineCard,
                DeviceLayouts.pageInset(theme, DeviceTheme.SPACE_M, 0f));
        bodyHost.addView(offlinePanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // 槽位 B：连接中
        connectingPanel = new LinearLayout(activity);
        connectingPanel.setOrientation(LinearLayout.VERTICAL);
        connectingPanel.setVisibility(View.GONE);

        LinearLayout cancelCard = new LinearLayout(activity);
        cancelCard.setOrientation(LinearLayout.HORIZONTAL);
        cancelCard.setGravity(Gravity.CENTER_VERTICAL);
        cancelCard.setPadding(theme.dp(16f), theme.dp(12f), theme.dp(12f), theme.dp(12f));
        cancelCard.setBackground(theme.roundedStroke(theme.card, 18f, theme.base.stroke, 1f));
        TextView connectingHint = theme.text(DeviceTheme.TEXT_CAPTION, theme.text2);
        connectingHint.setText(R.string.device_home_connecting_hint);
        cancelCard.addView(connectingHint, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView cancelBtn = theme.text(AppTokens.TEXT_CAPTION, theme.text2, DeviceTheme.Weight.MEDIUM);
        cancelBtn.setText(R.string.device_home_cancel_connect);
        cancelBtn.setPadding(theme.dp(14f), theme.dp(7f), theme.dp(14f), theme.dp(7f));
        cancelBtn.setBackground(theme.base.pressable(
                theme.rounded(theme.base.surfaceTile, AppTokens.RADIUS_PILL), AppTokens.RADIUS_PILL));
        cancelBtn.setClickable(true);
        cancelBtn.setFocusable(true);
        AppMotion.attachPressFeedback(cancelBtn, AppTokens.PRESS_SCALE_PILL);
        cancelBtn.setOnClickListener(v -> listener.onCancelConnect());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelLp.setMarginStart(theme.dp(10f));
        cancelCard.addView(cancelBtn, cancelLp);

        connectingPanel.addView(cancelCard,
                DeviceLayouts.pageInset(theme, DeviceTheme.SPACE_M, 0f));
        skeletonView = new DeviceHomeSkeletonView(activity, theme);
        skeletonView.view().setVisibility(View.VISIBLE);
        connectingPanel.addView(skeletonView.view(), DeviceLayouts.matchWrap());
        bodyHost.addView(connectingPanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // 槽位 C：在线控制台（Bento 版块 + 紧凑多设备连接）
        onlinePanel = new LinearLayout(activity);
        onlinePanel.setOrientation(LinearLayout.VERTICAL);
        onlinePanel.setClipChildren(false);
        onlinePanel.setClipToPadding(false);
        onlinePanel.setVisibility(View.GONE);

        dualConnectionView = new DeviceHomeDualConnectionView(activity, theme, listener);
        sections = new DeviceHomeSectionsView(activity, theme, listener);
        onlinePanel.addView(dualConnectionView.view(),
                DeviceLayouts.verticalOnly(theme, DeviceTheme.SPACE_XL, 0f));
        onlinePanel.addView(sections.view(),
                DeviceLayouts.verticalOnly(theme, 0f, DeviceTheme.SPACE_L));
        bodyHost.addView(onlinePanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // 3. 页脚
        View contentFooter = DeviceHomeFooterView.create(activity, theme, components,
                listener::onCheckAppUpdate);
        contentColumn.addView(contentFooter, DeviceLayouts.matchWrap());

        // 4. 首次无设备空态
        emptyBox = new LinearLayout(activity);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyBox.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0,
                theme.dp(DeviceTheme.PAGE_INSET), 0);
        emptyBox.addView(new Space(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.85f));
        emptyAmbient = new AppAmbientEmptyView(activity, theme.base);
        emptyAmbient.setEmblem(R.drawable.ic_device_earbuds_placeholder, theme.text1, theme.brand);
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

        DeviceHomePhase phase = state.phase();
        currentTargetKey = phase.targetKey();
        boolean isEmpty = phase.isEmpty();
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();

        renderHeaderStatus(state, phase, animate);

        if (isEmpty) {
            skeletonView.setActive(false);
            currentSlot = BodySlot.NONE;
            AppMotion.crossfadeSwitch(emptyBox, scroll, animate);
            emptyAmbient.setTitle(state.emptyTitleRes());
            emptyAmbient.playEntranceOnce();
            dualConnectionView.dismissMenus();
            if (!animate) {
                dualConnectionView.dispose();
                sections.dispose();
            }
            lastPhase = phase;
            return;
        }

        AppMotion.crossfadeSwitch(scroll, emptyBox, animate);
        heroSection.bind(state);

        BodySlot nextSlot = phase.isOnline() ? BodySlot.ONLINE
                : (phase.isConnecting() ? BodySlot.CONNECTING : BodySlot.OFFLINE);

        switch (nextSlot) {
            case OFFLINE -> bindOfflinePanel(phase, animate);
            case CONNECTING -> skeletonView.setActive(true);
            case ONLINE -> bindOnlinePanel(state);
            case NONE -> {
            }
        }
        if (nextSlot != BodySlot.CONNECTING) {
            skeletonView.setActive(false);
        }
        if (nextSlot != BodySlot.ONLINE) {
            dualConnectionView.dismissMenus();
        }
        switchBodySlot(nextSlot, animate);
        lastPhase = phase;
    }

    public void destroy() {
        StatusPulseAnimator.setPulsing(headerStatusDot, false);
        if (activeSheet != null) {
            activeSheet.dismiss();
            activeSheet = null;
        }
        skeletonView.setActive(false);
        dualConnectionView.dispose();
        sections.dispose();
        components.close();
    }

    private void renderHeaderStatus(@NonNull DeviceHomeUiState state,
                                    @NonNull DeviceHomePhase phase,
                                    boolean animate) {
        boolean visible = !phase.isEmpty();
        AppMotion.setVisibilityScaleFade(headerStatusPill, visible, animate);
        if (!visible) {
            StatusPulseAnimator.setPulsing(headerStatusDot, false);
            return;
        }
        boolean online = phase.isOnline();
        boolean connecting = phase.isConnecting();
        boolean syncing = phase.isSyncing();
        boolean failed = phase.isFailed();

        SurfaceEdgeAnimator.apply(headerStatusPill, statusPillSpec(online, connecting, failed), animate);
        int dotColor = online ? theme.confirm
                : (connecting ? theme.brand : (failed ? theme.alert : theme.hint));
        SurfaceEdgeAnimator.apply(headerStatusDot, SurfaceEdgeSpec.oval(dotColor, 0, 0f, 0f), animate);
        StatusPulseAnimator.setPulsing(headerStatusDot, connecting || syncing);

        int labelColor = online ? theme.text1
                : (connecting ? theme.brand : (failed ? theme.alert : theme.text3));
        AppMotion.animateTextColor(headerStatusLabel, labelColor, animate ? AppTokens.DURATION_EDGE : 0L);
        if (lastStatusTextRes != state.statusTextRes()) {
            lastStatusTextRes = state.statusTextRes();
            headerStatusLabel.setText(state.statusTextRes());
        }
    }

    @NonNull
    private SurfaceEdgeSpec statusPillSpec(boolean online, boolean connecting, boolean failed) {
        int bg;
        if (online) {
            bg = ColorUtils.setAlphaComponent(theme.confirm, theme.base.dark ? 0x24 : 0x16);
        } else if (connecting) {
            bg = ColorUtils.setAlphaComponent(theme.brand, theme.base.dark ? 0x26 : 0x14);
        } else if (failed) {
            bg = ColorUtils.setAlphaComponent(theme.alert, theme.base.dark ? 0x24 : 0x14);
        } else {
            bg = theme.base.surfaceTile;
        }
        return SurfaceEdgeSpec.rounded(bg, 0, 0f, theme.base.dpf(20f), 0f);
    }

    private void showDeviceSwitcher() {
        if (choices.isEmpty()) {
            return;
        }
        if (activeSheet != null) {
            activeSheet.dismiss();
        }
        activeSheet = DeviceSwitcherSheet.show(activity, theme, choices,
                new DeviceSwitcherSheet.Listener() {
                    @Override
                    public void onSelectDevice(@NonNull String key) {
                        listener.onSelectDevice(key);
                    }

                    @Override
                    public void onDeleteDevice(@NonNull String key) {
                        listener.onDeleteDevice(key);
                    }

                    @Override
                    public void onAddNewDevice() {
                        listener.onOpenScan();
                    }
                });
    }

    private void bindOfflinePanel(@NonNull DeviceHomePhase phase, boolean animate) {
        boolean justFailed = phase instanceof DeviceHomePhase.ConnectFailed
                && !(lastPhase instanceof DeviceHomePhase.ConnectFailed);
        if (phase instanceof DeviceHomePhase.ConnectFailed failed) {
            offlineMessageView.setText(DeviceFailureText.message(failed.failure()));
            offlineMessageView.setTextColor(theme.alert);
            offlineMessageView.setBackground(theme.rounded(
                    ColorUtils.setAlphaComponent(theme.alert, theme.base.dark ? 0x24 : 0x12), 10f));
            offlinePrimaryBtn.setText(R.string.device_home_retry_connect);
            if (justFailed && animate) {
                AppMotion.shakeError(offlineMessageView);
            }
        } else {
            offlineMessageView.setText(R.string.device_home_disconnected_hint);
            offlineMessageView.setTextColor(theme.text3);
            offlineMessageView.setBackground(null);
            offlinePrimaryBtn.setText(R.string.device_home_reconnect);
        }
        offlinePrimaryBtn.setOnClickListener(v -> {
            if (!currentTargetKey.isEmpty()) {
                listener.onSelectDevice(currentTargetKey);
            }
        });
    }

    private void bindOnlinePanel(@NonNull DeviceHomeUiState state) {
        sections.view().setVisibility(state.sections().isEmpty() ? View.GONE : View.VISIBLE);
        sections.render(state.sections());

        boolean dualPresent = state.dualConnection().isPresent();
        dualConnectionView.view().setVisibility(dualPresent ? View.VISIBLE : View.GONE);
        if (dualPresent) {
            dualConnectionView.render(state.dualConnection());
        }
    }

    private void switchBodySlot(@NonNull BodySlot nextSlot, boolean animate) {
        if (nextSlot == currentSlot) {
            return;
        }
        currentSlot = nextSlot;
        offlinePanel.setVisibility(nextSlot == BodySlot.OFFLINE ? View.VISIBLE : View.GONE);
        connectingPanel.setVisibility(nextSlot == BodySlot.CONNECTING ? View.VISIBLE : View.GONE);
        onlinePanel.setVisibility(nextSlot == BodySlot.ONLINE ? View.VISIBLE : View.GONE);

        View active = switch (nextSlot) {
            case OFFLINE -> offlinePanel;
            case CONNECTING -> connectingPanel;
            case ONLINE -> onlinePanel;
            case NONE -> null;
        };
        if (active == null) {
            return;
        }
        active.animate().cancel();
        if (animate) {
            active.setAlpha(0f);
            active.setTranslationY(theme.dp(8f));
            active.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(AppTokens.DURATION_NORMAL)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .start();
        } else {
            active.setAlpha(1f);
            active.setTranslationY(0f);
        }
    }

    @NonNull
    private TextView buildMattePillButton() {
        TextView btn = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.onBrand, DeviceTheme.Weight.MEDIUM);
        btn.setGravity(Gravity.CENTER);
        btn.setMinimumHeight(theme.dp(46f));
        GradientDrawable bg = theme.rounded(theme.brand, AppTokens.RADIUS_PILL);
        btn.setBackground(theme.base.pressable(bg, AppTokens.RADIUS_PILL));
        btn.setClickable(true);
        btn.setFocusable(true);
        AppMotion.attachPressFeedback(btn, AppTokens.PRESS_SCALE_PILL);
        return btn;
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
        row.setPadding(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S));

        row.addView(titleView.view(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(headerStatusPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        header.addView(row, DeviceLayouts.matchWrap());
        return header;
    }
}
