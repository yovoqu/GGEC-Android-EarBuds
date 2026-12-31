package com.ggec.iot.ui.ai.orb;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 应用内全局 GGEC Bot AI 悬浮球宿主容器（自底而上解耦的全屏透传浮层 + 2D 物理弹簧贴边架构）：
 * <ul>
 *   <li>全屏非拦截 {@link FrameLayout} 浮层 + 零 {@code requestLayout} 纯 {@code translationX/Y} 驱动，
 *       彻底消除旧版 {@code Gravity} 翻转与 {@code topMargin} 叠加导致的瞬移抖动，且气泡伸缩永不推挤球体；</li>
 *   <li>四边自由贴边（左 / 右 / 上 / 下安全区任意位置）：拖拽区间内 1:1 跟手、越界渐近橡皮筋阻尼、
 *       松手结合 {@link VelocityTracker} 二维惯性速度投影并通过 {@link OrbSpring2D} 精确求解弹性贴边轨迹；</li>
 *   <li>完整微动效编排：按压缩放、拖拽抬起浮空感与阴影增强、速度耦合微倾角、双眸随拖动方向扫视、
 *       贴边轻触微挤压回弹与轻触觉反馈、跨页无缝承接与独立锚定绽放气泡/快捷胶囊；</li>
 *   <li>动态监听 {@link WindowInsetsCompat} 与视口尺寸变化，软键盘弹出/旋转时临界阻尼平滑避让。</li>
 * </ul>
 */
public final class AiOrbOverlayHost {

    private static final String TAG_HOST = "ai_orb_host";
    private static final float ORB_SIZE_DP = 68f;
    /** 球体视图内置 10dp 光晕留白，水平 2dp 外边距即让核心球体贴近屏幕边缘 12dp（光环 8.8dp）且零裁切。 */
    private static final float EDGE_MARGIN_X_DP = 2f;
    private static final float EDGE_MARGIN_Y_DP = 6f;
    private static final float SAFE_SATELLITE_MARGIN_DP = 10f;
    private static final float SATELLITE_GAP_DP = 4f;
    private static final float SATELLITE_SLIDE_DP = 10f;
    private static final float RUBBER_BAND_MAX_DP = 28f;
    private static final float RESTING_ELEVATION_DP = 6f;
    private static final float DRAG_ELEVATION_DP = 14f;
    private static final float LIFT_SCALE = 1.08f;
    private static final float PRESS_SCALE = 0.92f;
    private static final float MAX_TILT_DEG = 9f;
    private static final float IMPACT_SPEED_THRESHOLD_DP = 220f;
    private static final long LONG_PRESS_MS = 420L;
    private static final long SEAMLESS_TRANSFER_WINDOW_MS = 600L;

    public interface Actions {
        void onTapOrb();

        void onTogglePause();

        void onToggleMute();

        void onInterrupt();

        void onStopSession();

        void onSwipeDismissBubble();
    }

    /** 跨 Activity 持久化悬浮球自由贴边方位与沿边连续比例。 */
    public static final class DockPosition {
        @NonNull
        OrbDockGeometry.Edge edge = OrbDockGeometry.Edge.RIGHT;
        float fraction = 0.22f;
        long lastDetachedElapsedMs = 0L;
    }

    private final Activity activity;
    private final AiTheme theme;
    private final DockPosition dock;
    private final Actions actions;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FrameLayout overlayRoot;
    private final AiAvatarOrbView orbView;
    private final AiOrbBubbleView bubbleView;
    private final AiOrbQuickPillView quickPillView;

    private final int defaultOrbSizePx;
    private final float edgeMarginXPx;
    private final float edgeMarginYPx;
    private final float safeSatelliteMarginPx;
    private final float satelliteGapPx;
    private final float satelliteSlidePx;
    private final float rubberBandMaxPx;
    private final float restingElevationPx;
    private final float dragElevationPx;
    private final float impactSpeedThresholdPx;
    private final float maxFlingVelocityPx;

    private boolean attached;
    private boolean positioned;
    private boolean dragging;
    private boolean bubbleSuppressedDuringDrag;
    private boolean currentMuted;
    private boolean currentPaused;

