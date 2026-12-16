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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 鸿蒙智慧生活风格「手势控制」专属视图（{@code DeviceCapabilityGroup.CONTROL}）。
 *
 * <p>四段式大厂交互架构：</p>
 * <ol>
 *   <li>顶部横向可滑动胶囊 Tab（敲击两下 / 敲击三下 / 长按 / 短按 / 双按，按能力动态生成）；</li>
 *   <li>中部无边框 3D 佩戴触控区示意图 + 随手势切换的引导说明；</li>
 *   <li>下方仅聚焦当前选中 Tab 的左/右耳动作配置卡片（行尾下拉小三角弹出精简动作菜单）；</li>
 *   <li>底部轻量恢复默认引导卡（二次确认后触发 {@link DeviceAction.ResetControl}）。</li>
 * </ol>
 */
public final class ControlSettingsView implements SettingsSectionView {

    private static final float HERO_SIZE_DP = 204f;
    private static final float TAB_HEIGHT_DP = 38f;
    private static final float SELECT_MENU_MAX_HEIGHT_VP = 280f;

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final SettingsInteractionListener listener;

    private final LinearLayout content;
    private YoComponents components = new YoComponents();
    private final Map<String, String> selectedLabelBySlot = new HashMap<>();

    @Nullable
    private DeviceSettingsUiState latestState;
    @Nullable
    private ControlGestureModel.TabKind activeTab;

    public ControlSettingsView(@NonNull AppCompatActivity activity,
                               @NonNull DeviceTheme theme,
                               @NonNull SettingsInteractionListener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;
        this.content = new LinearLayout(activity);
        this.content.setOrientation(LinearLayout.VERTICAL);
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
        rebuild();
    }

    @Override
    public void destroy() {
        components.close();
        components = new YoComponents();
        content.removeAllViews();
        latestState = null;
    }

