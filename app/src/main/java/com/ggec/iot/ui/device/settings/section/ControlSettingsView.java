package com.ggec.iot.ui.device.settings.section;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceInsets;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.ggec.iot.ui.device.settings.DeviceSettingRow;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiState;
import com.yohu.youi.api.containers.YoList;
import com.yohu.youi.api.containers.list.ListPrefixSpec;
import com.yohu.youi.api.containers.list.ListSuffixSpec;
import com.yohu.youi.api.containers.list.ListTextSpec;
import com.yohu.youi.api.controls.YoSelect;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.theme.YoFonts;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 鸿蒙智慧生活风格「手势控制」专属视图（{@code DeviceCapabilityGroup.CONTROL}）。
 *
 * <p>四段式大厂交互架构，采用持久化分段容器：
 * <ul>
 *   <li>顶部横向胶囊 Tab 栏保持滚动位置，切换时原地执行圆角胶囊填充/描边/阴影平滑变形；</li>
 *   <li>中部 3D 示意图持久挂载，切换手势时轻量脉冲呼应并平滑过渡说明文案；</li>
 *   <li>下方左/右耳动作配置区与恢复默认卡在高度变化时触发 {@link LayoutBoundsChoreographer} 协调兄弟重排。</li>
 * </ul></p>
 */
public final class ControlSettingsView implements SettingsSectionView {

    private static final float HERO_SIZE_DP = 204f;
    private static final float TAB_HEIGHT_DP = 38f;
    private static final float SELECT_MENU_MAX_HEIGHT_VP = 280f;

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final SettingsInteractionListener listener;

    private final LinearLayout content;
    private final HorizontalScrollView tabBarScroll;
    private final LinearLayout tabRow;
    private final Map<ControlGestureModel.TabKind, TextView> tabPills =
            new EnumMap<>(ControlGestureModel.TabKind.class);
    private final ImageView heroPreview;
    private final TextView heroHint;
    private final LinearLayout slotSection;
    private final TextView slotHeader;
    private final LinearLayout slotListHost;
    private final LinearLayout resetCardHost;

    private YoComponents slotComponents = new YoComponents();
    @Nullable
    private DeviceSettingsUiState latestState;
    @Nullable
    private ControlGestureModel.TabKind activeTab;
    private List<ControlGestureModel.TabKind> renderedTabKinds = List.of();
    @Nullable
    private Boolean renderedResetInteractive;

    public ControlSettingsView(@NonNull AppCompatActivity activity,
                               @NonNull DeviceTheme theme,
                               @NonNull SettingsInteractionListener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;

        this.content = new LinearLayout(activity);
        this.content.setOrientation(LinearLayout.VERTICAL);
        this.content.setClipChildren(false);
        this.content.setClipToPadding(false);

        int side = DeviceInsets.page(theme);

        // 1. 顶部横向可滑动胶囊 Tab 栏
        tabBarScroll = new HorizontalScrollView(activity);
        tabBarScroll.setHorizontalScrollBarEnabled(false);
        tabBarScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        tabBarScroll.setClipToPadding(false);
        tabBarScroll.setClipChildren(false);
        tabBarScroll.setPadding(side, theme.dp(AppTokens.SPACE_6), side, theme.dp(AppTokens.SPACE_10));

        tabRow = new LinearLayout(activity);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setClipToPadding(false);
        tabRow.setClipChildren(false);
        tabBarScroll.addView(tabRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(tabBarScroll, DeviceLayouts.matchWrap());

        // 2. 中部无边框 3D 佩戴触控区示意图 + 引导说明
        LinearLayout heroBox = new LinearLayout(activity);
        heroBox.setOrientation(LinearLayout.VERTICAL);
        heroBox.setGravity(Gravity.CENTER_HORIZONTAL);
        heroBox.setPadding(side, theme.dp(AppTokens.SPACE_12), side, theme.dp(AppTokens.SPACE_16));

        int heroPx = theme.dp(HERO_SIZE_DP);
        heroPreview = new ImageView(activity);
        heroPreview.setImageResource(R.drawable.img_gesture_ear_clip_preview);
        heroPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroPreview.setClipToOutline(true);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.TRANSPARENT);
        heroPreview.setBackground(mask);
        heroBox.addView(heroPreview, new LinearLayout.LayoutParams(heroPx, heroPx));

        heroHint = theme.text(AppTokens.TEXT_CAPTION_LARGE, theme.text3);
        heroHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = DeviceLayouts.matchWrap();
        hintLp.topMargin = theme.dp(AppTokens.SPACE_14);
        heroBox.addView(heroHint, hintLp);
        content.addView(heroBox, DeviceLayouts.matchWrap());

        // 3. 下方仅聚焦当前选中手势的左/右耳配置卡片
        slotSection = new LinearLayout(activity);
        slotSection.setOrientation(LinearLayout.VERTICAL);
        slotHeader = theme.text(AppTokens.TEXT_SUBHEAD, theme.text3, DeviceTheme.Weight.MEDIUM);
        slotHeader.setPadding(side, theme.dp(AppTokens.SPACE_8), side, theme.dp(AppTokens.SPACE_8));
        slotSection.addView(slotHeader, DeviceLayouts.matchWrap());

        slotListHost = new LinearLayout(activity);
        slotListHost.setOrientation(LinearLayout.VERTICAL);
        slotSection.addView(slotListHost, DeviceLayouts.matchWrap());
        content.addView(slotSection, DeviceLayouts.matchWrap());

        // 4. 底部轻量恢复默认引导卡宿主
        resetCardHost = new LinearLayout(activity);
        resetCardHost.setOrientation(LinearLayout.VERTICAL);
        resetCardHost.setVisibility(View.GONE);
        content.addView(resetCardHost, resetCardParams());
    }

