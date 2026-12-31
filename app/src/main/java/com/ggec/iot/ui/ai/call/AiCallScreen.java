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
import android.view.ViewTreeObserver;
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
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleLayoutMath;
import com.ggec.iot.ui.ai.orb.AiAvatarOrbView;
import com.ggec.iot.ui.ai.orb.OrbVisualState;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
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
        void onToggleTurnPolicy();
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
    private static final float SUBTITLE_ENTER_SLIDE_DP = 44f;
    private static final float EXPANDED_ORB_TOP_GAP_DP = 8f;
    private static final float EXPANDED_ORB_TO_SUBTITLE_GAP_DP = 12f;
    private static final long MIN_INSTANT_HOLD_MS = 200L;
    private static final long SUBTITLE_ENTER_DURATION_MS = 380L;
    private static final long SUBTITLE_EXIT_DURATION_MS = 280L;
    private static final long SUBTITLE_EXPAND_DURATION_MS = 400L;
    private static final long SUBTITLE_COLLAPSE_DURATION_MS = 360L;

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
    @Nullable
    private ValueAnimator subtitleVisibilityAnimator;
    @Nullable
    private ValueAnimator subtitleExpandAnimator;
    @Nullable
    private ValueAnimator orbGlideAnimator;
    @Nullable
    private ValueAnimator orbPressAnimator;
    @Nullable
    private ViewTreeObserver.OnPreDrawListener pendingSubtitlePreDraw;
    private int currentGlowColor;
    private int currentGlowAlpha;
    private boolean targetSubtitleVisible;
    private boolean subtitleExpanded;
    private float subtitleVisibilityProgress;
    private float subtitleExpandProgress;
    private float orbBaseScale = 1f;
    private float orbPressScale = 1f;
    private float currentAmbientScale = 1f;
    private float currentOrbTranslationY;
    private boolean desiredHintVisible;
    private boolean suppressNextSubtitleLayoutGlide;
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
            public void onToggleTurnPolicy() {
                listener.onToggleTurnPolicy();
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

        // 3. 悬浮歌词式流式字幕区（顶部内嵌展开/收回图标，与顶部 AI 形象联动丝滑缩放与位移动效）
        subtitleView = new AiCallSubtitleView(context, theme);
        subtitleView.setId(View.generateViewId());
        subtitleView.setOnExpandToggleListener(this::toggleSubtitleExpanded);
        ConstraintLayout.LayoutParams subParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.constrainedHeight = true;
        subParams.bottomToTop = controlsView.getId();
        subParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        subParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        subParams.leftMargin = collapsedMarginPx;
        subParams.rightMargin = collapsedMarginPx;
        subParams.bottomMargin = theme.dp(AiTheme.SPACE_L);
        root.addView(subtitleView, subParams);

        // 4. 中央统一 AI 形象（独立锚定在顶栏与底部控制舱之间，由编排器平滑驱动位移与等比例缩放，杜绝字幕显隐/流式增高瞬跳）
        avatarOrbView = new AiAvatarOrbView(context);
        avatarOrbView.setId(avatarOrbId);
        avatarOrbView.setClickable(true);
        avatarOrbView.setFocusable(true);
        avatarOrbView.setContentDescription(context.getString(R.string.ai_call_press_to_send_hint));
        avatarOrbView.setOnTouchListener(this::handleOrbTouch);
        int orbPx = theme.dp(VISUALIZER_SIZE);
        ConstraintLayout.LayoutParams orbParams = new ConstraintLayout.LayoutParams(orbPx, orbPx);
        orbParams.topToBottom = headerView.getId();
        orbParams.bottomToTop = controlsView.getId();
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

        subtitleView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newH = bottom - top;
            int oldH = oldBottom - oldTop;
            if (newH == oldH || subtitleView.getVisibility() != View.VISIBLE) {
                return;
            }
            if (suppressNextSubtitleLayoutGlide) {
                suppressNextSubtitleLayoutGlide = false;
                return;
            }
            if (subtitleVisibilityAnimator != null) {
                applySubtitleVisibilityTransforms(subtitleVisibilityProgress);
                applyOrbAndHintChoreography(-1, false);
            } else if (subtitleExpandAnimator == null && targetSubtitleVisible && !subtitleExpanded) {
                applyOrbAndHintChoreography(-1, oldH > 0 && root.isAttachedToWindow() && root.isLaidOut());
            }
        });

        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if ((bottom - top) != (oldBottom - oldTop) || (right - left) != (oldRight - oldLeft)) {
                if (subtitleExpanded && targetSubtitleVisible && subtitleExpandAnimator == null) {
                    subtitleView.setForcedHeightPx(computeExpandedSubtitleHeightPx());
                }
                applyOrbAndHintChoreography(-1, false);
            }
        });

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                cancelAllAnimators();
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

        if (hasError) {
            setVisualizerVisible(false, animate);
            updateInterruptHint(false, animate);
            setSubtitlePanelVisible(false, animate);
        } else {
            setVisualizerVisible(true, animate);
            if (nextSubVisible) {
                subtitleView.bindItems(state.subtitleItems());
            }
            setSubtitlePanelVisible(nextSubVisible, animate);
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
            animateOrbPressScale(0.94f, 120L);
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
            animateOrbPressScale(1f, 160L);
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
        desiredHintVisible = show;
        applyEffectiveHintVisibility(animate);
    }

    private void applyEffectiveHintVisibility(boolean animate) {
        boolean effective = desiredHintVisible && (instantPressActive || !subtitleExpanded);
        AppMotion.setVisibilityFadeInvisible(hintView, effective, animate, false);
        if (effective) {
            hintView.setAlpha(0.92f);
        }
    }

    private void toggleSubtitleExpanded() {
        if (!targetSubtitleVisible) {
            return;
        }
        setSubtitleExpanded(!subtitleExpanded, root.isAttachedToWindow() && root.isLaidOut());
    }

    private void setSubtitlePanelVisible(boolean show, boolean animate) {
        if (show == targetSubtitleVisible) {
            if (!animate && subtitleVisibilityAnimator == null) {
                if (!show && subtitleView.getVisibility() != View.GONE) {
                    resetSubtitleToHidden();
                    applyOrbAndHintChoreography(-1, false);
                } else if (show && subtitleView.getVisibility() != View.VISIBLE) {
                    subtitleView.setVisibility(View.VISIBLE);
                    applySubtitleVisibilityTransforms(1f);
                    applyOrbAndHintChoreography(-1, false);
                }
            }
            return;
        }
        targetSubtitleVisible = show;

        cancelPendingSubtitlePreDraw();
        if (subtitleVisibilityAnimator != null) {
            subtitleVisibilityAnimator.cancel();
            subtitleVisibilityAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }
        if (!show) {
            subtitleExpanded = false;
            if (subtitleExpandAnimator != null) {
                subtitleExpandAnimator.cancel();
                subtitleExpandAnimator = null;
            }
            subtitleView.setBoundsAnimationActive(false);
            applyEffectiveHintVisibility(animate);
        }

        if (!animate || !root.isAttachedToWindow() || !root.isLaidOut()
                || !ValueAnimator.areAnimatorsEnabled()) {
            subtitleVisibilityProgress = show ? 1f : 0f;
            if (show) {
                subtitleView.setVisibility(View.VISIBLE);
                applySubtitleVisibilityTransforms(1f);
            } else {
                resetSubtitleToHidden();
            }
            applyOrbAndHintChoreography(-1, false);
            return;
        }

        if (show) {
            boolean needsLayout = subtitleView.getVisibility() != View.VISIBLE;
            if (needsLayout) {
                subtitleExpandProgress = 0f;
                subtitleView.setBoundsAnimationActive(false);
                subtitleView.clearAnimatedVisualCrop(AiSubtitleLayoutMath.COLLAPSED_CORNER_RADIUS_DP, 0f);
                subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
                subtitleView.setForcedHeightPx(-1);
                applySubtitleHorizontalMargin(0f);
                subtitleView.setVisibility(View.VISIBLE);
                applySubtitleVisibilityTransforms(subtitleVisibilityProgress);
            }
            Runnable startEnterAnim = () -> {
                if (!targetSubtitleVisible) {
                    return;
                }
                float startVis = subtitleVisibilityProgress;
                float startOrbY = currentOrbTranslationY;
                float startOrbScale = orbBaseScale;
                float startAmbientScale = currentAmbientScale;
                int subH = subtitleView.getHeight();
                float[] endPose = computeTargetOrbPose(subH, 1f, subtitleExpandProgress);
                long duration = Math.max(160L, Math.round(SUBTITLE_ENTER_DURATION_MS * (1f - startVis)));
                ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(duration);
                animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
                final boolean[] cancelled = {false};
                animator.addUpdateListener(anim -> {
                    float t = (float) anim.getAnimatedValue();
                    subtitleVisibilityProgress = AppMotionSpecs.lerp(startVis, 1f, t);
                    applySubtitleVisibilityTransforms(subtitleVisibilityProgress);
                    orbBaseScale = AppMotionSpecs.lerp(startOrbScale, endPose[1], t);
                    currentAmbientScale = AppMotionSpecs.lerp(startAmbientScale, endPose[2], t);
                    ambientBackdrop.setScaleX(currentAmbientScale);
                    ambientBackdrop.setScaleY(currentAmbientScale);
                    applyOrbCompositeScale();
                    applyOrbAndHintTranslationY(AppMotionSpecs.lerp(startOrbY, endPose[0], t));
                });
                animator.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationCancel(Animator animation) {
                        cancelled[0] = true;
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (subtitleVisibilityAnimator == animation) {
                            subtitleVisibilityAnimator = null;
                        }
                        if (!cancelled[0] && targetSubtitleVisible) {
                            subtitleVisibilityProgress = 1f;
                            applySubtitleVisibilityTransforms(1f);
                            orbBaseScale = endPose[1];
                            currentAmbientScale = endPose[2];
                            ambientBackdrop.setScaleX(currentAmbientScale);
                            ambientBackdrop.setScaleY(currentAmbientScale);
                            applyOrbCompositeScale();
                            applyOrbAndHintTranslationY(endPose[0]);
                        }
                    }
                });
                subtitleVisibilityAnimator = animator;
                animator.start();
            };
            if (needsLayout) {
                runOnSubtitlePreDraw(startEnterAnim);
            } else {
                startEnterAnim.run();
            }
        } else {
            if (subtitleView.getVisibility() != View.VISIBLE) {
                resetSubtitleToHidden();
                applyOrbAndHintChoreography(-1, false);
                return;
            }
            float startVis = subtitleVisibilityProgress;
            float startExp = subtitleExpandProgress;
            float startOrbY = currentOrbTranslationY;
            float startOrbScale = orbBaseScale;
            float startAmbientScale = currentAmbientScale;
            float[] endPose = computeTargetOrbPose(0, 0f, 0f);
            long duration = Math.max(140L, Math.round(SUBTITLE_EXIT_DURATION_MS * Math.max(0.25f, startVis)));
            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(duration);
            animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
            final boolean[] cancelled = {false};
            animator.addUpdateListener(anim -> {
                float t = (float) anim.getAnimatedValue();
                subtitleVisibilityProgress = AppMotionSpecs.lerp(startVis, 0f, t);
                subtitleExpandProgress = AppMotionSpecs.lerp(startExp, 0f, t);
                applySubtitleVisibilityTransforms(subtitleVisibilityProgress);
                orbBaseScale = AppMotionSpecs.lerp(startOrbScale, endPose[1], t);
                currentAmbientScale = AppMotionSpecs.lerp(startAmbientScale, endPose[2], t);
                ambientBackdrop.setScaleX(currentAmbientScale);
                ambientBackdrop.setScaleY(currentAmbientScale);
                applyOrbCompositeScale();
                applyOrbAndHintTranslationY(AppMotionSpecs.lerp(startOrbY, endPose[0], t));
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled[0] = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (subtitleVisibilityAnimator == animation) {
                        subtitleVisibilityAnimator = null;
                    }
                    if (!cancelled[0] && !targetSubtitleVisible) {
                        resetSubtitleToHidden();
                        applyOrbAndHintChoreography(-1, false);
                    }
                }
            });
            subtitleVisibilityAnimator = animator;
            animator.start();
        }
    }

    private void setSubtitleExpanded(boolean expanded, boolean animate) {
        if (subtitleExpanded == expanded) {
            return;
        }
        subtitleExpanded = expanded;
        applyEffectiveHintVisibility(animate);

        cancelPendingSubtitlePreDraw();
        if (subtitleExpandAnimator != null) {
            subtitleExpandAnimator.cancel();
            subtitleExpandAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }

        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int expandedMarginPx = theme.dp(AiSubtitleLayoutMath.EXPANDED_HORIZONTAL_MARGIN_DP);
        float maxSideInsetPx = Math.max(0, collapsedMarginPx - expandedMarginPx);
        int collapsedCardWidthPx = Math.max(0, root.getWidth() - collapsedMarginPx * 2);
        int expandedHeightPx = computeExpandedSubtitleHeightPx();
        int collapsedHeightPx = subtitleView.measureNaturalCollapsedHeight(collapsedCardWidthPx);
        int maxTopClipPx = Math.max(0, expandedHeightPx - collapsedHeightPx);

        if (!animate || !root.isAttachedToWindow() || !root.isLaidOut()
                || !ValueAnimator.areAnimatorsEnabled()) {
            subtitleExpandProgress = expanded ? 1f : 0f;
            suppressNextSubtitleLayoutGlide = true;
            subtitleView.setBoundsAnimationActive(false);
            subtitleView.clearAnimatedVisualCrop(
                    AiSubtitleLayoutMath.computeCornerRadiusDp(subtitleExpandProgress),
                    subtitleExpandProgress);
            subtitleView.setHorizontalInnerPaddingDp(expanded
                    ? AiSubtitleLayoutMath.EXPANDED_INNER_PADDING_DP
                    : AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(expanded ? expandedHeightPx : -1);
            applySubtitleHorizontalMargin(subtitleExpandProgress);
            applyOrbAndHintChoreography(expanded ? expandedHeightPx : collapsedHeightPx, false);
            return;
        }

        // 零 requestLayout + 零折行刷新 + PreDraw 帧同步轨迹展开/收起：
        // 1. 展开态与收起态的「外边距+内边距」之和恒定（34dp），文本宽度永不变化、零刷新重排；
        // 2. 展开前一次性切至展开布局，等待首帧 PreDraw 布局落定后再启动时钟，防止布局耗时吃掉前段轨迹；
        // 3. 收起期间全程保持展开布局推进 GPU 裁切边界，动画末帧一次性无缝交回 WRAP_CONTENT。
        subtitleView.setBoundsAnimationActive(true);
        boolean needsExpandLayout = expanded && subtitleView.getHeight() != expandedHeightPx;
        if (expanded) {
            suppressNextSubtitleLayoutGlide = true;
            subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.EXPANDED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(expandedHeightPx);
            applySubtitleHorizontalMargin(1f);
        }

        float startExp = subtitleExpandProgress;
        float endExp = expanded ? 1f : 0f;
        float startTopClip = maxTopClipPx * (1f - startExp);
        float endTopClip = maxTopClipPx * (1f - endExp);
        float startSideInset = maxSideInsetPx * (1f - startExp);
        float endSideInset = maxSideInsetPx * (1f - endExp);

        float startOrbY = currentOrbTranslationY;
        float startOrbScale = orbBaseScale;
        float startAmbientScale = currentAmbientScale;
        float[] endOrbPose = computeTargetOrbPose(
                expanded ? expandedHeightPx : collapsedHeightPx,
                subtitleVisibilityProgress,
                endExp);
        float endOrbY = endOrbPose[0];
        float endOrbScale = endOrbPose[1];
        float endAmbientScale = endOrbPose[2];

        subtitleView.setAnimatedVisualCrop(
                startTopClip,
                startSideInset,
                AiSubtitleLayoutMath.computeCornerRadiusDp(startExp),
                startExp);

        Runnable startExpandAnim = () -> {
            if (subtitleExpanded != expanded || !targetSubtitleVisible) {
                return;
            }
            subtitleView.setAnimatedVisualCrop(
                    startTopClip,
                    startSideInset,
                    AiSubtitleLayoutMath.computeCornerRadiusDp(startExp),
                    startExp);
            long duration = expanded ? SUBTITLE_EXPAND_DURATION_MS : SUBTITLE_COLLAPSE_DURATION_MS;
            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(duration);
            animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
            final boolean[] cancelled = {false};
            animator.addUpdateListener(anim -> {
                float t = (float) anim.getAnimatedValue();
                subtitleExpandProgress = AppMotionSpecs.lerp(startExp, endExp, t);
                float frameTopClip = AppMotionSpecs.lerp(startTopClip, endTopClip, t);
                float frameSideInset = AppMotionSpecs.lerp(startSideInset, endSideInset, t);
                subtitleView.setAnimatedVisualCrop(
                        frameTopClip,
                        frameSideInset,
                        AiSubtitleLayoutMath.computeCornerRadiusDp(subtitleExpandProgress),
                        subtitleExpandProgress);

                orbBaseScale = AppMotionSpecs.lerp(startOrbScale, endOrbScale, t);
                currentAmbientScale = AppMotionSpecs.lerp(startAmbientScale, endAmbientScale, t);
                ambientBackdrop.setScaleX(currentAmbientScale);
                ambientBackdrop.setScaleY(currentAmbientScale);
                applyOrbCompositeScale();
                applyOrbAndHintTranslationY(AppMotionSpecs.lerp(startOrbY, endOrbY, t));
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled[0] = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (subtitleExpandAnimator == animation) {
                        subtitleExpandAnimator = null;
                    }
                    if (!cancelled[0]) {
                        subtitleExpandProgress = endExp;
                        subtitleView.setBoundsAnimationActive(false);
                        subtitleView.clearAnimatedVisualCrop(
                                AiSubtitleLayoutMath.computeCornerRadiusDp(endExp),
                                endExp);
                        if (!expanded) {
                            suppressNextSubtitleLayoutGlide = true;
                            subtitleView.setHorizontalInnerPaddingDp(
                                    AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
                            subtitleView.setForcedHeightPx(-1);
                            applySubtitleHorizontalMargin(0f);
                        }
                        orbBaseScale = endOrbScale;
                        currentAmbientScale = endAmbientScale;
                        ambientBackdrop.setScaleX(currentAmbientScale);
                        ambientBackdrop.setScaleY(currentAmbientScale);
                        applyOrbCompositeScale();
                        applyOrbAndHintTranslationY(endOrbY);
                    }
                }
            });
            subtitleExpandAnimator = animator;
            animator.start();
        };

        if (needsExpandLayout) {
            runOnSubtitlePreDraw(startExpandAnim);
        } else {
            startExpandAnim.run();
        }
    }

    private void resetSubtitleToHidden() {
        cancelPendingSubtitlePreDraw();
        subtitleVisibilityProgress = 0f;
        subtitleExpandProgress = 0f;
        subtitleExpanded = false;
        suppressNextSubtitleLayoutGlide = false;
        subtitleView.setBoundsAnimationActive(false);
        subtitleView.clearAnimatedVisualCrop(AiSubtitleLayoutMath.COLLAPSED_CORNER_RADIUS_DP, 0f);
        subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
        subtitleView.setVisibility(View.GONE);
        subtitleView.setAlpha(1f);
        subtitleView.setTranslationY(0f);
        subtitleView.setScaleX(1f);
        subtitleView.setScaleY(1f);
        subtitleView.setForcedHeightPx(-1);
        applySubtitleHorizontalMargin(0f);
        if (latestState == null || !latestState.captionsVisible() || latestState.subtitleItems().isEmpty()) {
            subtitleView.clearItems();
        }
    }

    private void runOnSubtitlePreDraw(@NonNull Runnable action) {
        cancelPendingSubtitlePreDraw();
        ViewTreeObserver vto = subtitleView.getViewTreeObserver();
        if (!vto.isAlive()) {
            action.run();
            return;
        }
        ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (pendingSubtitlePreDraw == this) {
                    pendingSubtitlePreDraw = null;
                }
                ViewTreeObserver currentVto = subtitleView.getViewTreeObserver();
                if (currentVto.isAlive()) {
                    currentVto.removeOnPreDrawListener(this);
                }
                action.run();
                return true;
            }
        };
        pendingSubtitlePreDraw = listener;
        vto.addOnPreDrawListener(listener);
    }

    private void cancelPendingSubtitlePreDraw() {
        if (pendingSubtitlePreDraw != null) {
            ViewTreeObserver vto = subtitleView.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(pendingSubtitlePreDraw);
            }
            pendingSubtitlePreDraw = null;
        }
    }

    private void applySubtitleVisibilityTransforms(float vis) {
        float clamped = AppMotionSpecs.clamp01(vis);
        float slideOffsetPx = theme.dp(SUBTITLE_ENTER_SLIDE_DP);
        float cardScale = AppMotionSpecs.lerp(0.94f, 1f, clamped);
        int w = subtitleView.getWidth();
        int h = subtitleView.getHeight();
        if (w > 0) {
            subtitleView.setPivotX(w * 0.5f);
        }
        if (h > 0) {
            subtitleView.setPivotY(h);
        }
        subtitleView.setAlpha(clamped);
        subtitleView.setTranslationY(AppMotionSpecs.lerp(slideOffsetPx, 0f, clamped));
        subtitleView.setScaleX(cardScale);
        subtitleView.setScaleY(cardScale);
    }

    private void applySubtitleHorizontalMargin(float expandProgress) {
        ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) subtitleView.getLayoutParams();
        if (lp == null) {
            return;
        }
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int expandedMarginPx = theme.dp(AiSubtitleLayoutMath.EXPANDED_HORIZONTAL_MARGIN_DP);
        int marginPx = AiSubtitleLayoutMath.computeHorizontalMarginPx(
                collapsedMarginPx, expandedMarginPx, expandProgress);
        if (lp.leftMargin != marginPx || lp.rightMargin != marginPx) {
            lp.leftMargin = marginPx;
            lp.rightMargin = marginPx;
            subtitleView.setLayoutParams(lp);
        }
    }

    private int computeExpandedSubtitleHeightPx() {
        int headerBottom = headerView.getBottom();
        int controlsTop = controlsView.getTop();
        int stageHeight = Math.max(0, controlsTop - headerBottom);
        return AiSubtitleLayoutMath.computeExpandedSubtitleHeightPx(
                stageHeight,
                theme.dp(AiSubtitleLayoutMath.EXPANDED_ORB_SIZE_DP),
                theme.dp(EXPANDED_ORB_TOP_GAP_DP),
                theme.dp(EXPANDED_ORB_TO_SUBTITLE_GAP_DP),
                theme.dp(AiTheme.SPACE_L),
                theme.dp(AiCallSubtitleView.MAX_HEIGHT_DP));
    }

    private float[] computeTargetOrbPose(int subHeightPx, float visProgress, float expProgress) {
        int orbLayoutH = avatarOrbView.getHeight();
        int controlsTop = controlsView.getTop();
        int headerBottom = headerView.getBottom();
        if (orbLayoutH <= 0 || controlsTop <= headerBottom) {
            return new float[]{0f, 1f, 1f};
        }
        int subBottomMarginPx = theme.dp(AiTheme.SPACE_L);
        float stageTopY = headerBottom + theme.dp(EXPANDED_ORB_TOP_GAP_DP);
        float subtitleTopY = controlsTop - subBottomMarginPx - subHeightPx - theme.dp(EXPANDED_ORB_TO_SUBTITLE_GAP_DP);
        float collapsedAvailableAboveSub = Math.max(0f,
                controlsTop - subBottomMarginPx - Math.min(subHeightPx, theme.dp(AiCallSubtitleView.MAX_HEIGHT_DP)) - stageTopY);

        float targetScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutH,
                theme.dp(AiSubtitleLayoutMath.EXPANDED_ORB_SIZE_DP),
                collapsedAvailableAboveSub,
                theme.dp(AiTheme.SPACE_M),
                visProgress,
                expProgress);

        float layoutCenterY = (avatarOrbView.getTop() + avatarOrbView.getBottom()) * 0.5f;
        float targetCenterY = AiSubtitleLayoutMath.computeOrbTargetCenterY(
                layoutCenterY,
                stageTopY,
                subtitleTopY,
                orbLayoutH * targetScale,
                visProgress,
                expProgress);
        float targetTranslationY = targetCenterY - layoutCenterY;
        float targetAmbientScale = AiSubtitleLayoutMath.computeAmbientTargetScale(visProgress, expProgress);
        return new float[]{targetTranslationY, targetScale, targetAmbientScale};
    }

    private void applyOrbAndHintChoreography(int overrideSubHeightPx, boolean smoothGlide) {
        int orbLayoutH = avatarOrbView.getHeight();
        int controlsTop = controlsView.getTop();
        int headerBottom = headerView.getBottom();
        if (orbLayoutH <= 0 || controlsTop <= headerBottom) {
            return;
        }
        int subHeightPx;
        if (overrideSubHeightPx >= 0) {
            subHeightPx = overrideSubHeightPx;
        } else if (subtitleView.getVisibility() == View.VISIBLE && subtitleView.getHeight() > 0) {
            subHeightPx = subtitleView.getHeight();
        } else if (subtitleVisibilityProgress > 0f) {
            int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
            subHeightPx = subtitleView.measureNaturalCollapsedHeight(
                    Math.max(0, root.getWidth() - collapsedMarginPx * 2));
        } else {
            subHeightPx = 0;
        }

        float[] pose = computeTargetOrbPose(subHeightPx, subtitleVisibilityProgress, subtitleExpandProgress);
        float targetTranslationY = pose[0];
        orbBaseScale = pose[1];
        currentAmbientScale = pose[2];

        ambientBackdrop.setScaleX(currentAmbientScale);
        ambientBackdrop.setScaleY(currentAmbientScale);
        applyOrbCompositeScale();

        if (!smoothGlide || !ValueAnimator.areAnimatorsEnabled()
                || Math.abs(targetTranslationY - currentOrbTranslationY) < 1f) {
            if (orbGlideAnimator != null) {
                orbGlideAnimator.cancel();
                orbGlideAnimator = null;
            }
            applyOrbAndHintTranslationY(targetTranslationY);
            return;
        }

        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }
        float startY = currentOrbTranslationY;
        ValueAnimator glide = ValueAnimator.ofFloat(startY, targetTranslationY);
        glide.setDuration(AppTokens.DURATION_HEIGHT);
        glide.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        glide.addUpdateListener(anim -> applyOrbAndHintTranslationY((float) anim.getAnimatedValue()));
        glide.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (orbGlideAnimator == animation) {
                    orbGlideAnimator = null;
                }
            }
        });
        orbGlideAnimator = glide;
        glide.start();
    }

    private void applyOrbAndHintTranslationY(float translationY) {
        currentOrbTranslationY = translationY;
        avatarOrbView.setTranslationY(translationY);
        ambientBackdrop.setTranslationY(translationY);

        int orbLayoutH = avatarOrbView.getHeight();
        if (orbLayoutH > 0 && hintView.getTop() > 0) {
            float layoutCenterY = (avatarOrbView.getTop() + avatarOrbView.getBottom()) * 0.5f;
            float visualOrbBottom = layoutCenterY + translationY + (orbLayoutH * orbBaseScale) * 0.5f;
            float desiredHintTop = visualOrbBottom + theme.dp(AiTheme.SPACE_XS);
            hintView.setTranslationY(desiredHintTop - hintView.getTop());
        }
    }

    private void applyOrbCompositeScale() {
        float finalScale = orbBaseScale * orbPressScale;
        avatarOrbView.setScaleX(finalScale);
        avatarOrbView.setScaleY(finalScale);
    }

    private void animateOrbPressScale(float targetScale, long durationMs) {
        if (orbPressAnimator != null) {
            orbPressAnimator.cancel();
            orbPressAnimator = null;
        }
        if (!avatarOrbView.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled() || durationMs <= 0L) {
            orbPressScale = targetScale;
            applyOrbCompositeScale();
            return;
        }
        float startScale = orbPressScale;
        ValueAnimator anim = ValueAnimator.ofFloat(startScale, targetScale);
        anim.setDuration(durationMs);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        anim.addUpdateListener(a -> {
            orbPressScale = (float) a.getAnimatedValue();
            applyOrbCompositeScale();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (orbPressAnimator == animation) {
                    orbPressAnimator = null;
                }
            }
        });
        orbPressAnimator = anim;
        anim.start();
    }

    private void cancelAllAnimators() {
        cancelPendingSubtitlePreDraw();
        if (ambientAnimator != null) {
            ambientAnimator.cancel();
            ambientAnimator = null;
        }
        if (subtitleVisibilityAnimator != null) {
            subtitleVisibilityAnimator.cancel();
            subtitleVisibilityAnimator = null;
        }
        if (subtitleExpandAnimator != null) {
            subtitleExpandAnimator.cancel();
            subtitleExpandAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }
        if (orbPressAnimator != null) {
            orbPressAnimator.cancel();
            orbPressAnimator = null;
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
        cancelAllAnimators();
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
