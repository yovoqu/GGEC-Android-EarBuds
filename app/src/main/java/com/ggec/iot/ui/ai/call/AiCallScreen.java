package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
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
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.orb.AiAvatarOrbView;
import com.ggec.iot.ui.ai.orb.OrbVisualState;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.yohu.youi.api.navigation.YoMenu;

import java.util.Set;

/**
 * 通话页全景沉浸光场容器 (AiCallScreen)：
 * 深空黑曜石背景 + 随声场相位呼吸的径向极光环境光 + 256dp 流体光球 + 歌词式半透明流式字幕 + 底部悬浮磨砂控制胶囊。
 */
public final class AiCallScreen {

    public interface Listener {
        void onClose();
        void onOpenSettings();
        void onSwitchVoiceModel(@NonNull AiVoiceModel model);
        void onToggleSubtitles();
        void onToggleDuplex();
        void onToggleMicMute();
        void onSelectInputSource(@NonNull AiAudioInputSource source);
        void onSelectAudioRoute(@NonNull AiAudioRoute route);
        void onStartCall();
        void onHangUp();
        void onInterrupt();
        void onBeginInstantMessage();
        void onCommitInstantMessage();
        void onCancelInstantMessage();
        void onAction(@NonNull AiCallUiState.Action action);
    }

    private static final int MENU_INPUT_BLUETOOTH = 1;
    private static final int MENU_INPUT_PHONE_MIC = 2;
    private static final int MENU_INPUT_MUTED = 3;
    private static final int MENU_OUTPUT_BLUETOOTH = 11;
    private static final int MENU_OUTPUT_EARPIECE = 12;
    private static final int MENU_OUTPUT_SPEAKER = 13;
    private static final int MENU_OUTPUT_MUTED = 14;
    private static final int MENU_MODEL_BASE = 100;
    private static final int MENU_MODEL_SETTINGS = 200;
    private static final float VISUALIZER_SIZE = 240f;
    private static final float AMBIENT_GLOW_SIZE = 380f;
    private static final float SLIDE_CANCEL_THRESHOLD_DP = 64f;
    private static final long MIN_INSTANT_HOLD_MS = 200L;

    private final AiTheme theme;
    private final Listener listener;
    private final ConstraintLayout root;
    private final View ambientBackdrop;
    private final GradientDrawable ambientBg;
    private final AiCallHeaderView headerView;
    private final AiAvatarOrbView avatarOrbView;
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
    private boolean instantPressActive;
    private boolean slideCancelling;
    private float pressDownY;
    private long pressDownUptimeMs;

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

        // 0. 弥散环境极光底衬（与中央双眸球体严格同心，随相位柔光变色）
        int avatarOrbId = View.generateViewId();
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
        ambientParams.topToTop = avatarOrbId;
        ambientParams.bottomToBottom = avatarOrbId;
        ambientParams.startToStart = avatarOrbId;
        ambientParams.endToEnd = avatarOrbId;
        root.addView(ambientBackdrop, ambientParams);

