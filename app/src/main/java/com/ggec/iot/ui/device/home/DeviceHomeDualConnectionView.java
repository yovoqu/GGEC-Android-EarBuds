package com.ggec.iot.ui.device.home;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceInsets;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.ggec.iot.ui.device.settings.PairedDeviceLabels;
import com.yohu.youi.api.controls.YoSwitch;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.navigation.YoMenu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 首页「设备连接中心」响应式设备卡片。
 *
 * <p>充分利用 Biz 双连接模型全部字段（{@code name} / {@code type} / {@code connected} /
 * {@code business} / {@code currentDevice} / {@code priority} / {@code dualEnabled}），
 * 规范为三区信息架构：</p>
 * <ul>
 *   <li>顶部：固定两行设备名（超出尾部 {@code ...} 折叠，已连接品牌高亮）。</li>
 *   <li>中部：身份/优先/类型标签条（{@code 本机}、{@code 优先}，缺省展示设备类型名）。</li>
 *   <li>底部：左下实时连接与业务态（通话/音乐/已连接/未连接），右下 38dp 圆形设备类型图标徽章。</li>
 * </ul>
 * <p>宽度随屏幕可用宽度与设备数量响应式适配：1 台适中展宽、2 台对称双列铺满、3 台及以上横向露出第 3 张。</p>
 */
public final class DeviceHomeDualConnectionView {

    private static final float CARD_HEIGHT_DP = 108f;
    private static final float CARD_MIN_WIDTH_DP = 124f;
    private static final float CARD_SINGLE_MAX_WIDTH_DP = 152f;
    private static final float CARD_GAP_DP = 8f;
    private static final float BADGE_SIZE_DP = 38f;
    private static final float BADGE_ICON_DP = 20f;
    private static final float STATUS_ICON_DP = 12f;

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final DeviceHomePage.Listener listener;
    private final LinearLayout root;
    private YoComponents components = new YoComponents();
    private Optional<DeviceHomeUiState.DualConnectionPanel> rendered = Optional.empty();

    DeviceHomeDualConnectionView(@NonNull AppCompatActivity activity,
                                 @NonNull DeviceTheme theme,
                                 @NonNull DeviceHomePage.Listener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;
        this.root = new LinearLayout(activity);
        this.root.setOrientation(LinearLayout.VERTICAL);
        this.root.setVisibility(View.GONE);
    }

    @NonNull
    View view() {
        return root;
    }

    void render(@NonNull Optional<DeviceHomeUiState.DualConnectionPanel> panelOpt) {
        if (panelOpt.equals(rendered)) {
            return;
        }
        rendered = panelOpt;
        root.removeAllViews();
        components.close();
        components = new YoComponents();

        if (panelOpt.isEmpty()) {
            root.setVisibility(View.GONE);
            return;
        }
        root.setVisibility(View.VISIBLE);

        DeviceHomeUiState.DualConnectionPanel panel = panelOpt.get();
        root.addView(buildSectionHeader(panel), DeviceLayouts.matchWrap());

        if (!panel.loaded()) {
            root.addView(buildCompactPlaceholder(R.string.device_dual_loading), placeholderParams());
        } else if (panel.devices().isEmpty()) {
            root.addView(buildCompactPlaceholder(R.string.device_paired_empty), placeholderParams());
        } else {
            root.addView(buildCarousel(panel.devices(), panel.interactive()), carouselParams());
        }
    }

    void dispose() {
        components.close();
        components = new YoComponents();
        root.removeAllViews();
        rendered = Optional.empty();
    }

    /** 排序纯函数：业务活跃 > 本机 > 优先已连 > 其他已连 > 优先未连 > 其他未连。 */
    @NonNull
    public static List<PairedDeviceView> sortDevices(@NonNull List<PairedDeviceView> devices) {
        List<PairedDeviceView> sorted = new ArrayList<>(devices);
        sorted.sort(Comparator.comparingInt(DeviceHomeDualConnectionView::sortRank));
        return List.copyOf(sorted);
    }

    /**
     * 解析设备有效类型：优先采用固件上报类型；当本机（当前运行的 Android 手机宿主）
     * 被固件上报为 {@link PairedDeviceView.PairedDeviceType#OTHER} 时，自动归一为
     * {@link PairedDeviceView.PairedDeviceType#PHONE}，确保圆形徽章准确展示手机图标。
     */
    @NonNull
    public static PairedDeviceView.PairedDeviceType effectiveType(@NonNull PairedDeviceView device) {
        if (device.type() != PairedDeviceView.PairedDeviceType.OTHER) {
            return device.type();
        }
        if (device.currentDevice()) {
            return PairedDeviceView.PairedDeviceType.PHONE;
        }
        return PairedDeviceView.PairedDeviceType.OTHER;
    }

