package com.ggec.iot.ui.ai.settings.voice;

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
import androidx.annotation.StringRes;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiFormat;
import com.ggec.iot.ui.ai.settings.AiSettingsUiState;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppLayouts;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.yohu.youi.api.controls.YoSelect;

import java.util.List;

/**
 * 语音引擎旗舰概览卡：
 * 顶部服务商极光徽标 + 下拉选择器 + 状态胶囊；
 * 下方由 2 张独立圆角交互瓦片（接口地址 / API Key）与 1 条当前实时模型信息条组成，
 * 替代旧版 1px 十字横竖线表格布局。
 */
final class VoiceHeroCard {

    interface Listener {
        void onSelectProvider(@NonNull String modelId);
        void onEditUrl();
        void onEditKey();
    }

    private static final float ORB_SIZE = 48f;

    private final Context context;
    private final AiTheme theme;
    private final LinearLayout card;
    private final ImageView orbIcon;
    private final YoSelect providerSelect;
    private final TextView status;
    private final TextView addressValue;
    private final TextView keyValue;
    private final TextView modelValue;

    @Nullable
    private AiSettingsUiState.Voice current;
    private String lastOptionsSignature = "";
    private int lastSelectedId = -1;
    private String lastValue = "";
    private boolean lastEnabled = true;
    private boolean updatingSelect;

