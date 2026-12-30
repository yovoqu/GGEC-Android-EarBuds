package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppLayouts;
import com.ggec.iot.ui.design.AppSectionHeader;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.yohu.youi.api.controls.YoSegmentButton;
import com.yohu.youi.api.controls.YoSelect;
import com.yohu.youi.api.controls.YoSwitch;
import com.yohu.youi.api.platform.YoSystemBar;

import java.util.List;

/**
 * AI 对话页视图（纯响应声明式 UI：状态快照 → 分区投影）：
 * <ol>
 *   <li><b>GGEC Bot 主卡</b>：品牌光球 + 标题「GGEC Bot」+ 卡片内模型下拉切换（ChatGPT / Qwen）+ 通栏「进入 AI 对话」主按钮；</li>
 *   <li><b>设备控制分区</b>：声明式按需渲染——仅当 {@code state.deviceControl() != null}（如已连接支持 AI 开关的 AI 吊坠）时展示「AI 开关」；</li>
 *   <li><b>通话体验分区</b>：全宽「交流模式」分段控件（全双工 / 半双工）与「气泡显示用户消息」开关；</li>
 *   <li><b>模型与服务分区</b>：简洁「AI 模型配置」入口。</li>
 * </ol>
 */
final class AiVoiceModelSelectScreen {

    interface Listener {
        void onBack();

        void onOpenSettings();

        void onToggleAi(boolean enabled);

        void onToggleShowUserBubble(boolean enabled);

        void onSelectVoiceModel(@NonNull String modelId);

        void onSelectMessageTiming(@NonNull String timingId);

        void onSelectDefaultDuplex(@NonNull String duplexId);

        void onSelectProcessDisplayMode(@NonNull String modeId);

        void onEnterAiChat();
    }

    private static final float HERO_ORB_DP = 44f;
    private static final float CTA_HEIGHT_DP = 50f;

    private final Context context;
    private final AiTheme theme;
    private final YoComponents components;
    private final Listener listener;
    private final LinearLayout root;
    private final LinearLayout column;

    // Hero card: model selector inside GGEC Bot card
    private final YoSelect modelSelect;

    // Declarative "设备控制" section (only visible when state.deviceControl() != null)
    private final LinearLayout deviceControlSection;
    private final YoSwitch aiSwitch;

    // Experience card views
    private final FrameLayout timingSlot;
    private final TextView timingDescView;
    private final FrameLayout duplexSlot;
    private final FrameLayout processDisplaySlot;
    private final TextView processDisplayDescView;
    private final YoSwitch userBubbleSwitch;

    @Nullable
    private YoSegmentButton timingSegment;
    @Nullable
    private YoSegmentButton duplexSegment;
    @Nullable
    private YoSegmentButton processDisplaySegment;
    @Nullable
    private List<AiVoiceModelSelectUiState.VoiceOption> currentVoiceOptions;
    @Nullable
    private List<AiVoiceModelSelectUiState.TimingOption> currentTimingOptions;
    @Nullable
    private List<AiVoiceModelSelectUiState.DuplexOption> currentDuplexOptions;
    @Nullable
    private List<AiVoiceModelSelectUiState.ProcessDisplayOption> currentProcessDisplayOptions;
    private String lastVoiceOptionsSignature = "";
    private int lastVoiceSelectedId = -1;
    private String lastVoiceValue = "";
    private int lastVoiceIconRes;
    private int renderedTimingDescRes;
    private int renderedProcessDisplayDescRes;
    @Nullable
    private Boolean renderedDeviceControlVisible;
    @Nullable
    private Boolean renderedAiEnabled;
    @Nullable
    private Boolean renderedShowUserBubble;
    private boolean bindingSwitch;
    private boolean bindingTiming;
    private boolean bindingDuplex;
    private boolean bindingProcessDisplay;
    private boolean updatingModelSelect;