    @NonNull
    @Override
    public View view() {
        return content;
    }

    @Override
    public void render(@NonNull DeviceSettingsUiState state) {
        if (state.equals(latestState)) {
            return;
        }
        latestState = state;
        applyState(false);
    }

    @Override
    public void destroy() {
        slotComponents.close();
        slotComponents = new YoComponents();
        slotListHost.removeAllViews();
        tabRow.removeAllViews();
        tabPills.clear();
        renderedTabKinds = List.of();
        renderedResetInteractive = null;
        latestState = null;
    }

    private void applyState(boolean fromTabSwitch) {
        DeviceSettingsUiState state = latestState;
        if (state == null) {
            return;
        }
        List<ControlGestureModel.GestureTab> tabs = ControlGestureModel.buildTabs(state);
        if (tabs.isEmpty()) {
            content.setVisibility(View.GONE);
            return;
        }
        content.setVisibility(View.VISIBLE);

        ControlGestureModel.GestureTab selected = resolveActiveTab(tabs);
        activeTab = selected.kind();

        boolean animate = content.isAttachedToWindow() && content.isLaidOut();
        if (animate && (fromTabSwitch || !renderedTabKinds.isEmpty())) {
            LayoutBoundsChoreographer.beginHeightTransition(content, heroPreview);
        }

        renderTabBar(tabs, selected.kind(), animate);
        renderHeroPreview(selected, fromTabSwitch && animate);
        renderSlotSection(selected, state.interactive());
        renderResetSection(ControlGestureModel.hasResetAction(state), state.interactive());
    }

    @NonNull
    private ControlGestureModel.GestureTab resolveActiveTab(
            @NonNull List<ControlGestureModel.GestureTab> tabs) {
        if (activeTab != null) {
            for (ControlGestureModel.GestureTab tab : tabs) {
                if (tab.kind() == activeTab) {
                    return tab;
                }
            }
        }
        return tabs.get(0);
    }

    private void renderTabBar(@NonNull List<ControlGestureModel.GestureTab> tabs,
                              @NonNull ControlGestureModel.TabKind current,
                              boolean animate) {
        List<ControlGestureModel.TabKind> kinds = new ArrayList<>(tabs.size());
        for (ControlGestureModel.GestureTab tab : tabs) {
            kinds.add(tab.kind());
        }
        if (!kinds.equals(renderedTabKinds)) {
            renderedTabKinds = List.copyOf(kinds);
            tabRow.removeAllViews();
            tabPills.clear();

            int pillHeight = theme.dp(TAB_HEIGHT_DP);
            int gap = theme.dp(AppTokens.SPACE_10);
            for (int index = 0; index < tabs.size(); index++) {
                ControlGestureModel.GestureTab tab = tabs.get(index);
                TextView pill = buildTabPill(tab);
                tabPills.put(tab.kind(), pill);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight);
                if (index > 0) {
                    lp.setMarginStart(gap);
                }
                tabRow.addView(pill, lp);
            }
        }