    VoiceHeroCard(@NonNull Context context, @NonNull AiTheme theme,
                  @NonNull YoComponents components, @NonNull Listener listener) {
        this.context = context;
        this.theme = theme;

        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(theme.dp(18f), theme.dp(18f), theme.dp(18f), theme.dp(18f));
        int topTint = ColorUtils.blendARGB(theme.cardElevated, theme.aiGlowMid, theme.dark ? 0.14f : 0.06f);
        card.setBackground(theme.gradientStroke(topTint, theme.cardElevated,
                AppTokens.RADIUS_LG, theme.cardStroke, 1f));
        card.setElevation(theme.dp(2f));

        // 1. 顶部：极光服务商徽标 + 服务商下拉 + 状态胶囊
        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        card.addView(top, AppLayouts.matchWrap());

        FrameLayout orb = new FrameLayout(context);
        orb.setBackground(theme.gradient(theme.brand, theme.aiGlowMid, ORB_SIZE / 2f));
        orbIcon = theme.icon(R.drawable.ic_ai_call_entry, theme.onBrand);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(
                theme.dp(24f), theme.dp(24f), Gravity.CENTER);
        orb.addView(orbIcon, iconParams);
        top.addView(orb, new LinearLayout.LayoutParams(theme.dp(ORB_SIZE), theme.dp(ORB_SIZE)));

        providerSelect = YoSelect.create(context)
                .setControlSize(YoSelect.ControlSize.SMALL)
                .setArrowPosition(YoSelect.ArrowPosition.END)
                .setShowDefaultSelectedIcon(true)
                .setOnSelectListener((id, label, position) -> {
                    if (updatingSelect) {
                        return;
                    }
                    AiSettingsUiState.Voice voice = current;
                    if (voice != null && id >= 0 && id < voice.options().size()) {
                        listener.onSelectProvider(voice.options().get(id).id());
                    }
                })
                .build();
        components.own(providerSelect::destroy);
        LinearLayout.LayoutParams selectParams = AppLayouts.wrapWrap();
        selectParams.setMarginStart(theme.dp(12f));
        top.addView(providerSelect.getView(), selectParams);

        top.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

        status = theme.text(AppTokens.TEXT_MICRO, theme.brand, AiTheme.Weight.MEDIUM);
        status.setGravity(Gravity.CENTER);
        status.setPadding(theme.dp(10f), theme.dp(5f), theme.dp(10f), theme.dp(5f));
        top.addView(status, AppLayouts.wrapWrap());

        // 2. 中部双瓦片行：接口地址 + API Key（独立圆角交互表面）
        LinearLayout tileRow = new LinearLayout(context);
        tileRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tileRowLp = AppLayouts.matchWrap();
        tileRowLp.topMargin = theme.dp(AppTokens.SPACE_16);
        card.addView(tileRow, tileRowLp);

        addressValue = addSurfaceTile(tileRow, R.string.ai_settings_voice_url, 1.45f,
                listener::onEditUrl, true);
        View tileGap = new View(context);
        tileRow.addView(tileGap, new LinearLayout.LayoutParams(theme.dp(AppTokens.SPACE_10), 1));
        keyValue = addSurfaceTile(tileRow, R.string.ai_settings_voice_key, 1f,
                listener::onEditKey, true);

        // 3. 底部当前实时模型信息条
        LinearLayout modelRow = new LinearLayout(context);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        modelRow.setPadding(theme.dp(12f), theme.dp(10f), theme.dp(12f), theme.dp(10f));
        modelRow.setBackground(theme.rounded(theme.base.surfaceTile, AppTokens.RADIUS_SM));
        LinearLayout.LayoutParams modelRowLp = AppLayouts.matchWrap();
        modelRowLp.topMargin = theme.dp(AppTokens.SPACE_10);
        card.addView(modelRow, modelRowLp);

        TextView modelLabel = theme.text(AppTokens.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
        modelLabel.setText(R.string.ai_settings_voice_realtime_model);
        modelRow.addView(modelLabel, AppLayouts.wrapWrap());

        modelValue = theme.text(AppTokens.TEXT_CAPTION, theme.text1, AiTheme.Weight.MEDIUM);
        modelValue.setGravity(Gravity.END);
        modelValue.setSingleLine(true);
        modelValue.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams modelValLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        modelValLp.setMarginStart(theme.dp(AppTokens.SPACE_12));
        modelRow.addView(modelValue, modelValLp);
    }

    @NonNull
    View view() {
        return card;
    }

    void bind(@NonNull AiSettingsUiState.Voice voice) {
        current = voice;
        String optionsSignature = optionsSignatureOf(voice.options());
        boolean optionsChanged = !optionsSignature.equals(lastOptionsSignature);
        int selectedId = -1;
        for (int i = 0; i < voice.options().size(); i++) {
            if (voice.options().get(i).current()) {
                selectedId = i;
                break;
            }
        }
        String nextValue = voice.modelName();
        boolean nextEnabled = voice.options().size() > 1;
        updatingSelect = true;
        try {
            if (optionsChanged) {
                lastOptionsSignature = optionsSignature;
                providerSelect.clearOptions();
                for (int i = 0; i < voice.options().size(); i++) {
                    AiSettingsUiState.VoiceOption option = voice.options().get(i);
                    providerSelect.addOption(i, option.name(), option.iconRes());
                }
            }
            if (optionsChanged || !nextValue.equals(lastValue)) {
                lastValue = nextValue;
                providerSelect.setValue(nextValue);
            }
            if (optionsChanged || selectedId != lastSelectedId) {
                lastSelectedId = selectedId;
                if (selectedId >= 0) {
                    providerSelect.setSelectedItemId(selectedId);
                }
            }
            if (nextEnabled != lastEnabled) {
                lastEnabled = nextEnabled;
                providerSelect.setEnabled(nextEnabled);
            }
        } finally {
            updatingSelect = false;
        }
        providerSelect.getView().setContentDescription(
                context.getString(R.string.ai_settings_voice_section_provider)
                        + " " + voice.modelName());
        addressValue.setText(AiFormat.host(voice.baseUrl()));
        keyValue.setText(voice.configured()
                ? R.string.ai_settings_voice_key_set
                : R.string.ai_settings_voice_key_empty);
        keyValue.setTextColor(voice.configured() ? theme.confirm : theme.warning);
        modelValue.setText(voice.realtimeModelId().isEmpty()
                ? context.getString(R.string.ai_settings_voice_models_empty)
                : voice.realtimeModelId());
        orbIcon.setImageResource(voice.providerIconRes());

        boolean animate = card.isAttachedToWindow() && card.isLaidOut();
        int statusTextColor = voice.configured() ? theme.confirm : theme.warning;
        int statusBgColor = voice.configured() ? theme.confirmSoft : theme.warningSoft;
        status.setText(voice.configured()
                ? R.string.ai_settings_voice_status_ready
                : R.string.ai_settings_voice_status_key_missing);
        AppMotion.animateTextColor(status, statusTextColor,
                animate ? AppTokens.DURATION_EDGE : 0L);
        SurfaceEdgeAnimator.apply(status,
                SurfaceEdgeSpec.rounded(statusBgColor, 0, 0f,
                        theme.base.dpf(AppTokens.RADIUS_PILL), 0f),
                animate);
    }

    @NonNull
    private static String optionsSignatureOf(@NonNull List<AiSettingsUiState.VoiceOption> options) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            if (i > 0) {
                sb.append('|');
            }
            AiSettingsUiState.VoiceOption option = options.get(i);
            sb.append(option.id()).append(':').append(option.name()).append(':').append(option.iconRes());
        }
        return sb.toString();
    }

    @NonNull
    private TextView addSurfaceTile(@NonNull LinearLayout parent, @StringRes int labelRes,
                                    float weight, @Nullable Runnable onClick, boolean editable) {
        LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(theme.dp(12f), theme.dp(10f), theme.dp(12f), theme.dp(10f));
        if (onClick != null) {
            tile.setBackground(theme.pressable(
                    theme.roundedStroke(theme.base.surfaceTile, AppTokens.RADIUS_SM, theme.cardStroke, 1f),
                    AppTokens.RADIUS_SM));
            tile.setClickable(true);
            tile.setFocusable(true);
            tile.setOnClickListener(v -> onClick.run());
            AppMotion.attachPressFeedback(tile, AppTokens.PRESS_SCALE_CARD);
        } else {
            tile.setBackground(theme.rounded(theme.base.surfaceTile, AppTokens.RADIUS_SM));
        }

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = theme.text(AppTokens.TEXT_MICRO, theme.text3, AiTheme.Weight.MEDIUM);
        label.setText(labelRes);
        header.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (editable) {
            ImageView editIcon = theme.icon(R.drawable.ic_ai_edit, theme.text3);
            header.addView(editIcon, new LinearLayout.LayoutParams(theme.dp(12f), theme.dp(12f)));
        }
        tile.addView(header, AppLayouts.matchWrap());

        TextView value = theme.text(AppTokens.TEXT_SUBHEAD, theme.text1, AiTheme.Weight.MEDIUM);
        value.setSingleLine(true);
        value.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams valueParams = AppLayouts.matchWrap();
        valueParams.topMargin = theme.dp(5f);
        tile.addView(value, valueParams);

        parent.addView(tile, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, weight));
        return value;
    }
}
