package com.ggec.iot.ui.ai.agent;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.settings.AiSettingsHeader;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.yohu.youi.api.platform.YoSystemBar;

/**
 * GGEC Bot Agent 独立配置页视图：只承载 Agent 行为偏好（主动陪伴灵敏度、免打扰、帮助场景、触达渠道），
 * 与「AI 模型配置」及具体硬件设备参数彻底解耦。
 */
final class AiAgentSettingsScreen {

    interface Listener {
        void onClose();

        void onSelectSensitivity(@NonNull AiCompanionPreferences.Sensitivity sensitivity);

        void onToggleQuietHours(boolean enabled);

        void onToggleHelpDomain(@NonNull AiCompanionPreferences.HelpDomain domain, boolean enabled);

        void onToggleDeliveryChannel(@NonNull AiCompanionPreferences.DeliveryChannel channel, boolean enabled);
    }

    private final Context context;
    private final AiTheme theme;
    private final YoComponents components;
    private final Listener listener;
    private final AiSettingsHeader header;
    private final LinearLayout root;
    private final LinearLayout contentContainer;
    private final TextView loadingHint;
    @Nullable
    private CompanionSettingsCard companionCard;
    private boolean rendered;

    AiAgentSettingsScreen(
            @NonNull AppCompatActivity activity,
            @NonNull AiTheme theme,
            @NonNull YoComponents components,
            @NonNull Listener listener) {
        this.context = activity;
        this.theme = theme;
        this.components = components;
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(theme.base.gradientVertical(theme.aiAmbientTop, theme.page, 0f));

        header = new AiSettingsHeader(activity, theme,
                R.string.ai_agent_settings_title, listener::onClose);
        root.addView(header.view(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        ScrollEdgeController.attach(scroll, header.view(), header.hairline(), 0f);

        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);

        contentContainer = new LinearLayout(activity);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setClipChildren(false);
        contentContainer.setClipToPadding(false);
        contentContainer.setVisibility(View.GONE);
        column.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        loadingHint = theme.text(AiTheme.TEXT_SUBHEAD, theme.text3);
        loadingHint.setText(R.string.ai_settings_loading);
        LinearLayout.LayoutParams loadingParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        loadingParams.topMargin = theme.dp(AiTheme.SPACE_XL);
        loadingParams.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        column.addView(loadingHint, loadingParams);

        scroll.addView(column, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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

    boolean rendered() {
        return rendered;
    }

    void render(@NonNull AiAgentSettingsUiState state) {
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        if (state.loadFailed()) {
            loadingHint.setText(R.string.ai_settings_load_failed);
            loadingHint.setTextColor(theme.alert);
            AppMotion.crossfadeSwitch(loadingHint, contentContainer, animate);
            return;
        }
        if (!state.loaded()) {
            return;
        }
        rendered = true;
        loadingHint.setTextColor(theme.text3);
        AppMotion.crossfadeSwitch(contentContainer, loadingHint, animate);
        companionCard().bind(state.companion());
    }

    void showSaveStatus(@NonNull AiSettingsPersistenceStatus status) {
        if (status == AiSettingsPersistenceStatus.FAILED) {
            header.setStatus(context.getString(R.string.ai_settings_save_failed), theme.alert);
        } else {
            header.setStatus(null, theme.text3);
        }
    }

    @NonNull
    private CompanionSettingsCard companionCard() {
        if (companionCard == null) {
            companionCard = new CompanionSettingsCard(context, theme, components,
                    new CompanionSettingsCard.Listener() {
                        @Override
                        public void onSelectSensitivity(@NonNull AiCompanionPreferences.Sensitivity sensitivity) {
                            listener.onSelectSensitivity(sensitivity);
                        }

                        @Override
                        public void onToggleQuietHours(boolean enabled) {
                            listener.onToggleQuietHours(enabled);
                        }

                        @Override
                        public void onToggleHelpDomain(
                                @NonNull AiCompanionPreferences.HelpDomain domain,
                                boolean enabled) {
                            listener.onToggleHelpDomain(domain, enabled);
                        }

                        @Override
                        public void onToggleDeliveryChannel(
                                @NonNull AiCompanionPreferences.DeliveryChannel channel,
                                boolean enabled) {
                            listener.onToggleDeliveryChannel(channel, enabled);
                        }
                    });
            contentContainer.addView(companionCard.view(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return companionCard;
    }
}
