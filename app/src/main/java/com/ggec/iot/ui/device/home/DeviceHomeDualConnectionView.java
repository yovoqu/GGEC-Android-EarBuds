package com.ggec.iot.ui.device.home;

import android.graphics.PorterDuff;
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
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceInsets;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.ggec.iot.ui.device.settings.PairedDeviceLabels;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.navigation.YoMenu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 首页「设备连接中心」响应式设备卡片。
 *
 * <p>充分利用 Biz 双连接模型全部字段（{@code name} / {@code type} / {@code connected} /
 * {@code business} / {@code currentDevice} / {@code priority} / {@code dualEnabled}），
 * 规范为三区信息架构，并以地址复用卡片宿主，状态变化时原地做边框/阴影/徽章色连续变形。</p>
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
    private final TextView summaryView;
    private final FrameLayout bodyHost;
    private final LinearLayout placeholderCard;
    private final TextView placeholderText;
    private final HorizontalScrollView carouselScroll;
    private final LinearLayout carouselRow;
    private final Map<String, CardHolder> cardHolders = new LinkedHashMap<>();

    private YoComponents components = new YoComponents();
    private Optional<DeviceHomeUiState.DualConnectionPanel> rendered = Optional.empty();
    private List<String> renderedKeys = List.of();
    private int renderedCardWidth = -1;

    DeviceHomeDualConnectionView(@NonNull AppCompatActivity activity,
                                 @NonNull DeviceTheme theme,
                                 @NonNull DeviceHomePage.Listener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;

        this.root = new LinearLayout(activity);
        this.root.setOrientation(LinearLayout.VERTICAL);
        this.root.setClipChildren(false);
        this.root.setClipToPadding(false);
        this.root.setVisibility(View.GONE);

        // 1. 持久标题栏
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        int side = DeviceInsets.page(theme);
        headerRow.setPadding(side, theme.dp(AppTokens.SPACE_16), side, theme.dp(AppTokens.SPACE_8));

        TextView title = theme.text(AppTokens.TEXT_CAPTION, theme.text3, DeviceTheme.Weight.MEDIUM);
        title.setText(R.string.device_section_connection);
        headerRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        summaryView = theme.text(AppTokens.TEXT_CAPTION, theme.brand, DeviceTheme.Weight.MEDIUM);
        summaryView.setVisibility(View.GONE);
        headerRow.addView(summaryView, wrapWrap());
        this.root.addView(headerRow, DeviceLayouts.matchWrap());

        // 2. 持久内容宿主（占位卡与横向卡片列表互斥显隐）
        this.bodyHost = new FrameLayout(activity);
        this.bodyHost.setClipChildren(false);
        this.bodyHost.setClipToPadding(false);
        this.root.addView(this.bodyHost, DeviceLayouts.matchWrap());

        this.placeholderCard = new LinearLayout(activity);
        this.placeholderCard.setOrientation(LinearLayout.HORIZONTAL);
        this.placeholderCard.setGravity(Gravity.CENTER_VERTICAL);
        this.placeholderCard.setMinimumHeight(theme.dp(56f));
        this.placeholderCard.setPadding(theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_12),
                theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_12));
        this.placeholderCard.setBackground(theme.roundedStroke(theme.card, AppTokens.RADIUS_MD,
                theme.cardStroke, 1f));
        this.placeholderText = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
        this.placeholderCard.addView(this.placeholderText, DeviceLayouts.matchWrap());
        this.placeholderCard.setVisibility(View.GONE);
        this.bodyHost.addView(this.placeholderCard, placeholderFrameParams());

        this.carouselScroll = new HorizontalScrollView(activity);
        this.carouselScroll.setHorizontalScrollBarEnabled(false);
        this.carouselScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        this.carouselScroll.setClipToPadding(false);
        this.carouselScroll.setClipChildren(false);
        this.carouselScroll.setPadding(side, theme.dp(AppTokens.SPACE_2), side, theme.dp(AppTokens.SPACE_4));
        this.carouselRow = new LinearLayout(activity);
        this.carouselRow.setOrientation(LinearLayout.HORIZONTAL);
        this.carouselRow.setClipChildren(false);
        this.carouselRow.setClipToPadding(false);
        this.carouselScroll.addView(this.carouselRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        this.carouselScroll.setVisibility(View.GONE);
        this.bodyHost.addView(this.carouselScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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

        if (panelOpt.isEmpty()) {
            if (!root.isAttachedToWindow() || !root.isLaidOut()) {
                root.setVisibility(View.GONE);
            }
            return;
        }

        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        DeviceHomeUiState.DualConnectionPanel panel = panelOpt.get();

        // 标题右侧计数
        boolean showSummary = panel.loaded() && !panel.devices().isEmpty();
        if (showSummary) {
            int connectedCount = 0;
            for (PairedDeviceView device : panel.devices()) {
                if (device.connected()) {
                    connectedCount++;
                }
            }
            summaryView.setText(activity.getString(R.string.device_dual_connected_count, connectedCount));
            AppMotion.animateTextColor(summaryView, connectedCount > 0 ? theme.brand : theme.text3,
                    animate ? AppTokens.DURATION_EDGE : 0L);
        }
        AppMotion.setVisibilityFade(summaryView, showSummary, animate);

        if (!panel.loaded() || panel.devices().isEmpty()) {
            placeholderText.setText(!panel.loaded()
                    ? R.string.device_dual_loading
                    : R.string.device_paired_empty);
            if (animate && placeholderCard.getVisibility() != View.VISIBLE) {
                LayoutBoundsChoreographer.beginHeightTransition(root);
            }
            carouselScroll.setVisibility(View.GONE);
            placeholderCard.setVisibility(View.VISIBLE);
            return;
        }

        renderCarousel(panel.devices(), panel.interactive(), animate);
    }

    void dispose() {
        components.close();
        components = new YoComponents();
        carouselRow.removeAllViews();
        cardHolders.clear();
        renderedKeys = List.of();
        renderedCardWidth = -1;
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

    private void renderCarousel(@NonNull List<PairedDeviceView> devices,
                                boolean interactive,
                                boolean animate) {
        int side = DeviceInsets.page(theme);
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

        List<String> keys = new ArrayList<>(devices.size());
        for (PairedDeviceView d : devices) {
            keys.add(d.address());
        }

        boolean switchingFromPlaceholder = carouselScroll.getVisibility() != View.VISIBLE;
        if (animate && switchingFromPlaceholder) {
            LayoutBoundsChoreographer.beginHeightTransition(root);
        }
        placeholderCard.setVisibility(View.GONE);
        carouselScroll.setVisibility(View.VISIBLE);

        if (keys.equals(renderedKeys) && cardWidth == renderedCardWidth
                && carouselRow.getChildCount() == devices.size()) {
            for (PairedDeviceView device : devices) {
                CardHolder holder = cardHolders.get(device.address());
                if (holder != null) {
                    holder.bind(device, interactive, animate && !switchingFromPlaceholder);
                }
            }
            return;
        }

        if (animate && !switchingFromPlaceholder && carouselRow.isLaidOut()) {
            LayoutBoundsChoreographer.beginBoundsTransition(carouselRow, AppTokens.DURATION_HEIGHT);
        }

        renderedKeys = List.copyOf(keys);
        renderedCardWidth = cardWidth;
        carouselRow.removeAllViews();

        Map<String, CardHolder> nextHolders = new LinkedHashMap<>();
        for (int index = 0; index < devices.size(); index++) {
            PairedDeviceView device = devices.get(index);
            String key = device.address();
            CardHolder existing = cardHolders.get(key);
            boolean reused = existing != null;
            CardHolder holder = reused ? existing : new CardHolder();
            holder.bind(device, interactive, reused && animate && !switchingFromPlaceholder);
            nextHolders.put(key, holder);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, cardHeight);
            if (index > 0) {
                lp.setMarginStart(gap);
            }
            carouselRow.addView(holder.card, lp);
        }
        cardHolders.clear();
        cardHolders.putAll(nextHolders);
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

    private FrameLayout.LayoutParams placeholderFrameParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int side = DeviceInsets.page(theme);
        lp.setMarginStart(side);
        lp.setMarginEnd(side);
        return lp;
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private final class CardHolder {
        private final LinearLayout card;
        private final TextView nameView;
        private final LinearLayout tagRow;
        private final ImageView btIcon;
        private final TextView statusText;
        private final FrameLayout badge;
        private final ImageView badgeIcon;

        @Nullable
        private PairedDeviceView boundDevice;
        @Nullable
        private String tagSignature;

        private CardHolder() {
            card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(theme.dp(AppTokens.SPACE_12), theme.dp(AppTokens.SPACE_10),
                    theme.dp(AppTokens.SPACE_10), theme.dp(AppTokens.SPACE_8));
            card.setBackground(theme.roundedStroke(theme.card, AppTokens.RADIUS_MD,
                    theme.cardStroke, 1f));
            AppMotion.attachPressFeedback(card, AppTokens.PRESS_SCALE_CARD);

            nameView = theme.text(AppTokens.TEXT_SUBHEAD, theme.text1, DeviceTheme.Weight.MEDIUM);
            nameView.setSingleLine(false);
            nameView.setMinLines(2);
            nameView.setMaxLines(2);
            nameView.setGravity(Gravity.TOP | Gravity.START);
            nameView.setLineSpacing(theme.dp(1.5f), 1f);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(nameView, DeviceLayouts.matchWrap());

            tagRow = new LinearLayout(activity);
            tagRow.setOrientation(LinearLayout.HORIZONTAL);
            tagRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tagLp = DeviceLayouts.matchWrap();
            tagLp.topMargin = theme.dp(AppTokens.SPACE_2);
            card.addView(tagRow, tagLp);

            card.addView(new Space(activity), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout footer = new LinearLayout(activity);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.BOTTOM);

            LinearLayout statusRow = new LinearLayout(activity);
            statusRow.setOrientation(LinearLayout.HORIZONTAL);
            statusRow.setGravity(Gravity.CENTER_VERTICAL);

            btIcon = theme.icon(R.drawable.ic_ai_call_bluetooth, theme.text3);
            int btPx = theme.dp(STATUS_ICON_DP);
            statusRow.addView(btIcon, new LinearLayout.LayoutParams(btPx, btPx));

            statusText = theme.text(AppTokens.TEXT_MICRO, theme.text3, DeviceTheme.Weight.MEDIUM);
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

            int sizePx = theme.dp(BADGE_SIZE_DP);
            badge = new FrameLayout(activity);
            badge.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
            badge.setBackground(theme.circle(theme.fill));
            badgeIcon = theme.icon(R.drawable.ic_device_earbuds_placeholder, theme.text2);
            int iconPx = theme.dp(BADGE_ICON_DP);
            badge.addView(badgeIcon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
            footer.addView(badge);

            card.addView(footer, DeviceLayouts.matchWrap());
        }

        private void bind(@NonNull PairedDeviceView device,
                          boolean interactive,
                          boolean animate) {
            boundDevice = device;
            boolean connected = device.connected();
            PairedDeviceView.PairedDeviceType resolvedType = effectiveType(device);

            int strokeColor = connected ? theme.base.brandBorder : theme.cardStroke;
            int spotShadow = ColorUtils.setAlphaComponent(
                    connected ? theme.brand : theme.text1, theme.dark ? 0x38 : 0x14);
            int ambientShadow = ColorUtils.setAlphaComponent(
                    theme.text1, theme.dark ? 0x20 : 0x08);
            SurfaceEdgeSpec cardSpec = SurfaceEdgeSpec.rounded(
                    theme.card,
                    strokeColor,
                    Math.max(1f, theme.base.dpf(connected ? 1.25f : 1f)),
                    theme.base.dpf(AppTokens.RADIUS_MD),
                    theme.base.dpf(connected ? 3f : 1f))
                    .withShadows(spotShadow, ambientShadow);
            SurfaceEdgeAnimator.apply(card, cardSpec, animate);

            if (interactive) {
                if (card.getForeground() == null) {
                    card.setForeground(theme.pressable(AppTokens.RADIUS_MD));
                }
                card.setClickable(true);
                card.setFocusable(true);
                card.setEnabled(true);
                card.setOnClickListener(anchor -> {
                    if (boundDevice != null) {
                        openDeviceActions(anchor, boundDevice);
                    }
                });
            } else {
                card.setForeground(null);
                card.setClickable(false);
                card.setFocusable(false);
                card.setEnabled(false);
                card.setOnClickListener(null);
            }

            String displayName = device.name().isEmpty() ? device.address() : device.name();
            if (!displayName.contentEquals(nameView.getText())) {
                nameView.setText(displayName);
            }
            AppMotion.animateTextColor(nameView, connected ? theme.brand : theme.text1,
                    animate ? AppTokens.DURATION_EDGE : 0L);

            String nextTagSig = device.currentDevice() + "|" + device.priority()
                    + "|" + connected + "|" + resolvedType;
            if (!nextTagSig.equals(tagSignature)) {
                tagSignature = nextTagSig;
                tagRow.removeAllViews();
                boolean hasTag = false;
                if (device.currentDevice()) {
                    addChip(tagRow, activity.getString(R.string.device_paired_tag_current),
                            connected ? theme.brand : theme.text2,
                            connected ? ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x2E : 0x16)
                                    : theme.fill,
                            false);
                    hasTag = true;
                }
                if (device.priority()) {
                    addChip(tagRow, activity.getString(R.string.device_paired_tag_priority),
                            theme.brand,
                            ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x2E : 0x16),
                            hasTag);
                    hasTag = true;
                }
                if (!hasTag) {
                    addChip(tagRow, activity.getString(PairedDeviceLabels.type(resolvedType)),
                            theme.text3, theme.fill, false);
                }
            }

            int accentColor = connected ? theme.brand : theme.text3;
            btIcon.setColorFilter(accentColor, PorterDuff.Mode.SRC_IN);
            String statusLabel = resolveConnectionStatusLabel(device);
            if (!statusLabel.contentEquals(statusText.getText())) {
                statusText.setText(statusLabel);
            }
            AppMotion.animateTextColor(statusText, accentColor,
                    animate ? AppTokens.DURATION_EDGE : 0L);

            SurfaceEdgeAnimator.apply(badge,
                    SurfaceEdgeSpec.oval(connected ? theme.brand : theme.fill, 0, 0f, 0f),
                    animate);
            badgeIcon.setImageResource(PairedDeviceLabels.icon(resolvedType));
            badgeIcon.setColorFilter(connected ? theme.onBrand : theme.text2, PorterDuff.Mode.SRC_IN);
        }
    }
}
