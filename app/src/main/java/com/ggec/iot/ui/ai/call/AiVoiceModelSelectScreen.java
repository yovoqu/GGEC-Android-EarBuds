package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiFormat;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppLayouts;
import com.ggec.iot.ui.design.AppSectionHeader;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.yohu.youi.api.containers.YoList;
import com.yohu.youi.api.containers.list.ListPrefixSpec;
import com.yohu.youi.api.containers.list.ListSuffixSpec;
import com.yohu.youi.api.containers.list.ListTextSpec;
import com.yohu.youi.api.controls.YoSwitch;
import com.yohu.youi.api.platform.YoSystemBar;

import java.util.List;

/**
 * 语音对话模型选择页视图：上方展示常驻 AI 开关，打开时展开底部 ChatGPT / Qwen 模型入口，关闭时收回。
 */
final class AiVoiceModelSelectScreen {

    interface Listener {
        void onBack();

        void onOpenSettings();

        void onToggleAi(boolean enabled);

        void onToggleShowUserBubble(boolean enabled);

        void onSelectModel(@NonNull String modelId);
    }

    private final Context context;
    private final AiTheme theme;
    private final Listener listener;
    private final LinearLayout root;
    private final LinearLayout column;
    private final YoList aiSwitchList;
    private final YoSwitch aiSwitch;
    private final YoSwitch userBubbleSwitch;
    private final LinearLayout modelSectionContainer;
    private final YoList list;

    @Nullable
    private List<AiVoiceModelSelectUiState.Option> currentOptions;
    @Nullable
    private String lastSignature;
    @Nullable
    private Boolean renderedAiEnabled;
    @Nullable
    private Boolean renderedShowUserBubble;
    private boolean bindingSwitch;

    AiVoiceModelSelectScreen(@NonNull Context context,
                             @NonNull AiTheme theme,
                             @NonNull YoComponents components,
                             @NonNull Listener listener) {
        this.context = context;
        this.theme = theme;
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

        ScrollEdgeController.attach(scroll, headerBlock, headerHairline, 0f);

        aiSwitch = YoSwitch.create(context)
                .setChecked(true)
                .setOnCheckedChangeListener(checked -> {
                    if (!bindingSwitch) {
                        listener.onToggleAi(checked);
                    }
                })
                .build();
        components.own(aiSwitch::destroy);

        aiSwitchList = YoList.create(context).build();
        components.own(aiSwitchList::destroy);
        aiSwitchList.addItem(
                ListPrefixSpec.none(),
                ListTextSpec.of(
                        context.getString(R.string.ai_model_select_switch_title),
                        context.getString(R.string.ai_model_select_switch_subtitle)),
                ListSuffixSpec.custom(aiSwitch.getView()));

        userBubbleSwitch = YoSwitch.create(context)
                .setChecked(true)
                .setOnCheckedChangeListener(checked -> {
                    if (!bindingSwitch) {
                        listener.onToggleShowUserBubble(checked);
                    }
                })
                .build();
        components.own(userBubbleSwitch::destroy);
        aiSwitchList.addItem(
                ListPrefixSpec.none(),
                ListTextSpec.of(
                        context.getString(R.string.ai_settings_voice_bubble_show_user),
                        context.getString(R.string.ai_settings_voice_bubble_show_user_desc)),
                ListSuffixSpec.custom(userBubbleSwitch.getView()));

        LinearLayout.LayoutParams switchParams = AppLayouts.matchWrap();
        switchParams.topMargin = theme.dp(AiTheme.SPACE_M);
        column.addView(aiSwitchList.getView(), switchParams);

        modelSectionContainer = new LinearLayout(context);
        modelSectionContainer.setOrientation(LinearLayout.VERTICAL);
        modelSectionContainer.setVisibility(View.GONE);
        modelSectionContainer.addView(AppSectionHeader.titleOnly(theme.base, context,
                context.getString(R.string.ai_model_select_section)), AppLayouts.matchWrap());

        list = YoList.create(context)
                .setOnItemClickListener(position -> {
                    List<AiVoiceModelSelectUiState.Option> options = currentOptions;
                    if (options != null && position >= 0 && position < options.size()) {
                        listener.onSelectModel(options.get(position).id());
                    }
                })
                .build();
        components.own(list::destroy);
        modelSectionContainer.addView(list.getView(), AppLayouts.matchWrap());
        column.addView(modelSectionContainer, AppLayouts.matchWrap());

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
        List<AiVoiceModelSelectUiState.Option> options = state.options();
        currentOptions = options;
        String signature = signatureOf(options);
        if (!signature.equals(lastSignature)) {
            lastSignature = signature;
            list.clear();
            for (AiVoiceModelSelectUiState.Option option : options) {
                String statusText = context.getString(option.configured()
                        ? R.string.ai_model_select_status_configured
                        : R.string.ai_model_select_status_unconfigured);
                String subtitle = option.realtimeModel() + AiFormat.SEPARATOR + statusText;
                list.addItem(
                        ListPrefixSpec.iconTinted(option.iconRes(), theme.brand),
                        ListTextSpec.of(option.name(), subtitle),
                        ListSuffixSpec.arrow());
            }
        }

        boolean aiEnabled = state.aiEnabled();
        boolean firstLoadedRender = renderedAiEnabled == null;
        if (firstLoadedRender || renderedAiEnabled != aiEnabled) {
            renderedAiEnabled = aiEnabled;
            syncSwitch(aiSwitch, aiEnabled);
            boolean animate = !firstLoadedRender && column.isAttachedToWindow() && column.isLaidOut();
            HeightRevealAnimator.setExpanded(modelSectionContainer, aiEnabled, animate);
        }

        boolean showUserBubble = state.showUserBubbleWithReply();
        if (renderedShowUserBubble == null || renderedShowUserBubble != showUserBubble) {
            renderedShowUserBubble = showUserBubble;
            syncSwitch(userBubbleSwitch, showUserBubble);
        }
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

        AppHeaderButton settings = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_more)
                .contentDesc(R.string.ai_model_select_settings)
                .onClick(v -> listener.onOpenSettings());
        row.addView(settings, settings.createLinearLayoutParams());

        return row;
    }

    @NonNull
    private static String signatureOf(@NonNull List<AiVoiceModelSelectUiState.Option> options) {
        StringBuilder sb = new StringBuilder();
        for (AiVoiceModelSelectUiState.Option option : options) {
            sb.append(option.id()).append('|')
                    .append(option.name()).append('|')
                    .append(option.realtimeModel()).append('|')
                    .append(option.configured()).append('|')
                    .append(option.selected()).append('|')
                    .append(option.iconRes()).append('\n');
        }
        return sb.toString();
    }
}