        // 1. 顶部悬浮玻璃导航栏（左侧返回 + 中央状态胶囊 + 右侧模型图标/实时字幕开关）
        headerView = new AiCallHeaderView(context, theme, new AiCallHeaderView.Listener() {
            @Override
            public void onClose() {
                listener.onClose();
            }

            @Override
            public void onModelClick(@NonNull View anchor) {
                showModelMenu(anchor);
            }

            @Override
            public void onToggleSubtitles() {
                listener.onToggleSubtitles();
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

        // 4. 中央统一 AI 形象（14 态双眸球体，240dp 等比渲染：支持按住强制打断发送即时消息 / 上滑取消 / 轻触打断）
        avatarOrbView = new AiAvatarOrbView(context);
        avatarOrbView.setId(avatarOrbId);
        avatarOrbView.setClickable(true);
        avatarOrbView.setFocusable(true);
        avatarOrbView.setContentDescription(context.getString(R.string.ai_call_press_to_send_hint));
        avatarOrbView.setOnTouchListener(this::handleOrbTouch);
        int orbPx = theme.dp(VISUALIZER_SIZE);
        ConstraintLayout.LayoutParams orbParams = new ConstraintLayout.LayoutParams(orbPx, orbPx);
        orbParams.topToBottom = headerView.getId();
        orbParams.bottomToTop = subtitleView.getId();
        orbParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.verticalBias = 0.42f;
        orbParams.topMargin = theme.dp(AiTheme.SPACE_S);
        orbParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        root.addView(avatarOrbView, orbParams);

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
        hintParams.topToBottom = avatarOrbView.getId();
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
        boolean hasError = state.phase() == AiCallUiState.Phase.ERROR
                || state.phase() == AiCallUiState.Phase.PERMISSION_DENIED
                || state.action() != AiCallUiState.Action.NONE;

        headerView.render(state);
        controlsView.render(state);
        errorView.render(state.reason(), state.action());
        applyAmbientBackdrop(state.phase());

        OrbVisualState orbState = mapOrbVisualState(state);
        avatarOrbView.setOrbState(orbState, state.visualStreamActive(), state.meter());

        boolean nextSubVisible = !hasError && state.captionsVisible() && !state.subtitleItems().isEmpty();
        boolean subVisibilityChanged = (subtitleView.getVisibility() == View.VISIBLE) != nextSubVisible;
        if (animate && subVisibilityChanged) {
            LayoutBoundsChoreographer.beginHeightTransition(
                    root, avatarOrbView, ambientBackdrop, hintView);
        }

        if (hasError) {
            setVisualizerVisible(false, animate);
            updateInterruptHint(false, animate);
            subtitleView.setVisibility(View.GONE);
        } else {
            setVisualizerVisible(true, animate);
            subtitleView.renderItems(state.subtitleItems(), state.captionsVisible());
            if (!instantPressActive) {
                renderIdleHintForState(state, animate);
            }
        }
    }

    private boolean handleOrbTouch(@NonNull View v, @NonNull MotionEvent event) {
        AiCallUiState state = latestState;
        if (state == null || !state.live()
                || state.phase() == AiCallUiState.Phase.CONNECTING
                || state.phase() == AiCallUiState.Phase.RECONNECTING) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            instantPressActive = true;
            slideCancelling = false;
            pressDownY = event.getY();
            pressDownUptimeMs = SystemClock.uptimeMillis();
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(120L).start();
            hintView.setTextColor(theme.text1);
            hintView.setText(R.string.ai_call_release_to_send_hint);
            updateInterruptHint(true, true);
            listener.onBeginInstantMessage();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!instantPressActive) {
                return false;
            }
            boolean cancelNow = (pressDownY - event.getY()) > theme.dp(SLIDE_CANCEL_THRESHOLD_DP);
            if (cancelNow != slideCancelling) {
                slideCancelling = cancelNow;
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                hintView.setTextColor(cancelNow ? theme.alert : theme.text1);
                hintView.setText(cancelNow
                        ? R.string.ai_call_slide_cancel_hint
                        : R.string.ai_call_release_to_send_hint);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!instantPressActive) {
                return false;
            }
            boolean shouldCancel = action == MotionEvent.ACTION_CANCEL || slideCancelling;
            long heldMs = SystemClock.uptimeMillis() - pressDownUptimeMs;
            instantPressActive = false;
            slideCancelling = false;
            v.animate().scaleX(1f).scaleY(1f).setDuration(160L).start();
            hintView.setTextColor(theme.text3);
            if (shouldCancel) {
                listener.onCancelInstantMessage();
            } else if (heldMs < MIN_INSTANT_HOLD_MS) {
                // 短按（<200ms）：取消按住录音并显式调用一等打断原语（若正在播报/思考）
                listener.onCancelInstantMessage();
                if (latestState != null && latestState.interruptible()) {
                    listener.onInterrupt();
                }
            } else {
                listener.onCommitInstantMessage();
            }
            if (latestState != null) {
                renderIdleHintForState(latestState, true);
            }
            return true;
        }
        return false;
    }