        for (ControlGestureModel.GestureTab tab : tabs) {
            TextView pill = tabPills.get(tab.kind());
            if (pill != null) {
                applyTabPillLook(pill, tab.kind() == current, animate);
            }
        }
        TextView selectedPill = tabPills.get(current);
        if (selectedPill != null && animate) {
            tabBarScroll.post(() -> scrollPillIntoView(selectedPill));
        }
    }

    private TextView buildTabPill(@NonNull ControlGestureModel.GestureTab tab) {
        TextView pill = theme.text(AppTokens.TEXT_CALLOUT, theme.text1, DeviceTheme.Weight.REGULAR);
        pill.setText(tab.titleRes());
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setPadding(theme.dp(AppTokens.SPACE_20), 0, theme.dp(AppTokens.SPACE_20), 0);
        pill.setClickable(true);
        pill.setFocusable(true);
        AppMotion.attachPressFeedback(pill, AppTokens.PRESS_SCALE_PILL);
        pill.setOnClickListener(v -> {
            if (activeTab != tab.kind()) {
                activeTab = tab.kind();
                applyState(true);
            }
        });
        return pill;
    }

    private void applyTabPillLook(@NonNull TextView pill, boolean selected, boolean animate) {
        if (selected) {
            YoFonts.applyMedium(pill);
        } else {
            YoFonts.applyRegular(pill);
        }
        AppMotion.animateTextColor(pill, selected ? theme.onBrand : theme.text1,
                animate ? AppTokens.DURATION_EDGE : 0L);

        int spot = ColorUtils.setAlphaComponent(
                selected ? theme.brand : theme.text1, theme.dark ? 0x36 : 0x16);
        int ambient = ColorUtils.setAlphaComponent(
                theme.text1, theme.dark ? 0x20 : 0x0A);
        SurfaceEdgeSpec spec = SurfaceEdgeSpec.rounded(
                selected ? theme.brand : theme.card,
                0,
                0f,
                theme.base.dpf(AppTokens.RADIUS_PILL),
                theme.base.dpf(selected ? 3f : 1.5f))
                .withShadows(spot, ambient);
        SurfaceEdgeAnimator.apply(pill, spec, animate);
    }

    private void scrollPillIntoView(@NonNull View pill) {
        int scrollX = tabBarScroll.getScrollX();
        int width = tabBarScroll.getWidth();
        int pad = DeviceInsets.page(theme);
        int left = pill.getLeft() - pad;
        int right = pill.getRight() + pad;
        if (left < scrollX) {
            tabBarScroll.smoothScrollTo(Math.max(0, left), 0);
        } else if (right > scrollX + width) {
            tabBarScroll.smoothScrollTo(Math.max(0, right - width), 0);
        }
    }

    private void renderHeroPreview(@NonNull ControlGestureModel.GestureTab tab, boolean pulse) {
        heroHint.setText(tab.hintRes());
        if (pulse) {
            heroPreview.animate().cancel();
            heroPreview.setScaleX(0.96f);
            heroPreview.setScaleY(0.96f);
            heroPreview.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(AppTokens.DURATION_NORMAL)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .start();
        }
    }

    private void renderSlotSection(@NonNull ControlGestureModel.GestureTab tab, boolean interactive) {
        slotHeader.setText(tab.titleRes());
        slotListHost.removeAllViews();
        slotComponents.close();
        slotComponents = new YoComponents();

        YoList list = YoList.create(activity).build();
        slotComponents.own(list::destroy);

        for (ControlGestureModel.GestureSlot slot : tab.slots()) {
            YoSelect select = buildSlotSelect(slot, interactive);
            list.addItem(
                    ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(slot.labelRes())),
                    ListSuffixSpec.custom(select.getView()));
        }
        slotListHost.addView(list.getView(), DeviceLayouts.matchWrap());
    }

    private void renderResetSection(boolean visible, boolean interactive) {
        if (!visible) {
            resetCardHost.setVisibility(View.GONE);
            return;
        }
        resetCardHost.setVisibility(View.VISIBLE);
        if (renderedResetInteractive != null && renderedResetInteractive == interactive
                && resetCardHost.getChildCount() > 0) {
            return;
        }
        renderedResetInteractive = interactive;
        resetCardHost.removeAllViews();
        resetCardHost.addView(buildResetCard(interactive), DeviceLayouts.matchWrap());
    }

    @NonNull
    private YoSelect buildSlotSelect(@NonNull ControlGestureModel.GestureSlot slot,
                                     boolean interactive) {
        List<ControlGestureModel.ActionItem> actions = slot.actions();
        int selectedIndex = slot.selectedIndex();
        String displayValue = slot.selectedLabel()
                .orElse(activity.getString(R.string.gesture_value_unset));

        YoSelect.Builder builder = YoSelect.create(activity)
                .setControlSize(YoSelect.ControlSize.SMALL)
                .setValue(displayValue)
                .setMenuAlign(YoSelect.MenuAlignType.END)
                .setAvoidance(YoSelect.AvoidanceMode.AVOID_AROUND_TARGET)
                .setOptionWidth(YoSelect.OptionWidthMode.FIT_CONTENT)
                .setOptionHeight(SELECT_MENU_MAX_HEIGHT_VP)
                .setShowDefaultSelectedIcon(true)
                .setEnabled(interactive);
        for (int index = 0; index < actions.size(); index++) {
            builder.addOption(index, actions.get(index).label());
        }
        if (selectedIndex >= 0) {
            builder.setSelected(selectedIndex);
        }
        YoSelect select = builder
                .setOnSelectListener((index, text, itemId) -> {
                    if (index < 0 || index >= actions.size()) {
                        return;
                    }
                    ControlGestureModel.ActionItem chosen = actions.get(index);
                    listener.onChoice(slot.capabilityId(), chosen.optionId());
                })
                .build();
        slotComponents.own(select::destroy);
        return select;
    }

    private View buildResetCard(boolean interactive) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_14),
                theme.dp(AppTokens.SPACE_16), theme.dp(AppTokens.SPACE_14));
        card.setBackground(theme.rounded(theme.fill, AppTokens.RADIUS_MD));

        TextView prompt = theme.text(AppTokens.TEXT_SUBHEAD, theme.text2);
        prompt.setText(R.string.gesture_reset_prompt);
        card.addView(prompt, DeviceLayouts.matchWrap());

        TextView action = theme.text(AppTokens.TEXT_CALLOUT,
                interactive ? theme.brand : theme.text3, DeviceTheme.Weight.MEDIUM);
        action.setText(R.string.gesture_reset_action);
        LinearLayout.LayoutParams actionLp = DeviceLayouts.matchWrap();
        actionLp.topMargin = theme.dp(AppTokens.SPACE_6);
        card.addView(action, actionLp);

        if (interactive) {
            card.setForeground(theme.pressable(AppTokens.RADIUS_MD));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> confirmReset());
            AppMotion.attachPressFeedback(card, AppTokens.PRESS_SCALE_CARD);
        }
        return card;
    }

    private void confirmReset() {
        YoDialog.create(activity)
                .setTitle(activity.getString(R.string.gesture_reset_confirm_title))
                .setMessage(activity.getString(R.string.gesture_reset_confirm_message))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel), null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm),
                                () -> listener.onAction(DeviceSettingRow.ActionKind.RESET_CONTROL))
                )
                .show();
    }

    private LinearLayout.LayoutParams resetCardParams() {
        LinearLayout.LayoutParams lp = DeviceLayouts.matchWrap();
        int side = DeviceInsets.page(theme);
        lp.setMarginStart(side);
        lp.setMarginEnd(side);
        lp.topMargin = theme.dp(AppTokens.SPACE_20);
        return lp;
    }
}