    private void rebuild() {
        DeviceSettingsUiState state = latestState;
        if (state == null) {
            return;
        }
        content.removeAllViews();
        components.close();
        components = new YoComponents();

        List<ControlGestureModel.GestureTab> tabs = ControlGestureModel.buildTabs(state);
        if (tabs.isEmpty()) {
            return;
        }
        ControlGestureModel.GestureTab selected = resolveActiveTab(tabs);
        activeTab = selected.kind();

        // 1. 顶部横向可滑动胶囊 Tab 栏
        content.addView(buildTabBar(tabs, selected.kind()), DeviceLayouts.matchWrap());

        // 2. 中部无边框 3D 佩戴触控区示意图 + 引导说明
        content.addView(buildHeroPreview(selected), DeviceLayouts.matchWrap());

        // 3. 下方仅聚焦当前选中手势的左/右耳配置卡片
        content.addView(buildSlotSection(selected, state.interactive()), DeviceLayouts.matchWrap());

        // 4. 底部轻量恢复默认引导卡
        if (ControlGestureModel.hasResetAction(state)) {
            content.addView(buildResetCard(state.interactive()), resetCardParams());
        }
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

    private View buildTabBar(@NonNull List<ControlGestureModel.GestureTab> tabs,
                             @NonNull ControlGestureModel.TabKind current) {
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        int side = DeviceInsets.page(theme);
        scroll.setPadding(side, theme.dp(AppTokens.SPACE_6), side, theme.dp(AppTokens.SPACE_10));

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipToPadding(false);
        row.setClipChildren(false);

        int pillHeight = theme.dp(TAB_HEIGHT_DP);
        int gap = theme.dp(AppTokens.SPACE_10);
        for (int index = 0; index < tabs.size(); index++) {
            ControlGestureModel.GestureTab tab = tabs.get(index);
            boolean selected = tab.kind() == current;
            TextView pill = buildTabPill(tab, selected);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight);
            if (index > 0) {
                lp.setMarginStart(gap);
            }
            row.addView(pill, lp);
        }
        scroll.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private TextView buildTabPill(@NonNull ControlGestureModel.GestureTab tab, boolean selected) {
        TextView pill = theme.text(AppTokens.TEXT_CALLOUT,
                selected ? theme.onBrand : theme.text1,
                selected ? DeviceTheme.Weight.MEDIUM : DeviceTheme.Weight.REGULAR);
        pill.setText(tab.titleRes());
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setPadding(theme.dp(AppTokens.SPACE_20), 0, theme.dp(AppTokens.SPACE_20), 0);
        pill.setBackground(theme.rounded(selected ? theme.brand : theme.card, AppTokens.RADIUS_PILL));
        pill.setElevation(theme.dp(selected ? 3f : 1.5f));
        pill.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(
                selected ? theme.brand : theme.text1, theme.dark ? 0x36 : 0x16));
        pill.setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(
                theme.text1, theme.dark ? 0x20 : 0x0A));
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setOnClickListener(v -> {
            if (activeTab != tab.kind()) {
                activeTab = tab.kind();
                rebuild();
            }
        });
        return pill;
    }

    private View buildHeroPreview(@NonNull ControlGestureModel.GestureTab tab) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int side = DeviceInsets.page(theme);
        box.setPadding(side, theme.dp(AppTokens.SPACE_12), side, theme.dp(AppTokens.SPACE_16));

        int heroPx = theme.dp(HERO_SIZE_DP);
        ImageView preview = new ImageView(activity);
        preview.setImageResource(R.drawable.img_gesture_ear_clip_preview);
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setClipToOutline(true);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.TRANSPARENT);
        preview.setBackground(mask);
        box.addView(preview, new LinearLayout.LayoutParams(heroPx, heroPx));

        TextView hint = theme.text(AppTokens.TEXT_CAPTION_LARGE, theme.text3);
        hint.setText(tab.hintRes());
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = DeviceLayouts.matchWrap();
        hintLp.topMargin = theme.dp(AppTokens.SPACE_14);
        box.addView(hint, hintLp);

        return box;
    }

    private View buildSlotSection(@NonNull ControlGestureModel.GestureTab tab, boolean interactive) {
        LinearLayout section = new LinearLayout(activity);
        section.setOrientation(LinearLayout.VERTICAL);

        TextView header = theme.text(AppTokens.TEXT_SUBHEAD, theme.text3, DeviceTheme.Weight.MEDIUM);
        header.setText(tab.titleRes());
        int side = DeviceInsets.page(theme);
        header.setPadding(side, theme.dp(AppTokens.SPACE_8), side, theme.dp(AppTokens.SPACE_8));
        section.addView(header, DeviceLayouts.matchWrap());

        YoList list = YoList.create(activity).build();
        components.own(list::destroy);

        for (ControlGestureModel.GestureSlot slot : tab.slots()) {
            YoSelect select = buildSlotSelect(slot, interactive);
            list.addItem(
                    ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(slot.labelRes())),
                    ListSuffixSpec.custom(select.getView()));
        }
        section.addView(list.getView(), DeviceLayouts.matchWrap());
        return section;
    }

    @NonNull
    private YoSelect buildSlotSelect(@NonNull ControlGestureModel.GestureSlot slot,
                                     boolean interactive) {
        List<ControlGestureModel.ActionItem> actions = slot.actions();
        String currentLabel = selectedLabelBySlot.get(slot.slotKey());
        String displayValue = currentLabel != null
                ? currentLabel
                : activity.getString(R.string.gesture_value_unset);

        int selectedIndex = -1;
        if (currentLabel != null) {
            for (int index = 0; index < actions.size(); index++) {
                if (currentLabel.equals(actions.get(index).label())) {
                    selectedIndex = index;
                    break;
                }
            }
        }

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
                    selectedLabelBySlot.put(slot.slotKey(), chosen.label());
                    listener.onChoice(slot.capabilityId(), chosen.optionId());
                })
                .build();
        components.own(select::destroy);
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
        }
        return card;
    }

    private void confirmReset() {
        YoDialog.create(activity)
                .setTitle(activity.getString(R.string.gesture_reset_confirm_title))
                .setMessage(activity.getString(R.string.gesture_reset_confirm_message))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel), null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm), () -> {
                            selectedLabelBySlot.clear();
                            listener.onAction(DeviceSettingRow.ActionKind.RESET_CONTROL);
                            rebuild();
                        })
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
