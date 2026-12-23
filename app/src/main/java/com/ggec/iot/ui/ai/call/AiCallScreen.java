package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.yohu.youi.api.navigation.YoMenu;

/**
 * 通话页全景沉浸光场容器 (AiCallScreen)：
 * 深空黑曜石背景 + 随声场相位呼吸的径向极光环境光 + 256dp 流体光球 + 歌词式半透明流式字幕 + 底部悬浮磨砂控制胶囊。
 */
public final class AiCallScreen {

    public interface Listener {
        void onClose();
        void onOpenSettings();
        void onToggleSubtitles();
        void onToggleDuplex();
        void onToggleMicMute();
        void onSelectInputSource(@NonNull AiAudioInputSource source);
        void onSelectAudioRoute(@NonNull AiAudioRoute route);
        void onStartCall();
        void onHangUp();
        void onInterrupt();
        void onAction(@NonNull AiCallUiState.Action action);
    }

    private static final int MENU_INPUT_BLUETOOTH = 1;
    private static final int MENU_INPUT_PHONE_MIC = 2;
    private static final int MENU_INPUT_MUTED = 3;
    private static final int MENU_OUTPUT_BLUETOOTH = 11;
    private static final int MENU_OUTPUT_EARPIECE = 12;
    private static final int MENU_OUTPUT_SPEAKER = 13;
    private static final int MENU_OUTPUT_MUTED = 14;
    private static final int MENU_MORE_SETTINGS = 21;
    private static final int MENU_MORE_SUBTITLES = 22;
    private static final float VISUALIZER_SIZE = 256f;
    private static final float AMBIENT_GLOW_SIZE = 380f;

    private final AiTheme theme;
    private final Listener listener;
    private final ConstraintLayout root;
    private final View ambientBackdrop;
    private final GradientDrawable ambientBg;
    private final AiCallHeaderView headerView;
    private final AiFluidVisualizerView visualizerView;
    private final TextView hintView;
    private final AiCallSubtitleView subtitleView;
    private final AiCallErrorView errorView;
    private final AiCallControlsView controlsView;
    @Nullable
    private AiCallUiState latestState;
    @Nullable
    private AiCallUiState.Phase renderedAmbientPhase;
    @Nullable
    private ValueAnimator ambientAnimator;
    private int currentGlowColor;
    private int currentGlowAlpha;

    public AiCallScreen(@NonNull AiTheme theme, @NonNull Listener listener) {
        this.theme = theme;
        this.listener = listener;
        Context context = theme.context;
        root = new ConstraintLayout(context);
        root.setId(View.generateViewId());
        root.setClipChildren(false);
        root.setClipToPadding(false);

        GradientDrawable pageBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, theme.callPageStops());
        root.setBackground(pageBg);

        // 0. 弥散环境极光底衬（随相位柔光变色，让深空舞台具备空间纵深）
        ambientBackdrop = new View(context);
        ambientBackdrop.setId(View.generateViewId());
        ambientBackdrop.setAlpha(0.75f);
        currentGlowColor = theme.base.idleAura;
        currentGlowAlpha = 0x26;
        ambientBg = theme.radialGlow(
                ColorUtils.setAlphaComponent(currentGlowColor, currentGlowAlpha), AMBIENT_GLOW_SIZE);
        ambientBackdrop.setBackground(ambientBg);
        int ambientPx = theme.dp(AMBIENT_GLOW_SIZE);
        ConstraintLayout.LayoutParams ambientParams = new ConstraintLayout.LayoutParams(ambientPx, ambientPx);
        ambientParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
        ambientParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
        ambientParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        ambientParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        ambientParams.verticalBias = 0.32f;
        root.addView(ambientBackdrop, ambientParams);

        // 1. 顶部悬浮玻璃导航栏
        headerView = new AiCallHeaderView(context, theme, new AiCallHeaderView.Listener() {
            @Override
            public void onClose() {
                listener.onClose();
            }

            @Override
            public void onMore(@NonNull View anchor) {
                showMoreMenu(anchor);
            }

            @Override
            public void onToggleDuplex() {
                listener.onToggleDuplex();
            }
        });
        headerView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams headerParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.topMargin = theme.dp(AiTheme.SPACE_S);
        root.addView(headerView, headerParams);