    /**
     * 响应式卡片宽度计算（纯函数）：
     * <ul>
     *   <li>1 台设备：占可用宽度 39%，限制在 {@code [minWidth, singleMaxWidth]}，小巧精致。</li>
     *   <li>2 台设备：双列均分 {@code (available - gap) / 2} 并受 {@code singleMaxWidth} 上限约束，避免宽屏过宽。</li>
     *   <li>3 台及以上：占 {@code (available - gap) * 0.38f}，限制在 {@code [minWidth, singleMaxWidth]}，露出第 3 张卡片引导横向滑动。</li>
     * </ul>
     */
    public static int resolveCardWidthPx(int availableWidthPx,
                                         int deviceCount,
                                         int gapPx,
                                         int minWidthPx,
                                         int singleMaxWidthPx) {
        if (availableWidthPx <= 0) {
            return minWidthPx;
        }
        if (deviceCount <= 1) {
            int preferred = Math.round(availableWidthPx * 0.39f);
            return Math.max(minWidthPx, Math.min(singleMaxWidthPx, preferred));
        }
        if (deviceCount == 2) {
            int half = (availableWidthPx - gapPx) / 2;
            return Math.max(minWidthPx, Math.min(singleMaxWidthPx, half));
        }
        int multi = Math.round((availableWidthPx - gapPx) * 0.38f);
        return Math.max(minWidthPx, Math.min(singleMaxWidthPx, multi));
    }

    private static int sortRank(@NonNull PairedDeviceView device) {
        if (device.connected() && device.business() != PairedDeviceView.PairedBusiness.IDLE) {
            return 0;
        }
        if (device.connected() && device.currentDevice()) {
            return 1;
        }
        if (device.connected() && device.priority()) {
            return 2;
        }
        if (device.connected()) {
            return 3;
        }
        if (device.priority()) {
            return 4;
        }
        return 5;
    }

    private View buildSectionHeader(@NonNull DeviceHomeUiState.DualConnectionPanel panel) {
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        int side = DeviceInsets.page(theme);
        headerRow.setPadding(side, theme.dp(AppTokens.SPACE_16), side, theme.dp(AppTokens.SPACE_8));

        TextView title = theme.text(AppTokens.TEXT_CAPTION, theme.text3, DeviceTheme.Weight.MEDIUM);
        title.setText(R.string.device_section_connection);
        headerRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (panel.loaded() && !panel.devices().isEmpty()) {
            int connectedCount = 0;
            for (PairedDeviceView device : panel.devices()) {
                if (device.connected()) {
                    connectedCount++;
                }
            }
            TextView summary = theme.text(AppTokens.TEXT_CAPTION,
                    connectedCount > 0 ? theme.brand : theme.text3, DeviceTheme.Weight.MEDIUM);
            summary.setText(activity.getString(R.string.device_dual_connected_count, connectedCount));
            headerRow.addView(summary, wrapWrap());
        }
        if (panel.loaded()) {
            YoSwitch dualSwitch = YoSwitch.create(activity)
                    .setChecked(panel.dualEnabled())
                    .setEnabled(panel.interactive())
                    .setOnCheckedChangeListener(next -> {
                        if (next != panel.dualEnabled()) {
                            listener.onQuickToggle(DeviceCapabilityIds.DUAL_CONNECTION, next);
                        }
                    })
                    .build();
            components.own(dualSwitch::destroy);
            View switchView = dualSwitch.getView();
            switchView.setScaleX(0.84f);
            switchView.setScaleY(0.84f);
            LinearLayout.LayoutParams switchLp = wrapWrap();
            switchLp.setMarginStart(theme.dp(AppTokens.SPACE_8));
            headerRow.addView(switchView, switchLp);
        }
        return headerRow;
    }

