package com.ggec.iot.ui.ai.call;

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
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleLayoutMath;
import com.ggec.iot.ui.ai.orb.AiAvatarOrbView;
import com.ggec.iot.ui.ai.orb.OrbVisualState;
import com.ggec.iot.ui.design.motion.AppMotion;

/**
 * 通话页组合根容器 (AiCallScreen)：
 * 严格遵循单职责模块化分层架构，仅负责舞台布局装配、系统安全区适配与单向状态分发：
 * <ul>
 *   <li>顶栏：{@link AiCallHeaderView}（左右对称返回与模型切换 + 中央纯净状态时长胶囊）；</li>
 *   <li>光场与形象：{@link AiCallAmbientBackdrop} + {@link AiAvatarOrbView} + {@link AiCallOrbTouchController}；</li>
 *   <li>字幕与舞台联动：{@link AiCallSubtitleView} + {@link AiCallStageChoreographer}；</li>
 *   <li>底部高密度单手操作舱：{@link AiCallDockView}（60dp 紧凑悬浮胶囊，释放超 40dp 纵向舞台）；</li>
 *   <li>弹出路由与模型菜单：{@link AiCallMenus}。</li>
 * </ul>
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

    private static final float VISUALIZER_SIZE_DP = 240f;
    private static final float HEADER_TOP_MARGIN_DP = 4f;
    private static final float DOCK_BOTTOM_MARGIN_DP = 10f;
    private static final float DOCK_MIN_SIDE_MARGIN_DP = 8f;

    private final AiTheme theme;
    private final ConstraintLayout root;
    private final AiCallAmbientBackdrop ambientBackdrop;
    private final AiCallHeaderView headerView;
    private final AiAvatarOrbView avatarOrbView;
    private final AiCallSubtitleView subtitleView;
    private final AiCallErrorView errorView;
    private final AiCallDockView dockView;
    private final AiCallOrbTouchController orbTouchController;
    private final AiCallStageChoreographer stageChoreographer;

    @Nullable
    private AiCallUiState latestState;

    public AiCallScreen(@NonNull AiTheme theme, @NonNull Listener listener) {
        this.theme = theme;
        Context context = theme.context;

        root = new ConstraintLayout(context);
        root.setId(View.generateViewId());
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, theme.callPageStops()));

        int avatarOrbId = View.generateViewId();

        // 0. 同心极光弥散光晕层
        ambientBackdrop = new AiCallAmbientBackdrop(context, theme);
        ambientBackdrop.setId(View.generateViewId());
        int ambientPx = theme.dp(AiCallAmbientBackdrop.SIZE_DP);
        ConstraintLayout.LayoutParams ambientParams = new ConstraintLayout.LayoutParams(ambientPx, ambientPx);
        ambientParams.topToTop = avatarOrbId;
        ambientParams.bottomToBottom = avatarOrbId;
        ambientParams.startToStart = avatarOrbId;
        ambientParams.endToEnd = avatarOrbId;
        root.addView(ambientBackdrop, ambientParams);

        // 1. 顶部极简对称悬浮导航栏
        headerView = new AiCallHeaderView(context, theme, new AiCallHeaderView.Listener() {
            @Override
            public void onClose() {
                listener.onClose();
            }

            @Override
            public void onModelClick(@NonNull View anchor) {
                AiCallMenus.showModelMenu(
                        context, anchor, latestState,
                        listener::onSwitchVoiceModel,
                        listener::onOpenSettings);
            }
        });
        headerView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams headerParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        headerParams.topMargin = theme.dp(HEADER_TOP_MARGIN_DP);
        root.addView(headerView, headerParams);

        // 2. 底部紧凑高密度悬浮玻璃操作舱（60dp 高、内容自适应居中悬浮）
        dockView = new AiCallDockView(context, theme, new AiCallDockView.Listener() {
            @Override
            public void onMicButtonClicked(@NonNull View anchor) {
                if (latestState != null && latestState.privateStreamCapable()) {
                    AiCallMenus.showInputSourceMenu(
                            context, anchor, latestState, listener::onSelectInputSource);
                } else {
                    listener.onToggleMicMute();
                }
            }

            @Override
            public void onOutputButtonClicked(@NonNull View anchor) {
                AiCallMenus.showAudioRouteMenu(
                        context, anchor, latestState, listener::onSelectAudioRoute);
            }

            @Override
            public void onToggleSubtitles() {
                listener.onToggleSubtitles();
            }

            @Override
            public void onToggleTurnPolicy() {
                listener.onToggleTurnPolicy();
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
        dockView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams dockParams = new ConstraintLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dockParams.constrainedWidth = true;
        dockParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
        dockParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        dockParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        int minSidePx = theme.dp(DOCK_MIN_SIDE_MARGIN_DP);
        dockParams.leftMargin = minSidePx;
        dockParams.rightMargin = minSidePx;
        dockParams.bottomMargin = theme.dp(DOCK_BOTTOM_MARGIN_DP);
        root.addView(dockView, dockParams);

        // 3. 悬浮流式字幕抽屉（贴合紧凑操作舱上方 10dp，释放更多可见舞台）
        subtitleView = new AiCallSubtitleView(context, theme);
        subtitleView.setId(View.generateViewId());
        ConstraintLayout.LayoutParams subParams = new ConstraintLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.constrainedHeight = true;
        subParams.bottomToTop = dockView.getId();
        subParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        subParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        subParams.leftMargin = collapsedMarginPx;
        subParams.rightMargin = collapsedMarginPx;
        subParams.bottomMargin = theme.dp(AiCallStageChoreographer.SUBTITLE_BOTTOM_MARGIN_DP);
        root.addView(subtitleView, subParams);

        // 4. 中央统一 AI 形象球体
        avatarOrbView = new AiAvatarOrbView(context);
        avatarOrbView.setId(avatarOrbId);
        avatarOrbView.setClickable(true);
        avatarOrbView.setFocusable(true);
        avatarOrbView.setContentDescription(context.getString(R.string.ai_call_press_to_send_hint));
        int orbPx = theme.dp(VISUALIZER_SIZE_DP);
        ConstraintLayout.LayoutParams orbParams = new ConstraintLayout.LayoutParams(orbPx, orbPx);
        orbParams.topToBottom = headerView.getId();
        orbParams.bottomToTop = dockView.getId();
        orbParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        orbParams.verticalBias = 0.42f;
        orbParams.topMargin = theme.dp(AiTheme.SPACE_S);
        orbParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        root.addView(avatarOrbView, orbParams);

        // 4b. 语境交互提示胶囊
        TextView hintView = createHintView(context);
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
        errParams.bottomToTop = dockView.getId();
        errParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        errParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        errParams.leftMargin = theme.dp(AiTheme.PAGE_INSET * 1.2f);
        errParams.rightMargin = theme.dp(AiTheme.PAGE_INSET * 1.2f);
        root.addView(errorView, errParams);

        // 6. 装配手势控制器与舞台动效编排器
        final AiCallStageChoreographer[] choreographerRef = new AiCallStageChoreographer[1];
        orbTouchController = new AiCallOrbTouchController(
                theme, avatarOrbView, hintView,
                new AiCallOrbTouchController.Callbacks() {
                    @Override
                    public void onInterrupt() {
                        listener.onInterrupt();
                    }

                    @Override
                    public void onBeginInstantMessage() {
                        listener.onBeginInstantMessage();
                    }

                    @Override
                    public void onCommitInstantMessage() {
                        listener.onCommitInstantMessage();
                    }

                    @Override
                    public void onCancelInstantMessage() {
                        listener.onCancelInstantMessage();
                    }

                    @Override
                    public void onPressScaleChanged(float pressScale) {
                        if (choreographerRef[0] != null) {
                            choreographerRef[0].setOrbPressScale(pressScale);
                        }
                    }
                });
        stageChoreographer = new AiCallStageChoreographer(
                theme, root, headerView, dockView, ambientBackdrop,
                avatarOrbView, hintView, subtitleView,
                orbTouchController::setSubtitleExpanded);
        choreographerRef[0] = stageChoreographer;

        applyWindowInsets();
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                destroy();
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
        dockView.render(state);
        errorView.render(state.reason(), state.action());
        ambientBackdrop.render(state.phase());
        avatarOrbView.setOrbState(mapOrbVisualState(state), state.visualStreamActive(), state.meter());

        boolean nextSubVisible = !hasError && state.captionsVisible() && !state.subtitleItems().isEmpty();
        boolean keepSubtitleItems = state.captionsVisible() && !state.subtitleItems().isEmpty();

        AppMotion.setVisibilityFadeInvisible(avatarOrbView, !hasError, animate, true);
        if (nextSubVisible) {
            subtitleView.bindItems(state.subtitleItems());
        }
        stageChoreographer.setSubtitleVisible(nextSubVisible, animate, keepSubtitleItems);
        orbTouchController.onStateRendered(state, hasError, animate);
    }

    public void destroy() {
        ambientBackdrop.cancel();
        orbTouchController.cancel();
        stageChoreographer.cancel();
    }

    @NonNull
    private TextView createHintView(@NonNull Context context) {
        TextView view = theme.text(AiTheme.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
        view.setId(View.generateViewId());
        view.setText(R.string.ai_call_interrupt_hint);
        view.setGravity(Gravity.CENTER);
        view.setPadding(theme.dp(12f), theme.dp(5f), theme.dp(12f), theme.dp(5f));
        view.setBackground(theme.roundedStroke(
                ColorUtils.setAlphaComponent(theme.card, 0x88), 999f, theme.glassStroke, 1f));
        view.setAlpha(0f);
        view.setVisibility(View.INVISIBLE);
        return view;
    }

    private void applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets statusInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());

            ConstraintLayout.LayoutParams hp = (ConstraintLayout.LayoutParams) headerView.getLayoutParams();
            if (hp != null) {
                hp.topMargin = statusInsets.top + theme.dp(HEADER_TOP_MARGIN_DP);
                headerView.setLayoutParams(hp);
            }

            ConstraintLayout.LayoutParams dp = (ConstraintLayout.LayoutParams) dockView.getLayoutParams();
            if (dp != null) {
                dp.bottomMargin = Math.max(navInsets.bottom, 0) + theme.dp(DOCK_BOTTOM_MARGIN_DP);
                dockView.setLayoutParams(dp);
            }
            return insets;
        });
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
}
