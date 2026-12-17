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
 * 定制组件：首页正文五个大标题版块（设备连接中心 / 声音 / 交互 / 佩戴 / 更多）。
 * 固定 5 个 {@link DeviceHomeSectionView} 槽位，空版块整块隐藏；版块间距由槽位上外边距给出。
 */
final class DeviceHomeSectionsView {

    private static final int SLOT_COUNT = 6;

    private final DeviceTheme theme;
    private final LinearLayout view;
    private final List<DeviceHomeSectionView> slots = new ArrayList<>(SLOT_COUNT);
    private List<DeviceHomeUiState.Section> lastSections = List.of();

    DeviceHomeSectionsView(@NonNull Context context, @NonNull DeviceTheme theme,
                           @NonNull DeviceHomePage.Listener listener) {
        this.theme = theme;
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        for (int index = 0; index < SLOT_COUNT; index++) {
            DeviceHomeSectionView slot = new DeviceHomeSectionView(context, theme, listener);
            slots.add(slot);
            view.addView(slot.view(), slotParams(index));
        }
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
        if (!lastSections.isEmpty() && view.isAttachedToWindow() && view.isLaidOut()) {
            LayoutBoundsChoreographer.beginHeightTransition(view);
        }
        lastSections = List.copyOf(sections);

        boolean previousVisible = false;
        for (int index = 0; index < slots.size(); index++) {
            DeviceHomeUiState.Section section = index < sections.size()
                    ? sections.get(index)
                    : new DeviceHomeUiState.Section(0, List.of());
            DeviceHomeSectionView slot = slots.get(index);
            slot.bind(section);
            boolean visible = !section.cards().isEmpty();
            // 无标题版块紧接上一版块，只留半个间距；有标题的版块保留原间距。
            LinearLayout.LayoutParams params = slotParams(index);
            if (previousVisible) {
                params.topMargin = section.hasTitle()
                        ? theme.dp(DeviceTheme.SPACE_XL)
                        : theme.dp(DeviceTheme.SPACE_M);
            }
            slot.view().setLayoutParams(params);
            previousVisible = previousVisible || visible;
        }
    }

    void dispose() {
        for (DeviceHomeSectionView slot : slots) {
            slot.dispose();
        }
        lastSections = List.of();
    }

    private LinearLayout.LayoutParams slotParams(int index) {
        LinearLayout.LayoutParams params = DeviceLayouts.matchWrap();
        params.topMargin = theme.dp(index == 0 ? DeviceTheme.SPACE_L : DeviceTheme.SPACE_XL);
        return params;
    }
}