    private View buildCarousel(@NonNull List<PairedDeviceView> devices, boolean interactive) {
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        int side = DeviceInsets.page(theme);
        scroll.setPadding(side, theme.dp(AppTokens.SPACE_2), side, theme.dp(AppTokens.SPACE_4));

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int availableWidth = Math.max(0, screenWidth - side * 2);
        int gap = theme.dp(CARD_GAP_DP);
        int cardWidth = resolveCardWidthPx(
                availableWidth,
                devices.size(),
                gap,
                theme.dp(CARD_MIN_WIDTH_DP),
                theme.dp(CARD_SINGLE_MAX_WIDTH_DP));
        int cardHeight = theme.dp(CARD_HEIGHT_DP);

        for (int index = 0; index < devices.size(); index++) {
            View card = buildDeviceCard(devices.get(index), interactive);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, cardHeight);
            if (index > 0) {
                lp.setMarginStart(gap);
            }
            row.addView(card, lp);
        }
        scroll.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** 规范化三区卡片：顶部两行设备名 + 中部身份/优先/类型标签 + 底部连接业务态与设备类型徽章。 */
    private View buildDeviceCard(@NonNull PairedDeviceView device, boolean interactive) {
        boolean connected = device.connected();
        PairedDeviceView.PairedDeviceType resolvedType = effectiveType(device);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(theme.dp(AppTokens.SPACE_12), theme.dp(AppTokens.SPACE_10),
                theme.dp(AppTokens.SPACE_10), theme.dp(AppTokens.SPACE_8));

        int strokeColor = connected ? theme.base.brandBorder : theme.cardStroke;
        card.setBackground(theme.roundedStroke(theme.card, AppTokens.RADIUS_MD, strokeColor, 1f));
        card.setElevation(theme.dp(connected ? 3f : 1f));
        card.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(
                connected ? theme.brand : theme.text1, theme.dark ? 0x38 : 0x14));
        card.setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(
                theme.text1, theme.dark ? 0x20 : 0x08));

        if (interactive) {
            card.setForeground(theme.pressable(AppTokens.RADIUS_MD));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(anchor -> openDeviceActions(anchor, device));
        }

        // 1. 顶部：固定两行设备名称（超出尾部 ... 折叠）
        String displayName = device.name().isEmpty() ? device.address() : device.name();
        TextView nameView = theme.text(AppTokens.TEXT_SUBHEAD,
                connected ? theme.brand : theme.text1, DeviceTheme.Weight.MEDIUM);
        nameView.setText(displayName);
        nameView.setSingleLine(false);
        nameView.setMinLines(2);
        nameView.setMaxLines(2);
        nameView.setGravity(Gravity.TOP | Gravity.START);
        nameView.setLineSpacing(theme.dp(1.5f), 1f);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(nameView, DeviceLayouts.matchWrap());

        // 2. 中部：身份 / 优先 / 设备类型标签条
        LinearLayout tagRow = buildTagRow(device, resolvedType, connected);
        LinearLayout.LayoutParams tagLp = DeviceLayouts.matchWrap();
        tagLp.topMargin = theme.dp(AppTokens.SPACE_2);
        card.addView(tagRow, tagLp);

        card.addView(new Space(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 3. 底部：左下实时连接与业务态 + 右下 38dp 圆形设备类型图标徽章
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.BOTTOM);

        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);

        int accentColor = connected ? theme.brand : theme.text3;
        ImageView btIcon = theme.icon(R.drawable.ic_ai_call_bluetooth, accentColor);
        int btPx = theme.dp(STATUS_ICON_DP);
        statusRow.addView(btIcon, new LinearLayout.LayoutParams(btPx, btPx));

        TextView statusText = theme.text(AppTokens.TEXT_MICRO, accentColor, DeviceTheme.Weight.MEDIUM);
        statusText.setText(resolveConnectionStatusLabel(device));
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams statusTextLp = wrapWrap();
        statusTextLp.setMarginStart(theme.dp(AppTokens.SPACE_4));
        statusRow.addView(statusText, statusTextLp);

        LinearLayout.LayoutParams statusRowLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        statusRowLp.bottomMargin = theme.dp(AppTokens.SPACE_2);
        statusRowLp.setMarginEnd(theme.dp(AppTokens.SPACE_6));
        footer.addView(statusRow, statusRowLp);

        footer.addView(buildDeviceBadge(resolvedType, connected));
        card.addView(footer, DeviceLayouts.matchWrap());

        return card;
    }

    private LinearLayout buildTagRow(@NonNull PairedDeviceView device,
                                     @NonNull PairedDeviceView.PairedDeviceType resolvedType,
                                     boolean connected) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        boolean hasTag = false;
        if (device.currentDevice()) {
            addChip(row, activity.getString(R.string.device_paired_tag_current),
                    connected ? theme.brand : theme.text2,
                    connected ? ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x2E : 0x16)
                            : theme.fill,
                    false);
            hasTag = true;
        }
        if (device.priority()) {
            addChip(row, activity.getString(R.string.device_paired_tag_priority),
                    theme.brand,
                    ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x2E : 0x16),
                    hasTag);
            hasTag = true;
        }
        if (!hasTag) {
            addChip(row, activity.getString(PairedDeviceLabels.type(resolvedType)),
                    theme.text3, theme.fill, false);
        }
        return row;
    }

    private void addChip(@NonNull LinearLayout row,
                         @NonNull String label,
                         int textColor,
                         int bgColor,
                         boolean marginStart) {
        TextView chip = theme.text(10f, textColor, DeviceTheme.Weight.MEDIUM);
        chip.setText(label);
        chip.setSingleLine(true);
        chip.setPadding(theme.dp(5f), theme.dp(1.5f), theme.dp(5f), theme.dp(1.5f));
        chip.setBackground(theme.rounded(bgColor, 5f));
        LinearLayout.LayoutParams lp = wrapWrap();
        if (marginStart) {
            lp.setMarginStart(theme.dp(AppTokens.SPACE_4));
        }
        row.addView(chip, lp);
    }

    @NonNull
    private String resolveConnectionStatusLabel(@NonNull PairedDeviceView device) {
        if (device.connected()) {
            if (device.business() != PairedDeviceView.PairedBusiness.IDLE) {
                return activity.getString(PairedDeviceLabels.business(device.business()));
            }
            return activity.getString(R.string.device_paired_status_connected);
        }
        return activity.getString(R.string.device_paired_status_disconnected);
    }

    private FrameLayout buildDeviceBadge(@NonNull PairedDeviceView.PairedDeviceType resolvedType,
                                         boolean connected) {
        int sizePx = theme.dp(BADGE_SIZE_DP);
        FrameLayout badge = new FrameLayout(activity);
        badge.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        badge.setBackground(theme.circle(connected ? theme.brand : theme.fill));

        int iconTint = connected ? theme.onBrand : theme.text2;
        ImageView icon = theme.icon(PairedDeviceLabels.icon(resolvedType), iconTint);
        int iconPx = theme.dp(BADGE_ICON_DP);
        badge.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
        return badge;
    }

    private View buildCompactPlaceholder(int messageRes) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(theme.dp(56f));
        card.setPadding(theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_12),
                theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_12));
        card.setBackground(theme.roundedStroke(theme.card, AppTokens.RADIUS_MD,
                theme.cardStroke, 1f));

        TextView text = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
        text.setText(messageRes);
        card.addView(text, DeviceLayouts.matchWrap());
        return card;
    }

    private void openDeviceActions(@NonNull View anchor, @NonNull PairedDeviceView device) {
        List<Integer> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (device.connected()) {
            labels.add(R.string.device_paired_disconnect);
            actions.add(() -> confirmIfCurrent(device,
                    () -> listener.onDisconnectPairedDevice(device.address())));
        } else {
            labels.add(R.string.device_paired_connect);
            actions.add(() -> listener.onConnectPairedDevice(device.address()));
        }
        if (!device.priority()) {
            labels.add(R.string.device_paired_set_priority);
            actions.add(() -> listener.onSetPriorityPairedDevice(device.address()));
        }
        labels.add(R.string.device_paired_forget);
        actions.add(() -> confirmIfCurrent(device,
                () -> listener.onForgetPairedDevice(device.address())));

        YoMenu.Builder builder = YoMenu.create(activity)
                .setAnchorView(anchor)
                .setPlacement(YoMenu.Placement.BOTTOM_LEFT)
                .setTargetSpace(6f);
        for (int i = 0; i < labels.size(); i++) {
            builder.addItem(i, activity.getString(labels.get(i)));
        }
        YoMenu menu = builder
                .setOnItemClickListener(id -> {
                    if (id >= 0 && id < actions.size()) {
                        actions.get(id).run();
                    }
                })
                .build();
        components.own(menu::destroy);
        menu.show();
    }

    private void confirmIfCurrent(@NonNull PairedDeviceView device, @NonNull Runnable action) {
        if (!device.currentDevice()) {
            action.run();
            return;
        }
        YoDialog.create(activity)
                .setTitle(activity.getString(R.string.device_paired_disconnect_current_title))
                .setMessage(activity.getString(R.string.device_paired_disconnect_current_message))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel), null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm), action)
                )
                .show();
    }

    private LinearLayout.LayoutParams carouselParams() {
        return DeviceLayouts.matchWrap();
    }

    private LinearLayout.LayoutParams placeholderParams() {
        LinearLayout.LayoutParams lp = DeviceLayouts.matchWrap();
        int side = DeviceInsets.page(theme);
        lp.setMarginStart(side);
        lp.setMarginEnd(side);
        return lp;
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