        // 2. 底部悬浮玻璃胶囊控制舱
        controlsView = new AiCallControlsView(context, theme, new AiCallControlsView.Listener() {
            @Override
            public void onMicButtonClicked(@NonNull View anchor) {
                if (latestState != null && latestState.privateStreamCapable()) {
                    showInputSourceMenu(anchor);
                } else {
                    listener.onToggleMicMute();
                }
            }

            @Override
            public void onSpeakerMenuRequested(@NonNull View anchor) {
                showSpeakerMenu(anchor);
            }

            @Override
            public void onStartCall() {
                listener.onStartCall();
            }

            @Override
            public void onHangUp() {
                listener.onHangUp();
            }
        });
        controlsView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams controlsParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
        controlsParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        controlsParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        controlsParams.leftMargin = theme.dp(AiTheme.PAGE_INSET);
        controlsParams.rightMargin = theme.dp(AiTheme.PAGE_INSET);
        controlsParams.bottomMargin = theme.dp(AiTheme.SPACE_L);
        root.addView(controlsView, controlsParams);

        // 3. 悬浮歌词式流式字幕区
        subtitleView = new AiCallSubtitleView(context, theme);
        subtitleView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams subParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.constrainedHeight = true;
        subParams.bottomToTop = controlsView.getId();
        subParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        subParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        subParams.leftMargin = theme.dp(AiTheme.PAGE_INSET);
        subParams.rightMargin = theme.dp(AiTheme.PAGE_INSET);
        subParams.bottomMargin = theme.dp(AiTheme.SPACE_L);
        root.addView(subtitleView, subParams);

        // 4. 中央全息流体声场光球
        visualizerView = new AiFluidVisualizerView(context, theme);
        visualizerView.setId(View.generateViewId());
        visualizerView.setOnBargeInListener(() -> {
            if (latestState != null && latestState.interruptible()) {
                listener.onInterrupt();
            }
        });
        int orbPx = theme.dp(VISUALIZER_SIZE);
        ConstraintLayout.LayoutParams orbParams = new ConstraintLayout.LayoutParams(orbPx, orbPx);
        orbParams.topToBottom = headerView.getId();
        orbParams.bottomToTop = subtitleView.getId();
        orbParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.verticalBias = 0.42f;
        orbParams.topMargin = theme.dp(AiTheme.SPACE_S);
        orbParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        root.addView(visualizerView, orbParams);

        // 4b. 轻柔交互提示（说话时提示轻触光晕打断）
        hintView = theme.text(AiTheme.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
        hintView.setId(View.generateViewId());
        hintView.setText(R.string.ai_call_interrupt_hint);
        hintView.setGravity(Gravity.CENTER);
        hintView.setPadding(theme.dp(12f), theme.dp(5f), theme.dp(12f), theme.dp(5f));
        hintView.setBackground(theme.roundedStroke(
                ColorUtils.setAlphaComponent(theme.card, 0x88), 999f, theme.glassStroke, 1f));
        hintView.setAlpha(0f);
        hintView.setVisibility(View.INVISIBLE);
        ConstraintLayout.LayoutParams hintParams = new ConstraintLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topToBottom = visualizerView.getId();
        hintParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        hintParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        hintParams.topMargin = theme.dp(AiTheme.SPACE_XS);
        root.addView(hintView, hintParams);

        // 5. 异常中断恢复卡片
        errorView = new AiCallErrorView(context, theme, listener::onAction);
        errorView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams errParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        errParams.topToBottom = headerView.getId();
        errParams.bottomToTop = controlsView.getId();
        errParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        errParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        errParams.leftMargin = theme.dp(AiTheme.PAGE_INSET * 1.2f);
        errParams.rightMargin = theme.dp(AiTheme.PAGE_INSET * 1.2f);
        root.addView(errorView, errParams);

        applyAmbientBackdrop(AiCallUiState.Phase.IDLE);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets statusInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());

            ConstraintLayout.LayoutParams hp = (ConstraintLayout.LayoutParams) headerView.getLayoutParams();
            if (hp != null) {
                hp.topMargin = statusInsets.top + theme.dp(AiTheme.SPACE_S);
                headerView.setLayoutParams(hp);
            }