    private void renderIdleHintForState(@NonNull AiCallUiState state, boolean animate) {
        hintView.setTextColor(theme.text3);
        if (state.phase() == AiCallUiState.Phase.ENDED) {
            hintView.setText(R.string.ai_call_ended_hint);
            updateInterruptHint(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.PAUSED) {
            hintView.setText(R.string.ai_call_paused_hint);
            updateInterruptHint(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.CONNECTED_READY) {
            hintView.setText(R.string.ai_call_press_to_send_hint);
            updateInterruptHint(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.SILENT_LISTENING) {
            hintView.setText(state.visualStreamActive()
                    ? R.string.ai_call_visual_ambient_hint
                    : R.string.ai_call_ambient_hint);
            updateInterruptHint(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.SPEAKING && state.interruptible()) {
            hintView.setText(R.string.ai_call_interrupt_hint);
            updateInterruptHint(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.LISTENING) {
            hintView.setText(R.string.ai_call_free_talk_hint);
            updateInterruptHint(true, animate);
        } else {
            updateInterruptHint(false, animate);
        }
    }

    @NonNull
    private static OrbVisualState mapOrbVisualState(@NonNull AiCallUiState state) {
        if (state.micMuted() && state.live()
                && state.phase() != AiCallUiState.Phase.SPEAKING
                && state.phase() != AiCallUiState.Phase.THINKING
                && state.phase() != AiCallUiState.Phase.CONNECTING
                && state.phase() != AiCallUiState.Phase.RECONNECTING) {
            return OrbVisualState.MUTED;
        }
        return switch (state.phase()) {
            case IDLE -> OrbVisualState.IDLE_READY;
            case STANDBY -> OrbVisualState.WAKEUP_STANDBY;
            case WAKING -> OrbVisualState.WAKING;
            case CONNECTING -> OrbVisualState.CONNECTING;
            case CONNECTED_READY -> OrbVisualState.CONNECTED_READY;
            case RECONNECTING -> OrbVisualState.SUSPENDED;
            case SILENT_LISTENING -> state.visualStreamActive()
                    ? OrbVisualState.VISUAL_OBSERVING
                    : OrbVisualState.SILENT_LISTENING;
            case LISTENING -> OrbVisualState.LISTENING_ACTIVE;
            case THINKING -> OrbVisualState.THINKING;
            case SPEAKING -> OrbVisualState.SPEAKING;
            case MUTED -> OrbVisualState.MUTED;
            case PAUSED -> OrbVisualState.PAUSED;
            case ENDED -> OrbVisualState.ENDED;
            case ERROR, PERMISSION_DENIED -> OrbVisualState.ERROR;
        };
    }

    private void setVisualizerVisible(boolean visible, boolean animate) {
        AppMotion.setVisibilityFadeInvisible(avatarOrbView, visible, animate, true);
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
            case CONNECTED_READY -> 0xFF2CE5A7;
            case LISTENING -> theme.callPalette(AiTheme.CallPhase.LISTENING).auraGlow();
            case SILENT_LISTENING -> 0xFF38B6C8;
            case SPEAKING -> theme.callPalette(AiTheme.CallPhase.SPEAKING).auraGlow();
            case THINKING -> theme.callPalette(AiTheme.CallPhase.THINKING).auraGlow();
            case CONNECTING, WAKING -> theme.callPalette(AiTheme.CallPhase.CONNECTING).auraGlow();
            case RECONNECTING -> theme.warning;
            case ERROR, PERMISSION_DENIED -> theme.alert;
            case IDLE, STANDBY, MUTED, PAUSED, ENDED -> theme.base.idleAura;
        };
        int targetAlpha = switch (phase) {
            case IDLE, STANDBY, MUTED, PAUSED, ENDED -> 0x20;
            case CONNECTED_READY -> 0x34;
            case SILENT_LISTENING -> 0x2E;
            default -> 0x3D;
        };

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

    private void showModelMenu(@NonNull View anchor) {
        Context context = theme.context;
        AiCallUiState state = latestState;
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

        final boolean[] openSettingsAfterDismiss = { false };
        builder.setOnItemClickListener(id -> {
                    if (id == MENU_MODEL_SETTINGS) {
                        openSettingsAfterDismiss[0] = true;
                        return;
                    }
                    int idx = id - MENU_MODEL_BASE;
                    if (idx >= 0 && idx < models.length) {
                        AiVoiceModel chosen = models[idx];
                        if (configured.contains(chosen)) {
                            listener.onSwitchVoiceModel(chosen);
                        } else {
                            openSettingsAfterDismiss[0] = true;
                        }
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
