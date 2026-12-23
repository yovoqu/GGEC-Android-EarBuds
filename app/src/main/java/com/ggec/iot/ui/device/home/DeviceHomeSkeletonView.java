package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.design.motion.ShimmerPlaceholderView;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceLayouts;

import java.util.ArrayList;
import java.util.List;

/**
 * 定制组件：设备首页连接中骨架占位视图。
 *
 * <p>模拟「版块标题 + 整列卡 + 两张半列卡」的视觉节奏，让用户在点击回连或切换设备后立刻感知
 * 页面正在为目标设备加载功能区，彻底替代空态空白。</p>
 */
final class DeviceHomeSkeletonView {

    private final LinearLayout root;
    private final List<ShimmerPlaceholderView> shimmers = new ArrayList<>();

    DeviceHomeSkeletonView(@NonNull Context context, @NonNull DeviceTheme theme) {
        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setVisibility(View.GONE);
        int edge = theme.dp(DeviceTheme.LIST_EDGE);
        root.setPadding(edge, theme.dp(DeviceTheme.SPACE_XL), edge, 0);

        int base = ColorUtils.setAlphaComponent(theme.text1, theme.dark ? 0x16 : 0x0B);
        int highlight = ColorUtils.setAlphaComponent(theme.text1, theme.dark ? 0x2A : 0x16);

        // 版块标题占位
        ShimmerPlaceholderView titleBar = createBlock(context, base, highlight, 6f);
        root.addView(titleBar, new LinearLayout.LayoutParams(theme.dp(88f), theme.dp(14f)));

        // 整列功能卡占位
        ShimmerPlaceholderView fullCard = createBlock(context, base, highlight, DeviceTheme.CARD_RADIUS);
        LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(64f));
        fullLp.topMargin = theme.dp(DeviceTheme.SPACE_M);
        root.addView(fullCard, fullLp);

        // 一行两列半宽卡占位
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = DeviceLayouts.matchWrap();
        rowLp.topMargin = theme.dp(DeviceTheme.CARD_GAP);

        ShimmerPlaceholderView leftHalf = createBlock(context, base, highlight, DeviceTheme.CARD_RADIUS);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, theme.dp(64f), 1f);
        leftLp.rightMargin = theme.dp(DeviceTheme.CARD_GAP);
        row.addView(leftHalf, leftLp);

        ShimmerPlaceholderView rightHalf = createBlock(context, base, highlight, DeviceTheme.CARD_RADIUS);
        row.addView(rightHalf, new LinearLayout.LayoutParams(0, theme.dp(64f), 1f));
        root.addView(row, rowLp);
    }

    @NonNull
    View view() {
        return root;
    }

    void setActive(boolean active) {
        for (ShimmerPlaceholderView shimmer : shimmers) {
            shimmer.setShimmerActive(active);
        }
    }

    @NonNull
    private ShimmerPlaceholderView createBlock(@NonNull Context context,
                                               int baseColor,
                                               int highlightColor,
                                               float radiusDp) {
        ShimmerPlaceholderView view = new ShimmerPlaceholderView(context);
        view.setStyle(baseColor, highlightColor, radiusDp);
        view.setShimmerActive(false);
        shimmers.add(view);
        return view;
    }
}
