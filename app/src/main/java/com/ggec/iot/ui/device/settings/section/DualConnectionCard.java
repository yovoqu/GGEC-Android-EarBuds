package com.ggec.iot.ui.device.settings.section;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiState;
import com.ggec.iot.ui.device.settings.PairedDeviceLabels;
import com.yohu.youi.api.navigation.YoMenu;

import java.util.ArrayList;
import java.util.List;

/**
 * 双连接「已配对设备」横向卡片列表组件：参考智慧生活双连接设备展示卡片，只负责设备展示与操作，不含开关。
 *
 * <p>双连接开关是独立能力（{@code DUAL_CONNECTION}，TOGGLE），由通用开关行渲染；本组件对应
 * {@code DUAL_CONNECTION_DEVICES}（LIST）。数据来自快照投影 {@link DualConnectionView}，
 * 未上报时显示「未上报」。四类设备操作（连接 / 断开 / 设为优先 / 忘记）都在设备卡片点击菜单中。</p>
 */
final class DualConnectionCard {

    private static final float DEVICE_CARD_WIDTH = 156f;
    private static final float DEVICE_CARD_MIN_HEIGHT = 120f;
    private static final float DEVICE_CARD_PADDING = 14f;
    private static final float DEVICE_CARD_GAP = 10f;
    private static final float STATUS_ICON_SIZE = 14f;
    private static final float BADGE_CIRCLE_SIZE = 40f;
    private static final float BADGE_ICON_SIZE = 20f;
    private static final float STATUS_TEXT_SIZE = 11f;

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final SettingsInteractionListener listener;
    /** 绑定周期内创建的控件：每次 bind 重建。 */
    private final List<Runnable> releases = new ArrayList<>();
    /** 页面周期内创建、必须活到页面销毁的弹层（选项菜单）。 */
    private final YoComponents components = new YoComponents();

    private final LinearLayout view;
    private final TextView title;
    private final TextView priority;
    private final LinearLayout listHost;

    DualConnectionCard(@NonNull AppCompatActivity activity, @NonNull DeviceTheme theme,
                       @NonNull SettingsInteractionListener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;

        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int edge = theme.dp(DeviceTheme.LIST_EDGE);
        header.setPadding(edge, 0, edge, 0);

        title = theme.text(DeviceTheme.TEXT_BODY, theme.text1, DeviceTheme.Weight.MEDIUM);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        priority = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        priority.setMaxLines(1);
        priority.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams priorityParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        priorityParams.setMarginStart(theme.dp(DeviceTheme.SPACE_S));
        header.addView(priority, priorityParams);

        view.addView(header, matchWrap());

        listHost = new LinearLayout(activity);
        listHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hostParams = matchWrap();
        hostParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        view.addView(listHost, hostParams);
    }

    @NonNull
    View view() {
        return view;
    }

    void bind(@NonNull String rowTitle, @NonNull DeviceSettingsUiState state,
              boolean interactive) {
        title.setText(rowTitle);
        listHost.removeAllViews();
        releaseAll();

        DualConnectionView dual = state.dualConnection().orElse(null);
        if (dual == null) {
            priority.setText(R.string.device_value_unknown);
            listHost.addView(emptyCard(R.string.device_value_unknown), edgeMatchWrap());
            return;
        }
        priority.setText(priorityText(dual));
        listHost.addView(deviceCarousel(dual, interactive), matchWrap());
    }

    void destroy() {
        components.close();
        releaseAll();
    }

    private CharSequence priorityText(@NonNull DualConnectionView dual) {
        for (PairedDeviceView device : dual.devices()) {
            if (device.address().equals(dual.priorityAddress())) {
                return activity.getString(R.string.device_paired_priority_value, device.name());
            }
        }
        return activity.getString(R.string.device_paired_priority_none);
    }

    private View deviceCarousel(@NonNull DualConnectionView dual, boolean interactive) {
        if (dual.devices().isEmpty()) {
            LinearLayout.LayoutParams params = edgeMatchWrap();
            View empty = emptyCard(R.string.device_paired_empty);
            empty.setLayoutParams(params);
            return empty;
        }

        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setClipToPadding(false);
        int edge = theme.dp(DeviceTheme.LIST_EDGE);
        scroll.setPadding(edge, 0, edge, 0);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        List<PairedDeviceView> devices = List.copyOf(dual.devices());
        int gap = theme.dp(DEVICE_CARD_GAP);
        for (int index = 0; index < devices.size(); index++) {
            View card = buildDeviceCard(devices.get(index), interactive);
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                    theme.dp(DEVICE_CARD_WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT);
            if (index > 0) {
                cardParams.setMarginStart(gap);
            }
            row.addView(card, cardParams);
        }
        scroll.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private View buildDeviceCard(@NonNull PairedDeviceView device, boolean interactive) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setMinimumHeight(theme.dp(DEVICE_CARD_MIN_HEIGHT));
        int pad = theme.dp(DEVICE_CARD_PADDING);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(theme.roundedStroke(theme.card, DeviceTheme.CARD_RADIUS,
                theme.cardStroke, 1f));
        if (interactive) {
            card.setForeground(theme.pressable(DeviceTheme.CARD_RADIUS));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> openDeviceActions(device));
        }