    AiVoiceModelSelectScreen(@NonNull Context context,
                             @NonNull AiTheme theme,
                             @NonNull YoComponents components,
                             @NonNull Listener listener) {
        this.context = context;
        this.theme = theme;
        this.components = components;
        this.listener = listener;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(theme.base.gradientVertical(theme.aiAmbientTop, theme.page, 0f));

        LinearLayout headerBlock = new LinearLayout(context);
        headerBlock.setOrientation(LinearLayout.VERTICAL);
        headerBlock.addView(buildHeader(listener), AppLayouts.matchWrap());
        View headerHairline = ScrollEdgeController.createHairline(theme.base);
        headerBlock.addView(headerHairline);
        root.addView(headerBlock, AppLayouts.matchWrap());

        NestedScrollView scroll = new NestedScrollView(context);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        ScrollEdgeController.attach(scroll, headerBlock, headerHairline, 0f);

        // ============================================================
        // 1. GGEC Bot Hero Card (Orb + Title + Model Select + CTA)
        // ============================================================
        LinearLayout heroCard = new LinearLayout(context);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setClipChildren(false);
        heroCard.setClipToPadding(false);
        heroCard.setPadding(theme.dp(18f), theme.dp(18f), theme.dp(18f), theme.dp(18f));
        int heroTopTint = ColorUtils.blendARGB(
                theme.cardElevated, theme.aiGlowMid, theme.dark ? 0.16f : 0.07f);
        heroCard.setBackground(theme.gradientStroke(
                heroTopTint, theme.cardElevated, AppTokens.RADIUS_XL, theme.cardStroke, 1f));
        heroCard.setElevation(theme.dp(2f));

        LinearLayout heroTop = new LinearLayout(context);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        heroTop.setClipChildren(false);
        heroTop.setClipToPadding(false);

        FrameLayout orb = new FrameLayout(context);
        orb.setBackground(theme.gradient(theme.brand, theme.aiGlowMid, HERO_ORB_DP / 2f));
        ImageView orbIcon = theme.icon(R.drawable.ic_lucide_ai, theme.onBrand);
        orb.addView(orbIcon, new FrameLayout.LayoutParams(
                theme.dp(22f), theme.dp(22f), Gravity.CENTER));
        heroTop.addView(orb, new LinearLayout.LayoutParams(
                theme.dp(HERO_ORB_DP), theme.dp(HERO_ORB_DP)));

        TextView heroTitle = theme.text(AiTheme.TEXT_TITLE, theme.text1, AiTheme.Weight.MEDIUM);
        heroTitle.setText(R.string.ai_chat_hero_title);
        heroTitle.setSingleLine(true);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams heroTitleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        heroTitleLp.setMarginStart(theme.dp(12f));
        heroTitleLp.setMarginEnd(theme.dp(10f));
        heroTop.addView(heroTitle, heroTitleLp);

        modelSelect = YoSelect.create(context)
                .setControlSize(YoSelect.ControlSize.SMALL)
                .setArrowPosition(YoSelect.ArrowPosition.END)
                .setShowDefaultSelectedIcon(true)
                .setOnSelectListener((id, label, position) -> {
                    if (updatingModelSelect) {
                        return;
                    }
                    List<AiVoiceModelSelectUiState.VoiceOption> options = currentVoiceOptions;
                    if (options != null && id >= 0 && id < options.size()) {
                        listener.onSelectVoiceModel(options.get(id).id());
                    }
                })
                .build();
        components.own(modelSelect::destroy);
        heroTop.addView(modelSelect.getView(), AppLayouts.wrapWrap());
        heroCard.addView(heroTop, AppLayouts.matchWrap());

        // Primary CTA button (always ready inside GGEC Bot card)
        LinearLayout ctaButton = new LinearLayout(context);
        ctaButton.setOrientation(LinearLayout.HORIZONTAL);
        ctaButton.setGravity(Gravity.CENTER);
        ctaButton.setMinimumHeight(theme.dp(CTA_HEIGHT_DP));
        ctaButton.setPadding(theme.dp(18f), theme.dp(12f), theme.dp(18f), theme.dp(12f));
        ctaButton.setBackground(theme.pressable(
                theme.gradient(theme.brand, theme.aiGlowMid, CTA_HEIGHT_DP / 2f),
                CTA_HEIGHT_DP / 2f));
        ctaButton.setClickable(true);
        ctaButton.setFocusable(true);
        ctaButton.setOnClickListener(v -> listener.onEnterAiChat());
        AppMotion.attachPressFeedback(ctaButton, AppTokens.PRESS_SCALE_CARD);

        ImageView ctaIcon = theme.icon(R.drawable.ic_ai_call_entry, theme.onBrand);
        ctaButton.addView(ctaIcon, new LinearLayout.LayoutParams(theme.dp(18f), theme.dp(18f)));

        TextView ctaText = theme.text(AiTheme.TEXT_BODY, theme.onBrand, AiTheme.Weight.MEDIUM);
        ctaText.setText(R.string.ai_model_select_enter_chat);
        LinearLayout.LayoutParams ctaTextLp = AppLayouts.wrapWrap();
        ctaTextLp.setMarginStart(theme.dp(8f));
        ctaButton.addView(ctaText, ctaTextLp);

        LinearLayout.LayoutParams ctaBtnLp = AppLayouts.matchWrap();
        ctaBtnLp.topMargin = theme.dp(18f);
        heroCard.addView(ctaButton, ctaBtnLp);

        addCard(heroCard, AiTheme.SPACE_M);

        // ============================================================
        // 2. Device Control Section (Declaratively mounted when supported)
        // ============================================================
        deviceControlSection = new LinearLayout(context);
        deviceControlSection.setOrientation(LinearLayout.VERTICAL);
        deviceControlSection.setVisibility(View.GONE);
        deviceControlSection.addView(AppSectionHeader.titleOnly(theme.base, context,
                context.getString(R.string.ai_chat_section_device_control)), AppLayouts.matchWrap());

        LinearLayout deviceControlCard = createSurfaceCard();
        LinearLayout aiSwitchRow = new LinearLayout(context);
        aiSwitchRow.setOrientation(LinearLayout.HORIZONTAL);
        aiSwitchRow.setGravity(Gravity.CENTER_VERTICAL);
        aiSwitchRow.setPadding(theme.dp(16f), theme.dp(14f), theme.dp(16f), theme.dp(14f));

        LinearLayout aiSwitchTextCol = new LinearLayout(context);
        aiSwitchTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams aiSwitchTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aiSwitchTextLp.setMarginEnd(theme.dp(12f));

        TextView aiSwitchTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        aiSwitchTitle.setText(R.string.ai_model_select_switch_title);
        aiSwitchTextCol.addView(aiSwitchTitle, AppLayouts.matchWrap());

        TextView aiSwitchSub = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        aiSwitchSub.setText(R.string.ai_model_select_switch_subtitle);
        LinearLayout.LayoutParams aiSwitchSubLp = AppLayouts.matchWrap();
        aiSwitchSubLp.topMargin = theme.dp(3f);
        aiSwitchTextCol.addView(aiSwitchSub, aiSwitchSubLp);

        aiSwitchRow.addView(aiSwitchTextCol, aiSwitchTextLp);

        aiSwitch = YoSwitch.create(context)
                .setChecked(true)
                .setOnCheckedChangeListener(checked -> {
                    if (!bindingSwitch) {
                        listener.onToggleAi(checked);
                    }
                })
                .build();
        components.own(aiSwitch::destroy);
        aiSwitchRow.addView(aiSwitch.getView(), AppLayouts.wrapWrap());
        deviceControlCard.addView(aiSwitchRow, AppLayouts.matchWrap());

        LinearLayout.LayoutParams deviceCardLp = AppLayouts.matchWrap();
        deviceCardLp.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        deviceCardLp.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        deviceControlSection.addView(deviceControlCard, deviceCardLp);
        column.addView(deviceControlSection, AppLayouts.matchWrap());

        // ============================================================
        // 3. Experience Settings Card (Message Timing + Duplex + User Bubble)
        // ============================================================
        column.addView(AppSectionHeader.titleOnly(theme.base, context,
                context.getString(R.string.ai_chat_section_experience)), AppLayouts.matchWrap());

        LinearLayout experienceCard = createSurfaceCard();
        experienceCard.setClipChildren(false);
        experienceCard.setClipToPadding(false);

        LinearLayout timingBlock = new LinearLayout(context);
        timingBlock.setOrientation(LinearLayout.VERTICAL);
        timingBlock.setPadding(theme.dp(16f), theme.dp(16f), theme.dp(16f), theme.dp(16f));
        timingBlock.setClipChildren(false);
        timingBlock.setClipToPadding(false);

        TextView timingTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        timingTitle.setText(R.string.ai_settings_voice_message_timing);
        timingBlock.addView(timingTitle, AppLayouts.matchWrap());

        timingDescView = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        timingDescView.setText(R.string.ai_settings_voice_timing_on_touch_desc);
        LinearLayout.LayoutParams timingDescLp = AppLayouts.matchWrap();
        timingDescLp.topMargin = theme.dp(3f);
        timingBlock.addView(timingDescView, timingDescLp);

        timingSlot = new FrameLayout(context);
        timingSlot.setClipChildren(false);
        timingSlot.setClipToPadding(false);
        LinearLayout.LayoutParams timingSlotLp = AppLayouts.matchWrap();
        timingSlotLp.topMargin = theme.dp(12f);
        timingBlock.addView(timingSlot, timingSlotLp);
        experienceCard.addView(timingBlock, AppLayouts.matchWrap());

        View timingDivider = new View(context);
        timingDivider.setBackgroundColor(theme.divider);
        LinearLayout.LayoutParams timingDivLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f)));
        timingDivLp.leftMargin = theme.dp(16f);
        timingDivLp.rightMargin = theme.dp(16f);
        experienceCard.addView(timingDivider, timingDivLp);

        LinearLayout duplexBlock = new LinearLayout(context);
        duplexBlock.setOrientation(LinearLayout.VERTICAL);
        duplexBlock.setPadding(theme.dp(16f), theme.dp(16f), theme.dp(16f), theme.dp(16f));
        duplexBlock.setClipChildren(false);
        duplexBlock.setClipToPadding(false);

        TextView duplexTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        duplexTitle.setText(R.string.ai_settings_voice_communication_mode);
        duplexBlock.addView(duplexTitle, AppLayouts.matchWrap());

        duplexSlot = new FrameLayout(context);
        duplexSlot.setClipChildren(false);
        duplexSlot.setClipToPadding(false);
        LinearLayout.LayoutParams slotLp = AppLayouts.matchWrap();
        slotLp.topMargin = theme.dp(12f);
        duplexBlock.addView(duplexSlot, slotLp);
        experienceCard.addView(duplexBlock, AppLayouts.matchWrap());

        View processDivider = new View(context);
        processDivider.setBackgroundColor(theme.divider);
        LinearLayout.LayoutParams processDivLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f)));
        processDivLp.leftMargin = theme.dp(16f);
        processDivLp.rightMargin = theme.dp(16f);
        experienceCard.addView(processDivider, processDivLp);

        LinearLayout processDisplayBlock = new LinearLayout(context);
        processDisplayBlock.setOrientation(LinearLayout.VERTICAL);
        processDisplayBlock.setPadding(theme.dp(16f), theme.dp(16f), theme.dp(16f), theme.dp(16f));
        processDisplayBlock.setClipChildren(false);
        processDisplayBlock.setClipToPadding(false);

        TextView processTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        processTitle.setText(R.string.ai_settings_voice_process_display);
        processDisplayBlock.addView(processTitle, AppLayouts.matchWrap());

        processDisplayDescView = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        processDisplayDescView.setText(R.string.ai_settings_voice_process_default_desc);
        LinearLayout.LayoutParams processDescLp = AppLayouts.matchWrap();
        processDescLp.topMargin = theme.dp(3f);
        processDisplayBlock.addView(processDisplayDescView, processDescLp);

        processDisplaySlot = new FrameLayout(context);
        processDisplaySlot.setClipChildren(false);
        processDisplaySlot.setClipToPadding(false);
        LinearLayout.LayoutParams processSlotLp = AppLayouts.matchWrap();
        processSlotLp.topMargin = theme.dp(12f);
        processDisplayBlock.addView(processDisplaySlot, processSlotLp);
        experienceCard.addView(processDisplayBlock, AppLayouts.matchWrap());

        View divider = new View(context);
        divider.setBackgroundColor(theme.divider);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f)));
        divLp.leftMargin = theme.dp(16f);
        divLp.rightMargin = theme.dp(16f);
        experienceCard.addView(divider, divLp);

        LinearLayout bubbleRow = new LinearLayout(context);
        bubbleRow.setOrientation(LinearLayout.HORIZONTAL);
        bubbleRow.setGravity(Gravity.CENTER_VERTICAL);
        bubbleRow.setPadding(theme.dp(16f), theme.dp(14f), theme.dp(16f), theme.dp(14f));

        LinearLayout bubbleTextCol = new LinearLayout(context);
        bubbleTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bubbleTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bubbleTextLp.setMarginEnd(theme.dp(12f));

        TextView bubbleTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        bubbleTitle.setText(R.string.ai_settings_voice_bubble_show_user);
        bubbleTextCol.addView(bubbleTitle, AppLayouts.matchWrap());

        TextView bubbleSub = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        bubbleSub.setText(R.string.ai_settings_voice_bubble_show_user_desc);
        LinearLayout.LayoutParams bubbleSubLp = AppLayouts.matchWrap();
        bubbleSubLp.topMargin = theme.dp(3f);
        bubbleTextCol.addView(bubbleSub, bubbleSubLp);

        bubbleRow.addView(bubbleTextCol, bubbleTextLp);

        userBubbleSwitch = YoSwitch.create(context)
                .setChecked(true)
                .setOnCheckedChangeListener(checked -> {
                    if (!bindingSwitch) {
                        listener.onToggleShowUserBubble(checked);
                    }
                })
                .build();
        components.own(userBubbleSwitch::destroy);
        bubbleRow.addView(userBubbleSwitch.getView(), AppLayouts.wrapWrap());
        experienceCard.addView(bubbleRow, AppLayouts.matchWrap());

        addCard(experienceCard, 0f);

        // ============================================================
        // 4. Model & Service Configuration Entry Card (clean title + chevron)
        // ============================================================
        column.addView(AppSectionHeader.titleOnly(theme.base, context,
                context.getString(R.string.ai_chat_section_service)), AppLayouts.matchWrap());

        LinearLayout configCard = new LinearLayout(context);
        configCard.setOrientation(LinearLayout.HORIZONTAL);
        configCard.setGravity(Gravity.CENTER_VERTICAL);
        configCard.setMinimumHeight(theme.dp(AiTheme.ROW_HEIGHT));
        configCard.setPadding(theme.dp(16f), theme.dp(14f), theme.dp(16f), theme.dp(14f));
        configCard.setBackground(theme.pressable(
                theme.roundedStroke(theme.cardElevated, AppTokens.RADIUS_LG, theme.cardStroke, 1f),
                AppTokens.RADIUS_LG));
        configCard.setClickable(true);
        configCard.setFocusable(true);
        configCard.setOnClickListener(v -> listener.onOpenSettings());
        AppMotion.attachPressFeedback(configCard, AppTokens.PRESS_SCALE_CARD);

        TextView configTitle = theme.text(AiTheme.TEXT_BODY, theme.text1, AiTheme.Weight.MEDIUM);
        configTitle.setText(R.string.ai_model_select_model_config_title);
        LinearLayout.LayoutParams configTitleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        configTitleLp.setMarginEnd(theme.dp(8f));
        configCard.addView(configTitle, configTitleLp);

        ImageView chevron = theme.icon(R.drawable.ic_dev_chevron_right, theme.text3);
        configCard.addView(chevron, new LinearLayout.LayoutParams(theme.dp(16f), theme.dp(16f)));

        addCard(configCard, 0f);

        scroll.addView(column, AppLayouts.matchWrap());
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = YoSystemBar.systemBarsAndCutout(insets);
            view.setPadding(0, bars.top, 0, 0);
            scroll.setPadding(0, 0, 0, bars.bottom + theme.dp(AiTheme.SPACE_XL));
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    @NonNull
    View view() {
        return root;
    }

    void render(@NonNull AiVoiceModelSelectUiState state) {
        if (!state.loaded()) {
            return;
        }

        bindModelSelect(state);
        bindDeviceControl(state.deviceControl());
        bindTimingRow(state.messageTimingOptions(), state.messageTimingDescRes());
        bindDuplexRow(state.duplexOptions());
        bindProcessDisplayRow(state.processDisplayOptions(), state.processDisplayDescRes());

        boolean showUserBubble = state.showUserBubbleWithReply();
        if (renderedShowUserBubble == null || renderedShowUserBubble != showUserBubble) {
            renderedShowUserBubble = showUserBubble;
            syncSwitch(userBubbleSwitch, showUserBubble);
        }
    }

    private void bindDeviceControl(@Nullable AiVoiceModelSelectUiState.DeviceControl control) {
        boolean visible = control != null;
        boolean firstRender = renderedDeviceControlVisible == null;
        if (firstRender || renderedDeviceControlVisible != visible) {
            renderedDeviceControlVisible = visible;
            boolean animate = !firstRender && column.isAttachedToWindow() && column.isLaidOut();
            HeightRevealAnimator.setExpanded(deviceControlSection, visible, animate);
        }
        if (control != null) {
            boolean enabled = control.aiEnabled();
            if (renderedAiEnabled == null || renderedAiEnabled != enabled) {
                renderedAiEnabled = enabled;
                syncSwitch(aiSwitch, enabled);
            }
        }
    }

    private void bindModelSelect(@NonNull AiVoiceModelSelectUiState state) {
        List<AiVoiceModelSelectUiState.VoiceOption> options = state.voiceOptions();
        currentVoiceOptions = options;
        String sig = voiceOptionsSignature(options);
        boolean optionsChanged = !sig.equals(lastVoiceOptionsSignature);
        int selectedId = -1;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).current()) {
                selectedId = i;
                break;
            }
        }
        String nextValue = state.activeModelName();
        int nextIconRes = state.activeProviderIconRes();
        updatingModelSelect = true;
        try {
            if (optionsChanged) {
                lastVoiceOptionsSignature = sig;
                modelSelect.clearOptions();
                for (int i = 0; i < options.size(); i++) {
                    AiVoiceModelSelectUiState.VoiceOption option = options.get(i);
                    modelSelect.addOption(i, option.name(), option.iconRes());
                }
            }
            if (optionsChanged || !nextValue.equals(lastVoiceValue)) {
                lastVoiceValue = nextValue;
                modelSelect.setValue(nextValue);
            }
            if (nextIconRes != 0 && (optionsChanged || nextIconRes != lastVoiceIconRes)) {
                lastVoiceIconRes = nextIconRes;
                modelSelect.setIcon(nextIconRes);
            }
            if (optionsChanged || selectedId != lastVoiceSelectedId) {
                lastVoiceSelectedId = selectedId;
                if (selectedId >= 0) {
                    modelSelect.setSelectedItemId(selectedId);
                }
            }
        } finally {
            updatingModelSelect = false;
        }
    }

    private void bindTimingRow(
            @NonNull List<AiVoiceModelSelectUiState.TimingOption> options,
            int descRes) {
        currentTimingOptions = options;
        if (descRes != 0 && descRes != renderedTimingDescRes) {
            renderedTimingDescRes = descRes;
            timingDescView.setText(descRes);
        }
        if (options.isEmpty()) {
            return;
        }
        int targetIndex = selectedTimingIndex(options);
        if (timingSegment == null) {
            YoSegmentButton.Builder builder = YoSegmentButton.create(context)
                    .setType(YoSegmentButton.SegmentType.SINGLE_CHOICE)
                    .setSize(YoSegmentButton.Size.MEDIUM)
                    .setLayoutMode(YoSegmentButton.LayoutMode.DISTRIBUTE);
            for (int i = 0; i < options.size(); i++) {
                builder.addSegment(i, context.getString(options.get(i).labelRes()));
            }
            timingSegment = builder.setSelectedIndex(targetIndex)
                    .setOnSelectionChangeListener(this::dispatchTimingSelection)
                    .build();
            components.own(timingSegment::destroy);
            timingSlot.addView(timingSegment.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        if (timingSegment.getSelectedIndex() != targetIndex) {
            bindingTiming = true;
            try {
                timingSegment.setSelectedIndex(targetIndex);
            } finally {
                bindingTiming = false;
            }
        }
    }

    private void dispatchTimingSelection(int index) {
        if (bindingTiming) {
            return;
        }
        List<AiVoiceModelSelectUiState.TimingOption> options = currentTimingOptions;
        if (options != null && index >= 0 && index < options.size()) {
            listener.onSelectMessageTiming(options.get(index).id());
        }
    }

    private static int selectedTimingIndex(@NonNull List<AiVoiceModelSelectUiState.TimingOption> options) {
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).current()) {
                return i;
            }
        }
        return 0;
    }

    private void bindDuplexRow(@NonNull List<AiVoiceModelSelectUiState.DuplexOption> options) {
        currentDuplexOptions = options;
        if (options.isEmpty()) {
            return;
        }
        int targetIndex = selectedIndex(options);
        if (duplexSegment == null) {
            YoSegmentButton.Builder builder = YoSegmentButton.create(context)
                    .setType(YoSegmentButton.SegmentType.SINGLE_CHOICE)
                    .setSize(YoSegmentButton.Size.MEDIUM)
                    .setLayoutMode(YoSegmentButton.LayoutMode.DISTRIBUTE);
            for (int i = 0; i < options.size(); i++) {
                builder.addSegment(i, context.getString(options.get(i).labelRes()));
            }
            duplexSegment = builder.setSelectedIndex(targetIndex)
                    .setOnSelectionChangeListener(this::dispatchDuplexSelection)
                    .build();
            components.own(duplexSegment::destroy);
            duplexSlot.addView(duplexSegment.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        if (duplexSegment.getSelectedIndex() != targetIndex) {
            bindingDuplex = true;
            try {
                duplexSegment.setSelectedIndex(targetIndex);
            } finally {
                bindingDuplex = false;
            }
        }
    }

    private void dispatchDuplexSelection(int index) {
        if (bindingDuplex) {
            return;
        }
        List<AiVoiceModelSelectUiState.DuplexOption> options = currentDuplexOptions;
        if (options != null && index >= 0 && index < options.size()) {
            listener.onSelectDefaultDuplex(options.get(index).id());
        }
    }

    private static int selectedIndex(@NonNull List<AiVoiceModelSelectUiState.DuplexOption> options) {
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).current()) {
                return i;
            }
        }
        return 0;
    }

    private void bindProcessDisplayRow(
            @NonNull List<AiVoiceModelSelectUiState.ProcessDisplayOption> options,
            int descRes) {
        currentProcessDisplayOptions = options;
        if (descRes != 0 && descRes != renderedProcessDisplayDescRes) {
            renderedProcessDisplayDescRes = descRes;
            processDisplayDescView.setText(descRes);
        }
        if (options.isEmpty()) {
            return;
        }
        int targetIndex = selectedProcessDisplayIndex(options);
        if (processDisplaySegment == null) {
            YoSegmentButton.Builder builder = YoSegmentButton.create(context)
                    .setType(YoSegmentButton.SegmentType.SINGLE_CHOICE)
                    .setSize(YoSegmentButton.Size.MEDIUM)
                    .setLayoutMode(YoSegmentButton.LayoutMode.DISTRIBUTE);
            for (int i = 0; i < options.size(); i++) {
                builder.addSegment(i, context.getString(options.get(i).labelRes()));
            }
            processDisplaySegment = builder.setSelectedIndex(targetIndex)
                    .setOnSelectionChangeListener(this::dispatchProcessDisplaySelection)
                    .build();
            components.own(processDisplaySegment::destroy);
            processDisplaySlot.addView(processDisplaySegment.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        if (processDisplaySegment.getSelectedIndex() != targetIndex) {
            bindingProcessDisplay = true;
            try {
                processDisplaySegment.setSelectedIndex(targetIndex);
            } finally {
                bindingProcessDisplay = false;
            }
        }
    }

    private void dispatchProcessDisplaySelection(int index) {
        if (bindingProcessDisplay) {
            return;
        }
        List<AiVoiceModelSelectUiState.ProcessDisplayOption> options = currentProcessDisplayOptions;
        if (options != null && index >= 0 && index < options.size()) {
            listener.onSelectProcessDisplayMode(options.get(index).id());
        }
    }

    private static int selectedProcessDisplayIndex(
            @NonNull List<AiVoiceModelSelectUiState.ProcessDisplayOption> options) {
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).current()) {
                return i;
            }
        }
        return 0;
    }

    @NonNull
    private static String voiceOptionsSignature(@NonNull List<AiVoiceModelSelectUiState.VoiceOption> options) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            if (i > 0) {
                sb.append('|');
            }
            AiVoiceModelSelectUiState.VoiceOption option = options.get(i);
            sb.append(option.id()).append(':').append(option.name()).append(':').append(option.iconRes());
        }
        return sb.toString();
    }

    private void syncSwitch(@NonNull YoSwitch target, boolean enabled) {
        if (target.isChecked() == enabled) {
            return;
        }
        bindingSwitch = true;
        try {
            target.setChecked(enabled);
        } finally {
            bindingSwitch = false;
        }
    }

    @NonNull
    private LinearLayout createSurfaceCard() {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(theme.roundedStroke(
                theme.cardElevated, AppTokens.RADIUS_LG, theme.cardStroke, 1f));
        return card;
    }

    private void addCard(@NonNull View card, float topMarginDp) {
        LinearLayout.LayoutParams lp = AppLayouts.matchWrap();
        lp.topMargin = theme.dp(topMarginDp);
        lp.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        lp.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        column.addView(card, lp);
    }

    @NonNull
    private View buildHeader(@NonNull Listener listener) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(AiTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_XS),
                theme.dp(AiTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.ai_call_back)
                .onClick(v -> listener.onBack());
        row.addView(back, back.createLinearLayoutParams());

        TextView title = theme.text(AiTheme.TEXT_HEADLINE, theme.text1, AiTheme.Weight.MEDIUM);
        title.setText(R.string.ai_model_select_title);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(AiTheme.SPACE_M));
        row.addView(title, titleParams);

        return row;
    }
}
