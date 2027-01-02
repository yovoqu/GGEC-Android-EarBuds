package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.yohu.youi.api.navigation.YoMenu;

import java.util.Set;
import java.util.function.Consumer;

/**
 * 通话页弹出菜单协调器：
 * 收敛输入源、音频输出路由与语音模型三组 {@link YoMenu} 浮层构建逻辑，避免容器类膨胀。
 */
final class AiCallMenus {

    private static final int MENU_INPUT_BLUETOOTH = 1;
    private static final int MENU_INPUT_PHONE_MIC = 2;
    private static final int MENU_INPUT_MUTED = 3;
    private static final int MENU_OUTPUT_BLUETOOTH = 11;
    private static final int MENU_OUTPUT_EARPIECE = 12;
    private static final int MENU_OUTPUT_SPEAKER = 13;
    private static final int MENU_OUTPUT_MUTED = 14;
    private static final int MENU_MODEL_BASE = 100;
    private static final int MENU_MODEL_SETTINGS = 200;

    private AiCallMenus() {
    }

    static void showInputSourceMenu(
            @NonNull Context context,
            @NonNull View anchor,
            @Nullable AiCallUiState state,
            @NonNull Consumer<AiAudioInputSource> onSelected) {
        AiAudioInputSource current = state != null
                ? (state.micMuted() ? AiAudioInputSource.MUTED : state.inputSource())
                : AiAudioInputSource.BLUETOOTH_DEVICE;

        YoMenu.Item btItem = YoMenu.Item.of(
                        MENU_INPUT_BLUETOOTH,
                        context.getString(R.string.ai_call_input_bluetooth))
                .startIcon(R.drawable.ic_ai_call_bluetooth)
                .selected(current == AiAudioInputSource.BLUETOOTH_DEVICE)
                .selectIcon(current == AiAudioInputSource.BLUETOOTH_DEVICE);

        YoMenu.Item phoneMicItem = YoMenu.Item.of(
                        MENU_INPUT_PHONE_MIC,
                        context.getString(R.string.ai_call_input_phone_mic))
                .startIcon(R.drawable.ic_ai_call_mic)
                .selected(current == AiAudioInputSource.PHONE_MIC)
                .selectIcon(current == AiAudioInputSource.PHONE_MIC);

        YoMenu.Item muteItem = YoMenu.Item.of(
                        MENU_INPUT_MUTED,
                        context.getString(R.string.ai_call_input_mute))
                .startIcon(R.drawable.ic_ai_call_mic_off)
                .selected(current == AiAudioInputSource.MUTED)
                .selectIcon(current == AiAudioInputSource.MUTED);

        YoMenu.create(context)
                .addItem(btItem)
                .addItem(phoneMicItem)
                .addItem(muteItem)
                .setAnchorView(anchor)
                .setPlacement(YoMenu.Placement.TOP_LEFT)
                .setOnItemClickListener(id -> {
                    if (id == MENU_INPUT_BLUETOOTH) {
                        onSelected.accept(AiAudioInputSource.BLUETOOTH_DEVICE);
                    } else if (id == MENU_INPUT_PHONE_MIC) {
                        onSelected.accept(AiAudioInputSource.PHONE_MIC);
                    } else if (id == MENU_INPUT_MUTED) {
                        onSelected.accept(AiAudioInputSource.MUTED);
                    }
                })
                .show();
    }