        String displayName = device.name().isEmpty() ? device.address() : device.name();
        int nameColor = device.connected() ? theme.brand : theme.text1;
        TextView nameView = theme.text(DeviceTheme.TEXT_BODY, nameColor, DeviceTheme.Weight.MEDIUM);
        nameView.setText(displayName);
        nameView.setMaxLines(2);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        nameView.setLineSpacing(theme.dp(2f), 1f);
        card.addView(nameView, matchWrap());

        View spacer = new View(activity);
        LinearLayout.LayoutParams spacerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        spacerParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        card.addView(spacer, spacerParams);

        card.addView(buildCardFooter(device), matchWrap());
        return card;
    }

    private LinearLayout buildCardFooter(@NonNull PairedDeviceView device) {
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.BOTTOM);

        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        int accentColor = device.connected() ? theme.brand : theme.text3;

        ImageView btIcon = theme.icon(R.drawable.ic_ai_call_bluetooth, accentColor);
        int btSize = theme.dp(STATUS_ICON_SIZE);
        statusRow.addView(btIcon, new LinearLayout.LayoutParams(btSize, btSize));

        String statusTag = resolveStatusTag(device);
        if (statusTag != null) {
            TextView tagView = theme.text(STATUS_TEXT_SIZE, accentColor, DeviceTheme.Weight.MEDIUM);
            tagView.setText(statusTag);
            tagView.setMaxLines(1);
            tagView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tagParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagParams.setMarginStart(theme.dp(DeviceTheme.SPACE_XS));
            statusRow.addView(tagView, tagParams);
        }

        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        statusParams.bottomMargin = theme.dp(DeviceTheme.SPACE_XS);
        footer.addView(statusRow, statusParams);

        footer.addView(buildDeviceBadge(device));
        return footer;
    }

    @Nullable
    private String resolveStatusTag(@NonNull PairedDeviceView device) {
        if (device.business() != PairedDeviceView.PairedBusiness.IDLE) {
            return activity.getString(PairedDeviceLabels.business(device.business()));
        }
        if (device.priority()) {
            return activity.getString(R.string.device_paired_tag_priority);
        }
        return null;
    }

    private FrameLayout buildDeviceBadge(@NonNull PairedDeviceView device) {
        int circleSize = theme.dp(BADGE_CIRCLE_SIZE);
        FrameLayout badge = new FrameLayout(activity);
        badge.setLayoutParams(new LinearLayout.LayoutParams(circleSize, circleSize));
        badge.setBackground(theme.circle(device.connected() ? theme.brand : theme.fill));

        int iconTint = device.connected() ? theme.onBrand : theme.text2;
        ImageView icon = theme.icon(PairedDeviceLabels.icon(device.type()), iconTint);
        int iconSize = theme.dp(BADGE_ICON_SIZE);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(
                iconSize, iconSize, Gravity.CENTER);
        badge.addView(icon, iconParams);
        return badge;
    }

    private void openDeviceActions(@NonNull PairedDeviceView device) {
        List<Integer> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(device.connected()
                ? R.string.device_paired_disconnect : R.string.device_paired_connect);
        actions.add(device.connected()
                ? () -> listener.onDisconnectPairedDevice(device.address())
                : () -> listener.onConnectPairedDevice(device.address()));
        if (!device.priority()) {
            labels.add(R.string.device_paired_set_priority);
            actions.add(() ->
                    listener.onSetPriorityPairedDevice(device.address()));
        }
        labels.add(R.string.device_paired_forget);
        actions.add(() -> listener.onForgetPairedDevice(device.address()));

        String[] items = new String[labels.size()];
        for (int index = 0; index < labels.size(); index++) {
            items[index] = activity.getString(labels.get(index));
        }
        YoMenu.Builder builder = YoMenu.create(activity)
                .setAnchorView(activity.findViewById(android.R.id.content));
        for (int index = 0; index < items.length; index++) {
            builder.addItem(index, items[index]);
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

    private View emptyCard(int messageRes) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.roundedStroke(theme.card, DeviceTheme.CARD_RADIUS,
                theme.cardStroke, 1f));
        card.setPadding(theme.dp(DeviceTheme.SPACE_L), theme.dp(DeviceTheme.SPACE_M),
                theme.dp(DeviceTheme.SPACE_L), theme.dp(DeviceTheme.SPACE_M));
        TextView text = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        text.setText(messageRes);
        card.addView(text, matchWrap());
        return card;
    }

    private void releaseAll() {
        for (Runnable release : releases) {
            release.run();
        }
        releases.clear();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams edgeMatchWrap() {
        LinearLayout.LayoutParams params = matchWrap();
        int edge = theme.dp(DeviceTheme.LIST_EDGE);
        params.leftMargin = edge;
        params.rightMargin = edge;
        return params;
    }
}
