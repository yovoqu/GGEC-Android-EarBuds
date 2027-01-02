package com.ggec.iot.ui.ai.agent;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppLayouts;
import com.ggec.iot.ui.design.AppSectionHeader;
import com.ggec.iot.ui.design.AppTokens;
import com.yohu.youi.api.controls.YoSegmentButton;
import com.yohu.youi.api.controls.YoSwitch;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * GGEC Bot 主动陪伴配置卡（完全设备无关）：
 * 承载 4 档主动灵敏度、免打扰时段、4 大帮助领域开关与 4 种触达渠道开关。
 */
final class CompanionSettingsCard {

    interface Listener {
        void onSelectSensitivity(@NonNull AiCompanionPreferences.Sensitivity sensitivity);

        void onToggleQuietHours(boolean enabled);

        void onToggleHelpDomain(@NonNull AiCompanionPreferences.HelpDomain domain, boolean enabled);

        void onToggleDeliveryChannel(@NonNull AiCompanionPreferences.DeliveryChannel channel, boolean enabled);
    }

    private final Context context;
    private final AiTheme theme;
    private final YoComponents components;
    private final Listener listener;
    private final LinearLayout view;
    private final FrameLayout sensitivitySlot;
    private final LinearLayout detailContainer;
    private final YoSwitch quietHoursSwitch;
    private final Map<AiCompanionPreferences.HelpDomain, YoSwitch> domainSwitches =
            new EnumMap<>(AiCompanionPreferences.HelpDomain.class);
    private final Map<AiCompanionPreferences.DeliveryChannel, YoSwitch> channelSwitches =
            new EnumMap<>(AiCompanionPreferences.DeliveryChannel.class);

    @Nullable
    private YoSegmentButton sensitivitySegment;
    @Nullable
    private List<AiAgentSettingsUiState.SensitivityOption> currentSensitivityOptions;
    private boolean bindingSensitivity;
    private boolean bindingSwitches;

