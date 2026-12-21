package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceLayouts;

import java.util.ArrayList;
import java.util.List;

/**
 * 定制组件：首页正文功能版块列表（体验设置 / AI / 录音与媒体 / 更多）。
 * 按映射器产出的版块动态扩容 {@link DeviceHomeSectionView} 槽位，多余槽位自动隐藏；
 * 所有可见版块统一使用 {@link DeviceTheme#SPACE_XL} 竖距。
 */
final class DeviceHomeSectionsView {

    private final Context context;
    private final DeviceTheme theme;
    private final DeviceHomePage.Listener listener;
    private final LinearLayout view;
    private final List<DeviceHomeSectionView> slots = new ArrayList<>();
    private List<DeviceHomeUiState.Section> lastSections = List.of();

    DeviceHomeSectionsView(@NonNull Context context, @NonNull DeviceTheme theme,
                           @NonNull DeviceHomePage.Listener listener) {
        this.context = context;
        this.theme = theme;
        this.listener = listener;
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setVisibility(View.GONE);
    }

    @NonNull
    View view() {
        return view;
    }

    void render(@NonNull List<DeviceHomeUiState.Section> sections) {
        view.setVisibility(View.VISIBLE);
        if (sections.equals(lastSections)) {
            return;
        }
        boolean parentTransitioned = !lastSections.isEmpty()
                && view.isAttachedToWindow() && view.isLaidOut();
        if (parentTransitioned) {
            LayoutBoundsChoreographer.beginHeightTransition(view);
        }
        lastSections = List.copyOf(sections);

        ensureSlots(sections.size());
        for (int index = 0; index < slots.size(); index++) {
            DeviceHomeUiState.Section section = index < sections.size()
                    ? sections.get(index)
                    : new DeviceHomeUiState.Section(0, List.of());
            DeviceHomeSectionView slot = slots.get(index);
            slot.bind(section, !parentTransitioned);
            slot.view().setLayoutParams(slotParams());
        }
    }

    void dispose() {
        for (DeviceHomeSectionView slot : slots) {
            slot.dispose();
        }
        lastSections = List.of();
    }

    private void ensureSlots(int required) {
        while (slots.size() < required) {
            DeviceHomeSectionView slot = new DeviceHomeSectionView(context, theme, listener);
            slots.add(slot);
            view.addView(slot.view(), slotParams());
        }
    }

    private LinearLayout.LayoutParams slotParams() {
        LinearLayout.LayoutParams params = DeviceLayouts.matchWrap();
        params.topMargin = theme.dp(DeviceTheme.SPACE_XL);
        return params;
    }
}