    private float currentOrbX;
    private float currentOrbY;
    private float currentTiltDeg;
    private float orbScaleX = 1f;
    private float orbScaleY = 1f;

    private int insetLeft;
    private int insetTop;
    private int insetRight;
    private int insetBottom;

    @Nullable
    private OrbUiState lastUiState;
    @Nullable
    private ValueAnimator springAnimator;
    @Nullable
    private ValueAnimator scaleAnimator;
    @Nullable
    private ValueAnimator elevationAnimator;
    @Nullable
    private ValueAnimator entranceAnimator;
    @Nullable
    private ViewTreeObserver.OnPreDrawListener pendingPreDrawListener;

    private final View.OnLayoutChangeListener rootLayoutChangeListener =
            (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (!attached) {
                    return;
                }
                int newW = right - left;
                int newH = bottom - top;
                int oldW = oldRight - oldLeft;
                int oldH = oldBottom - oldTop;
                if (newW > 0 && newH > 0) {
                    if (!positioned) {
                        placeInitialOrb(false);
                    } else if (newW != oldW || newH != oldH) {
                        reflowOrbForViewportChange();
                    }
                }
            };

    public AiOrbOverlayHost(
            @NonNull Activity activity,
            @NonNull DockPosition dock,
            @NonNull Actions actions) {
        this.activity = activity;
        this.theme = AiTheme.of(activity);
        this.dock = dock;
        this.actions = actions;

        this.defaultOrbSizePx = theme.dp(ORB_SIZE_DP);
        this.edgeMarginXPx = theme.dpf(EDGE_MARGIN_X_DP);
        this.edgeMarginYPx = theme.dpf(EDGE_MARGIN_Y_DP);
        this.safeSatelliteMarginPx = theme.dpf(SAFE_SATELLITE_MARGIN_DP);
        this.satelliteGapPx = theme.dpf(SATELLITE_GAP_DP);
        this.satelliteSlidePx = theme.dpf(SATELLITE_SLIDE_DP);
        this.rubberBandMaxPx = theme.dpf(RUBBER_BAND_MAX_DP);
        this.restingElevationPx = theme.dpf(RESTING_ELEVATION_DP);
        this.dragElevationPx = theme.dpf(DRAG_ELEVATION_DP);
        this.impactSpeedThresholdPx = theme.dpf(IMPACT_SPEED_THRESHOLD_DP);
        this.maxFlingVelocityPx = ViewConfiguration.get(activity).getScaledMaximumFlingVelocity();

        overlayRoot = new FrameLayout(activity);
        overlayRoot.setTag(TAG_HOST);
        overlayRoot.setClickable(false);
        overlayRoot.setFocusable(false);
        overlayRoot.setClipChildren(false);
        overlayRoot.setClipToPadding(false);

        bubbleView = new AiOrbBubbleView(activity, theme, actions::onTapOrb, actions::onSwipeDismissBubble);
        bubbleView.setOnBoundsChangedListener(() -> repositionSatellite(bubbleView));

        quickPillView = new AiOrbQuickPillView(activity, theme, new AiOrbQuickPillView.ActionListener() {
            @Override
            public void onTogglePause() {
                restoreBubbleFromLastState();
                actions.onTogglePause();
            }

            @Override
            public void onToggleMute() {
                restoreBubbleFromLastState();
                actions.onToggleMute();
            }

            @Override
            public void onInterrupt() {
                restoreBubbleFromLastState();
                actions.onInterrupt();
            }

            @Override
            public void onStopSession() {
                actions.onStopSession();
            }
        });
        quickPillView.setOnBoundsChangedListener(() -> repositionSatellite(quickPillView));

        orbView = new AiAvatarOrbView(activity);
        orbView.setContentDescription(activity.getString(R.string.ai_floating_orb_desc));
        orbView.setElevation(restingElevationPx);
        installGestures(orbView);

        FrameLayout.LayoutParams wrapTopStart = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        overlayRoot.addView(bubbleView, wrapTopStart);
        overlayRoot.addView(quickPillView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
        overlayRoot.addView(orbView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
    }

    public void render(@NonNull OrbUiState state) {
        lastUiState = state;
        if (!state.isVisible()) {
            detach();
            return;
        }
        currentMuted = state.muted();
        currentPaused = state.paused();
        ensureAttached();
        orbView.setOrbState(state.visualState(), state.hasVideo(), state.audioLevel());
        if (quickPillView.isShowing() || dragging || bubbleSuppressedDuringDrag) {
            bubbleView.render(state.visualState(), null, false, null, false);
        } else {
            renderBubbleAndPosition(state);
        }
    }

    public void detach() {
        mainHandler.removeCallbacksAndMessages(null);
        cancelAllHostAnimators();
        removePendingPreDraw();
        quickPillView.hideImmediately();
        bubbleView.hideImmediately();
        orbView.setGazeOffset(0f, 0f);
        dragging = false;
        bubbleSuppressedDuringDrag = false;
        if (!attached) {
            return;
        }
        dock.lastDetachedElapsedMs = SystemClock.elapsedRealtime();
        attached = false;
        positioned = false;
        overlayRoot.removeOnLayoutChangeListener(rootLayoutChangeListener);
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot, null);
        if (overlayRoot.getParent() instanceof ViewGroup parent) {
            parent.removeView(overlayRoot);
        }
    }

    private void ensureAttached() {
        if (attached || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (!(decor instanceof ViewGroup root)) {
            return;
        }
        View stale = root.findViewWithTag(TAG_HOST);
        if (stale != null && stale != overlayRoot) {
            root.removeView(stale);
        }
        FrameLayout.LayoutParams hostLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(overlayRoot, hostLp);
        attached = true;
        positioned = false;

        readInsetsFrom(ViewCompat.getRootWindowInsets(root));
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot, (v, insets) -> {
            if (readInsetsFrom(insets) && attached && positioned) {
                reflowOrbForViewportChange();
            }
            return insets;
        });
        overlayRoot.addOnLayoutChangeListener(rootLayoutChangeListener);

        boolean animateEntrance = shouldAnimateEntrance();
        if (root.getWidth() > 0 && root.getHeight() > 0) {
            placeInitialOrb(animateEntrance);
        } else {
            // 首帧布局完成前保持透明并挂 PreDraw，彻底杜绝 (0, 0) 闪现
            overlayRoot.setAlpha(0f);
            removePendingPreDraw();
            pendingPreDrawListener = new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (!attached) {
                        removePendingPreDraw();
                        return true;
                    }
                    if (overlayRoot.getWidth() > 0 && overlayRoot.getHeight() > 0) {
                        removePendingPreDraw();
                        overlayRoot.setAlpha(1f);
                        placeInitialOrb(animateEntrance);
                    }
                    return true;
                }
            };
            overlayRoot.getViewTreeObserver().addOnPreDrawListener(pendingPreDrawListener);
        }
    }

    private boolean shouldAnimateEntrance() {
        long elapsed = SystemClock.elapsedRealtime() - dock.lastDetachedElapsedMs;
        return dock.lastDetachedElapsedMs <= 0L || elapsed > SEAMLESS_TRANSFER_WINDOW_MS;
    }

    private void placeInitialOrb(boolean animateEntrance) {
        OrbDockGeometry.Bounds bounds = computeCurrentBounds();
        if (bounds == null) {
            return;
        }
        OrbDockGeometry.Point target = OrbDockGeometry.pointForDock(dock.edge, dock.fraction, bounds);
        currentOrbX = target.x();
        currentOrbY = target.y();
        currentTiltDeg = 0f;
        orbScaleX = 1f;
        orbScaleY = 1f;
        positioned = true;
        applyOrbTransform();
        repositionAllSatellites();

        if (animateEntrance && ValueAnimator.areAnimatorsEnabled()) {
            playEntranceAnimation(dock.edge);
        } else {
            orbView.setAlpha(1f);
        }
    }

    private void playEntranceAnimation(@NonNull OrbDockGeometry.Edge edge) {
        if (entranceAnimator != null) {
            entranceAnimator.cancel();
            entranceAnimator = null;
        }
        float slidePx = theme.dpf(14f);
        float offsetX = switch (edge) {
            case LEFT -> -slidePx;
            case RIGHT -> slidePx;
            case TOP, BOTTOM -> 0f;
        };
        float offsetY = switch (edge) {
            case TOP -> -slidePx;
            case BOTTOM -> slidePx;
            case LEFT, RIGHT -> 0f;
        };
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(AppTokens.DURATION_NORMAL);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            float p = (float) a.getAnimatedValue();
            float inv = 1f - p;
            float s = 0.72f + 0.28f * p;
            orbView.setAlpha(p);
            orbView.setScaleX(s);
            orbView.setScaleY(s);
            orbView.setTranslationX(currentOrbX + offsetX * inv);
            orbView.setTranslationY(currentOrbY + offsetY * inv);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
                orbView.setAlpha(1f);
                applyOrbTransform();
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (entranceAnimator == animation) {
                    entranceAnimator = null;
                }
                if (!cancelled[0]) {
                    orbView.setAlpha(1f);
                    orbScaleX = 1f;
                    orbScaleY = 1f;
                    applyOrbTransform();
                }
            }
        });
        entranceAnimator = anim;
        anim.start();
    }

    private void reflowOrbForViewportChange() {
        if (dragging) {
            return;
        }
        OrbDockGeometry.Bounds bounds = computeCurrentBounds();
        if (bounds == null) {
            return;
        }
        OrbDockGeometry.Point target = OrbDockGeometry.pointForDock(dock.edge, dock.fraction, bounds);
        float dist = (float) Math.hypot(target.x() - currentOrbX, target.y() - currentOrbY);
        if (dist < 1f) {
            currentOrbX = target.x();
            currentOrbY = target.y();
            applyOrbTransform();
            repositionAllSatellites();
            return;
        }
        startSpringTo(
                target.x(),
                target.y(),
                0f,
                0f,
                dock.edge,
                OrbSpring2D.REFLOW_STIFFNESS,
                OrbSpring2D.REFLOW_DAMPING_RATIO,
                false);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void installGestures(@NonNull View dragHandle) {
        final float touchSlop = Math.max(theme.dpf(8f), ViewConfiguration.get(activity).getScaledTouchSlop());
        dragHandle.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private float dragStartOrbX;
            private float dragStartOrbY;
            private boolean caughtMidFlight;
            private boolean longPressTriggered;
            @Nullable
            private VelocityTracker velocityTracker;

            private final Runnable longPressTask = () -> {
                if (!dragging && attached) {
                    longPressTriggered = true;
                    dragHandle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    animateOrbScale(1f, 1f, 180L, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
                    if (quickPillView.isShowing()) {
                        hideQuickPillAndRestoreBubble();
                    } else {
                        bubbleView.render(OrbVisualState.HIDDEN, null, false, null, false);
                        quickPillView.show(currentMuted, currentPaused);
                        repositionSatellite(quickPillView);
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        caughtMidFlight = springAnimator != null;
                        cancelSpringAnimator();
                        if (entranceAnimator != null) {
                            entranceAnimator.cancel();
                            entranceAnimator = null;
                        }
                        orbView.setAlpha(1f);
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        dragStartOrbX = currentOrbX;
                        dragStartOrbY = currentOrbY;
                        dragging = false;
                        longPressTriggered = false;
                        recycleTracker();
                        velocityTracker = VelocityTracker.obtain();
                        velocityTracker.addMovement(e);
                        animateOrbScale(PRESS_SCALE, PRESS_SCALE, 100L, AppMotionSpecs.Curves.SOFT_DECELERATE);
                        mainHandler.removeCallbacks(longPressTask);
                        mainHandler.postDelayed(longPressTask, LONG_PRESS_MS);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (velocityTracker != null) {
                            velocityTracker.addMovement(e);
                        }
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && Math.hypot(dx, dy) > touchSlop) {
                            dragging = true;
                            mainHandler.removeCallbacks(longPressTask);
                            dragHandle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            quickPillView.hide();
                            bubbleSuppressedDuringDrag = true;
                            bubbleView.render(OrbVisualState.HIDDEN, null, false, null, false);
                            animateOrbScale(LIFT_SCALE, LIFT_SCALE, 140L,
                                    AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
                            animateOrbElevation(dragElevationPx, 140L);
                        }
                        if (dragging) {
                            OrbDockGeometry.Bounds bounds = computeCurrentBounds();
                            float rawX = dragStartOrbX + dx;
                            float rawY = dragStartOrbY + dy;
                            if (bounds != null) {
                                currentOrbX = OrbDockGeometry.applyRubberBand(
                                        rawX, bounds.minX(), bounds.maxX(), rubberBandMaxPx);
                                currentOrbY = OrbDockGeometry.applyRubberBand(
                                        rawY, bounds.minY(), bounds.maxY(), rubberBandMaxPx);
                            } else {
                                currentOrbX = rawX;
                                currentOrbY = rawY;
                            }
                            if (velocityTracker != null) {
                                velocityTracker.computeCurrentVelocity(1000, maxFlingVelocityPx);
                                float vx = velocityTracker.getXVelocity();
                                float vy = velocityTracker.getYVelocity();
                                updateDynamicTiltAndGaze(vx, vy, 0.24f);
                            }
                            applyOrbTransform();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longPressTask);
                        float vx = 0f;
                        float vy = 0f;
                        if (velocityTracker != null) {
                            velocityTracker.addMovement(e);
                            velocityTracker.computeCurrentVelocity(1000, maxFlingVelocityPx);
                            vx = velocityTracker.getXVelocity();
                            vy = velocityTracker.getYVelocity();
                            recycleTracker();
                        }
                        if (dragging) {
                            dragging = false;
                            caughtMidFlight = false;
                            snapToFreeEdge(vx, vy);
                        } else {
                            animateOrbScale(1f, 1f, 160L, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
                            boolean wasMidFlight = caughtMidFlight;
                            caughtMidFlight = false;
                            if (wasMidFlight) {
                                snapToFreeEdge(0f, 0f);
                            }
                            if (!longPressTriggered) {
                                if (quickPillView.isShowing()) {
                                    hideQuickPillAndRestoreBubble();
                                } else {
                                    actions.onTapOrb();
                                }
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressTask);
                        recycleTracker();
                        if (dragging || caughtMidFlight) {
                            dragging = false;
                            caughtMidFlight = false;
                            snapToFreeEdge(0f, 0f);
                        } else {
                            animateOrbScale(1f, 1f, 150L, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
                        }
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }

            private void recycleTracker() {
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
            }
        });
    }

    private void snapToFreeEdge(float vxPxPerSec, float vyPxPerSec) {
        OrbDockGeometry.Bounds bounds = computeCurrentBounds();
        animateOrbElevation(restingElevationPx, 220L);
        animateOrbScale(1f, 1f, 200L, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        if (bounds == null) {
            bubbleSuppressedDuringDrag = false;
            restoreBubbleFromLastState();
            return;
        }
        OrbDockGeometry.SnapTarget target = OrbDockGeometry.resolveSnapTarget(
                currentOrbX, currentOrbY, vxPxPerSec, vyPxPerSec, bounds);
        dock.edge = target.edge();
        dock.fraction = target.fraction();

        startSpringTo(
                target.x(),
                target.y(),
                vxPxPerSec,
                vyPxPerSec,
                target.edge(),
                OrbSpring2D.SNAP_STIFFNESS,
                OrbSpring2D.SNAP_DAMPING_RATIO,
                true);
    }

    private void startSpringTo(
            float targetX,
            float targetY,
            float initialVx,
            float initialVy,
            @NonNull OrbDockGeometry.Edge targetEdge,
            float stiffness,
            float dampingRatio,
            boolean withEdgeImpact) {
        cancelSpringAnimator();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            currentOrbX = targetX;
            currentOrbY = targetY;
            currentTiltDeg = 0f;
            orbScaleX = 1f;
            orbScaleY = 1f;
            orbView.setGazeOffset(0f, 0f);
            applyOrbTransform();
            finishSnapSettle();
            return;
        }

        final OrbSpring2D spring = new OrbSpring2D(
                currentOrbX, currentOrbY, targetX, targetY,
                initialVx, initialVy, stiffness, dampingRatio);
        final long startNanos = SystemClock.elapsedRealtimeNanos();
        final float startDeltaAxis = targetEdge.isHorizontalSide()
                ? (currentOrbX - targetX)
                : (currentOrbY - targetY);
        final float initialDistance = (float) Math.hypot(targetX - currentOrbX, targetY - currentOrbY);
        final boolean eligibleForImpact = withEdgeImpact
                && (initialDistance > theme.dpf(18f)
                || Math.hypot(initialVx, initialVy) > impactSpeedThresholdPx);
        final boolean[] impactFired = {false};
        final boolean[] cancelled = {false};

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(1_500L);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            if (!attached || cancelled[0]) {
                return;
            }
            float elapsedSec = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000_000f;
            OrbSpring2D.Sample sample = spring.evaluate(elapsedSec);
            currentOrbX = sample.x();
            currentOrbY = sample.y();
            updateDynamicTiltAndGaze(sample.vx(), sample.vy(), 0.22f);
            applyOrbTransform();
            if (!bubbleSuppressedDuringDrag) {
                repositionAllSatellites();
            }

            if (eligibleForImpact && !impactFired[0]) {
                float curDeltaAxis = targetEdge.isHorizontalSide()
                        ? (currentOrbX - targetX)
                        : (currentOrbY - targetY);
                boolean crossedTarget = startDeltaAxis != 0f
                        && Math.signum(curDeltaAxis) != Math.signum(startDeltaAxis);
                boolean reachedEdge = Math.abs(curDeltaAxis) <= theme.dpf(2.5f);
                if (crossedTarget || reachedEdge) {
                    impactFired[0] = true;
                    playEdgeKissSquish(targetEdge);
                }
            }

            if (sample.settled()) {
                currentOrbX = targetX;
                currentOrbY = targetY;
                currentTiltDeg = 0f;
                orbView.setGazeOffset(0f, 0f);
                applyOrbTransform();
                anim.cancel();
                if (springAnimator == anim) {
                    springAnimator = null;
                }
                finishSnapSettle();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (springAnimator == animation) {
                    springAnimator = null;
                }
                if (!cancelled[0]) {
                    currentOrbX = targetX;
                    currentOrbY = targetY;
                    currentTiltDeg = 0f;
                    orbView.setGazeOffset(0f, 0f);
                    applyOrbTransform();
                    finishSnapSettle();
                }
            }
        });
        springAnimator = anim;
        anim.start();
    }

    private void playEdgeKissSquish(@NonNull OrbDockGeometry.Edge edge) {
        orbView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        float sx = edge.isHorizontalSide() ? 0.95f : 1.05f;
        float sy = edge.isHorizontalSide() ? 1.05f : 0.95f;
        animateOrbScale(sx, sy, 68L, AppMotionSpecs.Curves.SOFT_DECELERATE, () ->
                animateOrbScale(1f, 1f, 175L, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE));
    }

    private void finishSnapSettle() {
        boolean wasSuppressed = bubbleSuppressedDuringDrag;
        bubbleSuppressedDuringDrag = false;
        repositionAllSatellites();
        if (wasSuppressed) {
            restoreBubbleFromLastState();
        }
    }

    private void updateDynamicTiltAndGaze(float vxPxPerSec, float vyPxPerSec, float smoothing) {
        float tiltScale = theme.dpf(950f);
        float targetTilt = OrbDockGeometry.clamp((vxPxPerSec / Math.max(1f, tiltScale)) * MAX_TILT_DEG,
                -MAX_TILT_DEG, MAX_TILT_DEG);
        currentTiltDeg += (targetTilt - currentTiltDeg) * smoothing;
        if (Math.abs(currentTiltDeg) < 0.08f && Math.abs(targetTilt) < 0.08f) {
            currentTiltDeg = 0f;
        }
        float gazeNorm = Math.max(1f, theme.dpf(480f));
        orbView.setGazeOffset(vxPxPerSec / gazeNorm, vyPxPerSec / gazeNorm);
    }

    private void applyOrbTransform() {
        orbView.setTranslationX(currentOrbX);
        orbView.setTranslationY(currentOrbY);
        orbView.setRotation(currentTiltDeg);
        orbView.setScaleX(orbScaleX);
        orbView.setScaleY(orbScaleY);
    }

    private void animateOrbScale(
            float targetSx,
            float targetSy,
            long durationMs,
            @NonNull Interpolator interpolator) {
        animateOrbScale(targetSx, targetSy, durationMs, interpolator, null);
    }

    private void animateOrbScale(
            float targetSx,
            float targetSy,
            long durationMs,
            @NonNull Interpolator interpolator,
            @Nullable Runnable onComplete) {
        if (scaleAnimator != null) {
            scaleAnimator.cancel();
            scaleAnimator = null;
        }
        if (!ValueAnimator.areAnimatorsEnabled() || durationMs <= 0L) {
            orbScaleX = targetSx;
            orbScaleY = targetSy;
            orbView.setScaleX(orbScaleX);
            orbView.setScaleY(orbScaleY);
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }
        float startSx = orbScaleX;
        float startSy = orbScaleY;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(interpolator);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            orbScaleX = startSx + (targetSx - startSx) * f;
            orbScaleY = startSy + (targetSy - startSy) * f;
            orbView.setScaleX(orbScaleX);
            orbView.setScaleY(orbScaleY);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (scaleAnimator == animation) {
                    scaleAnimator = null;
                }
                if (!cancelled[0]) {
                    orbScaleX = targetSx;
                    orbScaleY = targetSy;
                    orbView.setScaleX(orbScaleX);
                    orbView.setScaleY(orbScaleY);
                    if (onComplete != null) {
                        onComplete.run();
                    }
                }
            }
        });
        scaleAnimator = anim;
        anim.start();
    }

    private void animateOrbElevation(float targetElevationPx, long durationMs) {
        if (elevationAnimator != null) {
            elevationAnimator.cancel();
            elevationAnimator = null;
        }
        float start = orbView.getElevation();
        if (!ValueAnimator.areAnimatorsEnabled() || durationMs <= 0L || Math.abs(start - targetElevationPx) < 0.2f) {
            orbView.setElevation(targetElevationPx);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(start, targetElevationPx);
        anim.setDuration(durationMs);
        anim.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        anim.addUpdateListener(a -> orbView.setElevation((float) a.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (elevationAnimator == animation) {
                    elevationAnimator = null;
                }
            }
        });
        elevationAnimator = anim;
        anim.start();
    }

    private void hideQuickPillAndRestoreBubble() {
        if (!quickPillView.isShowing()) {
            return;
        }
        quickPillView.hide();
        restoreBubbleFromLastState();
    }

    private void restoreBubbleFromLastState() {
        OrbUiState state = lastUiState;
        if (state != null && state.isVisible() && !dragging && !bubbleSuppressedDuringDrag && !quickPillView.isShowing()) {
            renderBubbleAndPosition(state);
        }
    }

    private void renderBubbleAndPosition(@NonNull OrbUiState state) {
        bubbleView.render(
                state.visualState(),
                state.userBubbleText(),
                state.userBubbleVisible(),
                state.assistantBubbleText(),
                state.assistantBubbleVisible());
        repositionSatellite(bubbleView);
    }

    private void repositionAllSatellites() {
        repositionSatellite(bubbleView);
        repositionSatellite(quickPillView);
    }

    private void repositionSatellite(@NonNull View satellite) {
        if (!attached || !positioned || satellite.getVisibility() != View.VISIBLE) {
            return;
        }
        int parentW = overlayRoot.getWidth();
        int parentH = overlayRoot.getHeight();
        if (parentW <= 0 || parentH <= 0) {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null) {
                parentW = decor.getWidth();
                parentH = decor.getHeight();
            }
        }
        if (parentW <= 0 || parentH <= 0) {
            return;
        }

        int satW = satellite.getWidth();
        int satH = satellite.getHeight();
        if (satW <= 0 || satH <= 0) {
            int maxW = Math.max(1, parentW - insetLeft - insetRight - Math.round(safeSatelliteMarginPx * 2f));
            int maxH = Math.max(1, parentH - insetTop - insetBottom - Math.round(safeSatelliteMarginPx * 2f));
            satellite.measure(
                    View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
            satW = satellite.getMeasuredWidth();
            satH = satellite.getMeasuredHeight();
        }
        if (satW <= 0 || satH <= 0) {
            return;
        }

        int orbW = orbView.getWidth() > 0 ? orbView.getWidth() : defaultOrbSizePx;
        int orbH = orbView.getHeight() > 0 ? orbView.getHeight() : defaultOrbSizePx;
        float safeLeft = insetLeft + safeSatelliteMarginPx;
        float safeTop = insetTop + safeSatelliteMarginPx;
        float safeRight = Math.max(safeLeft, parentW - insetRight - safeSatelliteMarginPx);
        float safeBottom = Math.max(safeTop, parentH - insetBottom - safeSatelliteMarginPx);

        OrbDockGeometry.SatelliteLayout layout = OrbDockGeometry.computeSatelliteLayout(
                currentOrbX,
                currentOrbY,
                orbW,
                orbH,
                satW,
                satH,
                dock.edge,
                satelliteGapPx,
                satelliteSlidePx,
                safeLeft,
                safeTop,
                safeRight,
                safeBottom);

        if (satellite == bubbleView) {
            bubbleView.applySatelliteLayout(layout);
        } else if (satellite == quickPillView) {
            quickPillView.applySatelliteLayout(layout);
        }
    }

    @Nullable
    private OrbDockGeometry.Bounds computeCurrentBounds() {
        int parentW = overlayRoot.getWidth();
        int parentH = overlayRoot.getHeight();
        if (parentW <= 0 || parentH <= 0) {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null) {
                parentW = decor.getWidth();
                parentH = decor.getHeight();
            }
        }
        if (parentW <= 0 || parentH <= 0) {
            return null;
        }
        int orbW = orbView.getWidth() > 0 ? orbView.getWidth() : defaultOrbSizePx;
        int orbH = orbView.getHeight() > 0 ? orbView.getHeight() : defaultOrbSizePx;
        return OrbDockGeometry.computeOrbBounds(
                parentW,
                parentH,
                orbW,
                orbH,
                insetLeft,
                insetTop,
                insetRight,
                insetBottom,
                edgeMarginXPx,
                edgeMarginYPx);
    }

    private boolean readInsetsFrom(@Nullable WindowInsetsCompat rootInsets) {
        int nextLeft = 0;
        int nextTop = 0;
        int nextRight = 0;
        int nextBottom = 0;
        if (rootInsets != null) {
            Insets safe = rootInsets.getInsets(
                    WindowInsetsCompat.Type.statusBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.navigationBars()
                            | WindowInsetsCompat.Type.ime());
            nextLeft = safe.left;
            nextTop = safe.top;
            nextRight = safe.right;
            nextBottom = safe.bottom;
        }
        boolean changed = nextLeft != insetLeft
                || nextTop != insetTop
                || nextRight != insetRight
                || nextBottom != insetBottom;
        insetLeft = nextLeft;
        insetTop = nextTop;
        insetRight = nextRight;
        insetBottom = nextBottom;
        return changed;
    }

    private void cancelSpringAnimator() {
        if (springAnimator != null) {
            springAnimator.cancel();
            springAnimator = null;
        }
    }

    private void cancelAllHostAnimators() {
        cancelSpringAnimator();
        if (scaleAnimator != null) {
            scaleAnimator.cancel();
            scaleAnimator = null;
        }
        if (elevationAnimator != null) {
            elevationAnimator.cancel();
            elevationAnimator = null;
        }
        if (entranceAnimator != null) {
            entranceAnimator.cancel();
            entranceAnimator = null;
        }
    }

    private void removePendingPreDraw() {
        if (pendingPreDrawListener != null) {
            ViewTreeObserver vto = overlayRoot.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(pendingPreDrawListener);
            }
            pendingPreDrawListener = null;
        }
    }
}