    CompanionSettingsCard(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @NonNull YoComponents components,
            @NonNull Listener listener) {
        this.context = Objects.requireNonNull(context, "context");
        this.theme = Objects.requireNonNull(theme, "theme");
        this.components = Objects.requireNonNull(components, "components");
        this.listener = Objects.requireNonNull(listener, "listener");

        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setClipChildren(false);
        view.setClipToPadding(false);

        view.addView(AppSectionHeader.titleOnly(theme.base, context,
                context.getString(R.string.ai_settings_companion_section)), AppLayouts.matchWrap());

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(theme.roundedStroke(
                theme.cardElevated, AppTokens.RADIUS_LG, theme.cardStroke, 1f));
        card.setElevation(theme.dp(1f));

        // 1. 主动灵敏度（4 档分段）
        LinearLayout sensitivityBlock = new LinearLayout(context);
        sensitivityBlock.setOrientation(LinearLayout.VERTICAL);
        sensitivityBlock.setClipChildren(false);
        sensitivityBlock.setClipToPadding(false);
        sensitivityBlock.setPadding(theme.dp(16f), theme.dp(16f), theme.dp(16f), theme.dp(16f));

        TextView sensitivityTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        sensitivityTitle.setText(R.string.ai_settings_companion_sensitivity);
        sensitivityBlock.addView(sensitivityTitle, AppLayouts.matchWrap());

        TextView subtitle = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
        subtitle.setText(R.string.ai_settings_companion_subtitle);
        LinearLayout.LayoutParams subtitleLp = AppLayouts.matchWrap();
        subtitleLp.topMargin = theme.dp(4f);
        sensitivityBlock.addView(subtitle, subtitleLp);

        sensitivitySlot = new FrameLayout(context);
        sensitivitySlot.setClipChildren(false);
        sensitivitySlot.setClipToPadding(false);
        LinearLayout.LayoutParams sensitivitySlotLp = AppLayouts.matchWrap();
        sensitivitySlotLp.topMargin = theme.dp(12f);
        sensitivityBlock.addView(sensitivitySlot, sensitivitySlotLp);
        card.addView(sensitivityBlock, AppLayouts.matchWrap());

        // 以下明细受「主动灵敏度 != OFF」统一联动视觉权重与可用状态
        detailContainer = new LinearLayout(context);
        detailContainer.setOrientation(LinearLayout.VERTICAL);
        detailContainer.setClipChildren(false);
        detailContainer.setClipToPadding(false);

        // 2. 免打扰时段 23:00–07:00
        detailContainer.addView(createDivider(), dividerLayoutParams());
        quietHoursSwitch = addToggleRow(
                detailContainer,
                R.string.ai_settings_companion_quiet_hours,
                R.string.ai_settings_companion_quiet_hours_desc,
                checked -> listener.onToggleQuietHours(checked));

        // 3. 4 大帮助场景开关
        detailContainer.addView(createDivider(), dividerLayoutParams());
        detailContainer.addView(createSubSectionLabel(R.string.ai_settings_companion_domains_section),
                AppLayouts.matchWrap());
        addDomainRow(detailContainer, AiCompanionPreferences.HelpDomain.SAFETY_ERROR,
                R.string.ai_settings_companion_domain_safety);
        addDomainRow(detailContainer, AiCompanionPreferences.HelpDomain.ENVIRONMENT_OBJECT,
                R.string.ai_settings_companion_domain_environment);
        addDomainRow(detailContainer, AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY,
                R.string.ai_settings_companion_domain_life);
        addDomainRow(detailContainer, AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION,
                R.string.ai_settings_companion_domain_emotional);

        // 4. 4 种主动触达渠道开关
        detailContainer.addView(createDivider(), dividerLayoutParams());
        detailContainer.addView(createSubSectionLabel(R.string.ai_settings_companion_channels_section),
                AppLayouts.matchWrap());
        addChannelRow(detailContainer, AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER,
                R.string.ai_settings_companion_channel_voice);
        addChannelRow(detailContainer, AiCompanionPreferences.DeliveryChannel.CHAT_TIMELINE_CARD,
                R.string.ai_settings_companion_channel_timeline);
        addChannelRow(detailContainer, AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE,
                R.string.ai_settings_companion_channel_orb);
        addChannelRow(detailContainer, AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION,
                R.string.ai_settings_companion_channel_notification);

        card.addView(detailContainer, AppLayouts.matchWrap());

        LinearLayout.LayoutParams cardLp = AppLayouts.matchWrap();
        cardLp.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        cardLp.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        view.addView(card, cardLp);

        View tail = new View(context);
        tail.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(AiTheme.SPACE_L)));
        view.addView(tail);
    }

    @NonNull
    View view() {
        return view;
    }

    void bind(@NonNull AiAgentSettingsUiState.Companion companion) {
        Objects.requireNonNull(companion, "companion");
        bindSensitivitySegment(companion.sensitivityOptions());

        boolean controlsEnabled = companion.controlsEnabled();
        detailContainer.setAlpha(controlsEnabled ? 1f : 0.48f);

        bindingSwitches = true;
        try {
            syncSwitch(quietHoursSwitch, companion.quietHoursEnabled(), controlsEnabled);
            for (AiAgentSettingsUiState.DomainToggle item : companion.helpDomains()) {
                YoSwitch sw = domainSwitches.get(item.domain());
                if (sw != null) {
                    syncSwitch(sw, item.enabled(), controlsEnabled);
                }
            }
            for (AiAgentSettingsUiState.ChannelToggle item : companion.deliveryChannels()) {
                YoSwitch sw = channelSwitches.get(item.channel());
                if (sw != null) {
                    syncSwitch(sw, item.enabled(), controlsEnabled);
                }
            }
        } finally {
            bindingSwitches = false;
        }
    }

    private void bindSensitivitySegment(@NonNull List<AiAgentSettingsUiState.SensitivityOption> options) {
        currentSensitivityOptions = options;
        if (options.isEmpty()) {
            return;
        }
        int selectedIndex = 0;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).selected()) {
                selectedIndex = i;
                break;
            }
        }
        if (sensitivitySegment == null) {
            YoSegmentButton.Builder builder = YoSegmentButton.create(context)
                    .setType(YoSegmentButton.SegmentType.SINGLE_CHOICE)
                    .setSize(YoSegmentButton.Size.MEDIUM)
                    .setLayoutMode(YoSegmentButton.LayoutMode.DISTRIBUTE);
            for (int i = 0; i < options.size(); i++) {
                builder.addSegment(i, context.getString(options.get(i).labelRes()));
            }
            sensitivitySegment = builder.setSelectedIndex(selectedIndex)
                    .setOnSelectionChangeListener(index -> {
                        if (bindingSensitivity) {
                            return;
                        }
                        List<AiAgentSettingsUiState.SensitivityOption> opts = currentSensitivityOptions;
                        if (opts != null && index >= 0 && index < opts.size()) {
                            listener.onSelectSensitivity(opts.get(index).value());
                        }
                    })
                    .build();
            components.own(sensitivitySegment::destroy);
            sensitivitySlot.addView(sensitivitySegment.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        if (sensitivitySegment.getSelectedIndex() != selectedIndex) {
            bindingSensitivity = true;
            try {
                sensitivitySegment.setSelectedIndex(selectedIndex);
            } finally {
                bindingSensitivity = false;
            }
        }
    }

    private void addDomainRow(
            @NonNull LinearLayout parent,
            @NonNull AiCompanionPreferences.HelpDomain domain,
            @StringRes int labelRes) {
        YoSwitch sw = addToggleRow(parent, labelRes, 0,
                checked -> listener.onToggleHelpDomain(domain, checked));
        domainSwitches.put(domain, sw);
    }

    private void addChannelRow(
            @NonNull LinearLayout parent,
            @NonNull AiCompanionPreferences.DeliveryChannel channel,
            @StringRes int labelRes) {
        YoSwitch sw = addToggleRow(parent, labelRes, 0,
                checked -> listener.onToggleDeliveryChannel(channel, checked));
        channelSwitches.put(channel, sw);
    }

    @NonNull
    private YoSwitch addToggleRow(
            @NonNull LinearLayout parent,
            @StringRes int titleRes,
            @StringRes int descRes,
            @NonNull ToggleCallback callback) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(16f), theme.dp(12f), theme.dp(16f), theme.dp(12f));

        LinearLayout textColumn = new LinearLayout(context);
        textColumn.setOrientation(LinearLayout.VERTICAL);

        TextView title = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.REGULAR);
        title.setText(titleRes);
        textColumn.addView(title, AppLayouts.matchWrap());

        if (descRes != 0) {
            TextView desc = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
            desc.setText(descRes);
            LinearLayout.LayoutParams descLp = AppLayouts.matchWrap();
            descLp.topMargin = theme.dp(2f);
            textColumn.addView(desc, descLp);
        }

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.setMarginEnd(theme.dp(12f));
        row.addView(textColumn, colLp);

        YoSwitch sw = YoSwitch.create(context)
                .setChecked(true)
                .setOnCheckedChangeListener(checked -> {
                    if (!bindingSwitches) {
                        callback.onChanged(checked);
                    }
                })
                .build();
        components.own(sw::destroy);
        row.addView(sw.getView(), AppLayouts.wrapWrap());
        parent.addView(row, AppLayouts.matchWrap());
        return sw;
    }

    @NonNull
    private TextView createSubSectionLabel(@StringRes int labelRes) {
        TextView label = theme.text(AppTokens.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
        label.setText(labelRes);
        label.setPadding(theme.dp(16f), theme.dp(14f), theme.dp(16f), theme.dp(4f));
        return label;
    }

    @NonNull
    private View createDivider() {
        View divider = new View(context);
        divider.setBackgroundColor(theme.divider);
        return divider;
    }

    @NonNull
    private LinearLayout.LayoutParams dividerLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f)));
        lp.leftMargin = theme.dp(16f);
        lp.rightMargin = theme.dp(16f);
        return lp;
    }

    private static void syncSwitch(@NonNull YoSwitch sw, boolean checked, boolean enabled) {
        if (sw.isChecked() != checked) {
            sw.setChecked(checked);
        }
        sw.setEnabled(enabled);
    }

    @FunctionalInterface
    private interface ToggleCallback {
        void onChanged(boolean checked);
    }
}