    static void showAudioRouteMenu(
            @NonNull Context context,
            @NonNull View anchor,
            @Nullable AiCallUiState state,
            @NonNull Consumer<AiAudioRoute> onSelected) {
        AiAudioRoute route = state != null ? state.route() : AiAudioRoute.SPEAKER;
        boolean btAvailable = state != null && state.bluetoothAvailable();
        String btName = state != null ? state.bluetoothDeviceName() : null;

        YoMenu.Item bluetoothItem = YoMenu.Item.of(
                        MENU_OUTPUT_BLUETOOTH,
                        context.getString(R.string.ai_call_output_bluetooth))
                .startIcon(R.drawable.ic_ai_call_bluetooth)
                .enabled(btAvailable)
                .selected(route == AiAudioRoute.BLUETOOTH)
                .selectIcon(route == AiAudioRoute.BLUETOOTH);
        if (btName != null && !btName.isBlank()) {
            bluetoothItem.subtitle(btName);
        }

        YoMenu.Item earpieceItem = YoMenu.Item.of(
                        MENU_OUTPUT_EARPIECE,
                        context.getString(R.string.ai_call_earpiece_label))
                .startIcon(R.drawable.ic_ai_call_earpiece)
                .selected(route == AiAudioRoute.EARPIECE)
                .selectIcon(route == AiAudioRoute.EARPIECE);

        YoMenu.Item speakerItem = YoMenu.Item.of(
                        MENU_OUTPUT_SPEAKER,
                        context.getString(R.string.ai_call_speaker_label))
                .startIcon(R.drawable.ic_ai_call_speaker)
                .selected(route == AiAudioRoute.SPEAKER)
                .selectIcon(route == AiAudioRoute.SPEAKER);

        YoMenu.Item muteItem = YoMenu.Item.of(
                        MENU_OUTPUT_MUTED,
                        context.getString(R.string.ai_call_output_mute))
                .startIcon(R.drawable.ic_ai_call_speaker_off)
                .selected(route == AiAudioRoute.MUTED)
                .selectIcon(route == AiAudioRoute.MUTED);

        YoMenu.create(context)
                .addItem(bluetoothItem)
                .addItem(earpieceItem)
                .addItem(speakerItem)
                .addItem(muteItem)
                .setAnchorView(anchor)
                .setPlacement(YoMenu.Placement.TOP_LEFT)
                .setOnItemClickListener(id -> {
                    if (id == MENU_OUTPUT_BLUETOOTH) {
                        onSelected.accept(AiAudioRoute.BLUETOOTH);
                    } else if (id == MENU_OUTPUT_EARPIECE) {
                        onSelected.accept(AiAudioRoute.EARPIECE);
                    } else if (id == MENU_OUTPUT_SPEAKER) {
                        onSelected.accept(AiAudioRoute.SPEAKER);
                    } else if (id == MENU_OUTPUT_MUTED) {
                        onSelected.accept(AiAudioRoute.MUTED);
                    }
                })
                .show();
    }

    static void showModelMenu(
            @NonNull Context context,
            @NonNull View anchor,
            @Nullable AiCallUiState state,
            @NonNull Consumer<AiVoiceModel> onSwitchModel,
            @NonNull Runnable onOpenSettings) {
        AiVoiceModel active = state != null ? state.activeVoiceModel() : AiVoiceModel.defaultModel();
        Set<AiVoiceModel> configured = state != null ? state.configuredVoiceModels() : Set.of();

        YoMenu.Builder builder = YoMenu.create(context)
                .setAnchorView(anchor)
                .setPlacement(YoMenu.Placement.BOTTOM_RIGHT);

        AiVoiceModel[] models = AiVoiceModel.values();
        for (int i = 0; i < models.length; i++) {
            AiVoiceModel m = models[i];
            boolean isSelected = m == active;
            YoMenu.Item item = YoMenu.Item.of(MENU_MODEL_BASE + i, m.displayName())
                    .startIcon(AiCallHeaderView.iconForModel(m))
                    .selected(isSelected)
                    .selectIcon(isSelected);
            builder.addItem(item);
        }

        YoMenu.Item settingsItem = YoMenu.Item.of(
                        MENU_MODEL_SETTINGS,
                        context.getString(R.string.ai_call_model_settings))
                .startIcon(R.drawable.ic_ai_settings);
        builder.addItem(settingsItem);

        final boolean[] openSettingsAfterDismiss = {false};
        builder.setOnItemClickListener(id -> {
                    if (id == MENU_MODEL_SETTINGS) {
                        openSettingsAfterDismiss[0] = true;
                        return;
                    }
                    int idx = id - MENU_MODEL_BASE;
                    if (idx >= 0 && idx < models.length) {
                        AiVoiceModel chosen = models[idx];
                        if (configured.contains(chosen)) {
                            onSwitchModel.accept(chosen);
                        } else {
                            openSettingsAfterDismiss[0] = true;
                        }
                    }
                })
                .setOnDismissListener(() -> {
                    if (openSettingsAfterDismiss[0]) {
                        onOpenSettings.run();
                    }
                })
                .show();
    }
}