            ConstraintLayout.LayoutParams cp = (ConstraintLayout.LayoutParams) controlsView.getLayoutParams();
            if (cp != null) {
                cp.bottomMargin = Math.max(navInsets.bottom, 0) + theme.dp(AiTheme.SPACE_L);
                controlsView.setLayoutParams(cp);
            }
            return insets;
        });

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (ambientAnimator != null) {
                    ambientAnimator.cancel();
                    ambientAnimator = null;
                }
            }
        });
    }

    @NonNull
    public View view() {
        return root;
    }

    public void render(@NonNull AiCallUiState state) {
        latestState = state;
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        boolean hasError = state.action() != AiCallUiState.Action.NONE;

        headerView.render(state);
        controlsView.render(state);
        errorView.render(state.reason(), state.action());
        applyAmbientBackdrop(state.phase());

        AiFluidVisualizerView.VisualPhase vPhase = switch (state.phase()) {
            case CONNECTING -> AiFluidVisualizerView.VisualPhase.CONNECTING;
            case LISTENING -> AiFluidVisualizerView.VisualPhase.LISTENING;
            case THINKING -> AiFluidVisualizerView.VisualPhase.THINKING;
            case SPEAKING -> AiFluidVisualizerView.VisualPhase.SPEAKING;
            case IDLE, OFFLINE, PERMISSION_DENIED -> AiFluidVisualizerView.VisualPhase.OFFLINE;
        };
        visualizerView.setPhase(vPhase);
        visualizerView.setAudioLevel(state.meter());

        boolean nextSubVisible = !hasError && state.captionsVisible() && !state.subtitleItems().isEmpty();
        boolean subVisibilityChanged = (subtitleView.getVisibility() == View.VISIBLE) != nextSubVisible;
        if (animate && subVisibilityChanged) {
            LayoutBoundsChoreographer.beginHeightTransition(
                    root, visualizerView, ambientBackdrop, hintView);
        }

        if (hasError) {
            setVisualizerVisible(false, animate);
            updateInterruptHint(false, animate);
            subtitleView.setVisibility(View.GONE);
        } else {
            setVisualizerVisible(true, animate);
            subtitleView.renderItems(state.subtitleItems(), state.captionsVisible());
            boolean showHint = state.phase() == AiCallUiState.Phase.SPEAKING && state.interruptible();
            updateInterruptHint(showHint, animate);
        }
    }

    private void setVisualizerVisible(boolean visible, boolean animate) {
        AppMotion.setVisibilityFadeInvisible(visualizerView, visible, animate, true);
    }

    private void updateInterruptHint(boolean show, boolean animate) {
        AppMotion.setVisibilityFadeInvisible(hintView, show, animate, false);
        if (show) {
            hintView.setAlpha(0.92f);
        }
    }

    private void applyAmbientBackdrop(@NonNull AiCallUiState.Phase phase) {
        if (phase == renderedAmbientPhase) {
            return;
        }
        renderedAmbientPhase = phase;
        int targetColor = switch (phase) {
            case LISTENING -> theme.callPalette(AiTheme.CallPhase.LISTENING).auraGlow();
            case SPEAKING -> theme.callPalette(AiTheme.CallPhase.SPEAKING).auraGlow();
            case THINKING -> theme.callPalette(AiTheme.CallPhase.THINKING).auraGlow();
            case CONNECTING -> theme.callPalette(AiTheme.CallPhase.CONNECTING).auraGlow();
            case IDLE, OFFLINE, PERMISSION_DENIED -> theme.base.idleAura;
        };
        int targetAlpha = (phase == AiCallUiState.Phase.IDLE || phase == AiCallUiState.Phase.OFFLINE)
                ? 0x26 : 0x3D;

        if (ambientAnimator != null) {
            ambientAnimator.cancel();
            ambientAnimator = null;
        }
        if (!root.isAttachedToWindow() || !root.isLaidOut()) {
            currentGlowColor = targetColor;
            currentGlowAlpha = targetAlpha;
            int center = ColorUtils.setAlphaComponent(targetColor, targetAlpha);
            ambientBg.setColors(new int[]{center, center & 0x00FFFFFF});
            return;
        }

        int startColor = currentGlowColor;
        int startAlpha = currentGlowAlpha;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(AppTokens.DURATION_EMPHASIS);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            currentGlowColor = AppMotionSpecs.lerpColor(startColor, targetColor, f);
            currentGlowAlpha = AppMotionSpecs.lerpInt(startAlpha, targetAlpha, f);
            int center = ColorUtils.setAlphaComponent(currentGlowColor, currentGlowAlpha);
            ambientBg.setColors(new int[]{center, center & 0x00FFFFFF});
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (ambientAnimator == animation) {
                    ambientAnimator = null;
                }
                if (!cancelled[0]) {
                    currentGlowColor = targetColor;
                    currentGlowAlpha = targetAlpha;
                    int center = ColorUtils.setAlphaComponent(targetColor, targetAlpha);
                    ambientBg.setColors(new int[]{center, center & 0x00FFFFFF});
                }
            }
        });
        ambientAnimator = animator;
        animator.start();
    }

    public void destroy() {
        if (ambientAnimator != null) {
            ambientAnimator.cancel();
            ambientAnimator = null;
        }
    }

    private void showInputSourceMenu(@NonNull View anchor) {
        Context context = theme.context;
        AiCallUiState state = latestState;
        AiAudioInputSource current = state != null ? state.inputSource() : AiAudioInputSource.BLUETOOTH_DEVICE;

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
                        listener.onSelectInputSource(AiAudioInputSource.BLUETOOTH_DEVICE);
                    } else if (id == MENU_INPUT_PHONE_MIC) {
                        listener.onSelectInputSource(AiAudioInputSource.PHONE_MIC);
                    } else if (id == MENU_INPUT_MUTED) {
                        listener.onSelectInputSource(AiAudioInputSource.MUTED);
                    }
                })
                .show();
    }

    private void showSpeakerMenu(@NonNull View anchor) {
        Context context = theme.context;
        AiCallUiState state = latestState;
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
                .setPlacement(YoMenu.Placement.TOP_RIGHT)
                .setOnItemClickListener(id -> {
                    if (id == MENU_OUTPUT_BLUETOOTH) {
                        listener.onSelectAudioRoute(AiAudioRoute.BLUETOOTH);
                    } else if (id == MENU_OUTPUT_EARPIECE) {
                        listener.onSelectAudioRoute(AiAudioRoute.EARPIECE);
                    } else if (id == MENU_OUTPUT_SPEAKER) {
                        listener.onSelectAudioRoute(AiAudioRoute.SPEAKER);
                    } else if (id == MENU_OUTPUT_MUTED) {
                        listener.onSelectAudioRoute(AiAudioRoute.MUTED);
                    }
                })
                .show();
    }

    private void showMoreMenu(@NonNull View anchor) {
        Context context = theme.context;
        AiCallUiState state = latestState;
        boolean captionsVisible = state != null && state.captionsVisible();

        YoMenu.Item settingsItem = YoMenu.Item.of(
                        MENU_MORE_SETTINGS,
                        context.getString(R.string.ai_settings_entry))
                .startIcon(R.drawable.ic_ai_settings);

        YoMenu.Item subtitleItem = YoMenu.Item.of(
                        MENU_MORE_SUBTITLES,
                        context.getString(R.string.ai_call_subtitles_toggle))
                .startIcon(R.drawable.ic_ai_call_subtitles)
                .subtitle(context.getString(captionsVisible
                        ? R.string.ai_call_subtitles_on
                        : R.string.ai_call_subtitles_off))
                .selected(captionsVisible)
                .selectIcon(captionsVisible);

        final boolean[] openSettingsAfterDismiss = { false };
        YoMenu.create(context)
                .addItem(settingsItem)
                .addItem(subtitleItem)
                .setAnchorView(anchor)
                .setPlacement(YoMenu.Placement.BOTTOM_RIGHT)
                .setOnItemClickListener(id -> {
                    if (id == MENU_MORE_SETTINGS) {
                        openSettingsAfterDismiss[0] = true;
                    } else if (id == MENU_MORE_SUBTITLES) {
                        listener.onToggleSubtitles();
                    }
                })
                .setOnDismissListener(() -> {
                    if (openSettingsAfterDismiss[0]) {
                        listener.onOpenSettings();
                    }
                })
                .show();
    }
}
