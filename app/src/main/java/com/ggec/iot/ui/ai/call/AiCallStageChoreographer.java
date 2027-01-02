package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleLayoutMath;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleSheetSpring;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 通话页舞台编排器：
 * 统一协调字幕抽屉显隐、手势连续拖拽与物理弹簧展开/收起，以及中央 AI 形象、极光光晕与语境提示的等比联动位姿。
 */
final class AiCallStageChoreographer {

    interface ExpandedStateListener {
        void onSubtitleExpandedChanged(boolean expanded, boolean animate);
    }

    static final float SUBTITLE_BOTTOM_MARGIN_DP = 10f;
    private static final float SUBTITLE_ENTER_SLIDE_DP = 44f;
    private static final float EXPANDED_ORB_TOP_GAP_DP = 8f;
    private static final float EXPANDED_ORB_TO_SUBTITLE_GAP_DP = 12f;
    private static final long SUBTITLE_ENTER_DURATION_MS = 340L;
    private static final long SUBTITLE_EXIT_DURATION_MS = 240L;

    private final AiTheme theme;
    private final ConstraintLayout root;
    private final View headerView;
    private final View dockView;
    private final View ambientBackdrop;
    private final View orbView;
    private final View hintView;
    private final AiCallSubtitleView subtitleView;
    private final ExpandedStateListener expandedStateListener;

    @Nullable
    private ValueAnimator visibilityAnimator;
    @Nullable
    private ValueAnimator expandAnimator;
    @Nullable
    private ValueAnimator orbGlideAnimator;
    @Nullable
    private ViewTreeObserver.OnPreDrawListener pendingPreDraw;

    private boolean targetVisible;
    private boolean expanded;
    private boolean dragging;
    private float visibilityProgress;
    private float expandProgress;
    private float dragStartExpandProgress;
    private int activeCollapsedHeightPx;
    private int activeExpandedHeightPx;
    private float orbBaseScale = 1f;
    private float orbPressScale = 1f;
    private float currentAmbientScale = 1f;
    private float currentOrbTranslationY;
    private boolean suppressNextLayoutGlide;

    AiCallStageChoreographer(
            @NonNull AiTheme theme,
            @NonNull ConstraintLayout root,
            @NonNull View headerView,
            @NonNull View dockView,
            @NonNull View ambientBackdrop,
            @NonNull View orbView,
            @NonNull View hintView,
            @NonNull AiCallSubtitleView subtitleView,
            @NonNull ExpandedStateListener expandedStateListener) {
        this.theme = theme;
        this.root = root;
        this.headerView = headerView;
        this.dockView = dockView;
        this.ambientBackdrop = ambientBackdrop;
        this.orbView = orbView;
        this.hintView = hintView;
        this.subtitleView = subtitleView;
        this.expandedStateListener = expandedStateListener;

        subtitleView.setSheetInteractionListener(new AiCallSubtitleView.SheetInteractionListener() {
            @Override
            public void onToggleExpand() {
                toggleExpanded();
            }

            @Override
            public void onDragStart() {
                beginDrag();
            }

            @Override
            public void onDragDelta(float totalDyPx) {
                updateDrag(totalDyPx);
            }

            @Override
            public void onDragEnd(float velocityYPxPerSec, boolean cancelled) {
                endDrag(velocityYPxPerSec, cancelled);
            }
        });

        subtitleView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int newH = b - t;
            int oldH = ob - ot;
            if (newH == oldH || subtitleView.getVisibility() != View.VISIBLE) {
                return;
            }
            if (suppressNextLayoutGlide) {
                suppressNextLayoutGlide = false;
                return;
            }
            if (visibilityAnimator != null) {
                applyVisibilityTransforms(visibilityProgress);
                applyOrbAndHintChoreography(-1, false);
            } else if (expandAnimator == null && targetVisible && !expanded) {
                applyOrbAndHintChoreography(-1, oldH > 0 && root.isAttachedToWindow() && root.isLaidOut());
            }
        });

        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) != (ob - ot) || (r - l) != (or - ol)) {
                if (expanded && targetVisible && expandAnimator == null) {
                    subtitleView.setForcedHeightPx(computeExpandedSubtitleHeightPx());
                }
                applyOrbAndHintChoreography(-1, false);
            }
        });
    }

    void setOrbPressScale(float scale) {
        orbPressScale = scale;
        applyOrbCompositeScale();
    }

    void setSubtitleVisible(boolean show, boolean animate, boolean keepItemsIfHidden) {
        if (show == targetVisible) {
            if (!animate && visibilityAnimator == null) {
                if (!show && subtitleView.getVisibility() != View.GONE) {
                    resetToHidden(keepItemsIfHidden);
                    applyOrbAndHintChoreography(-1, false);
                } else if (show && subtitleView.getVisibility() != View.VISIBLE) {
                    subtitleView.setVisibility(View.VISIBLE);
                    applyVisibilityTransforms(1f);
                    applyOrbAndHintChoreography(-1, false);
                }
            }
            return;
        }
        targetVisible = show;

        cancelPendingPreDraw();
        cancelVisibilityAndGlideAnimators();
        if (!show) {
            expanded = false;
            dragging = false;
            if (expandAnimator != null) {
                expandAnimator.cancel();
                expandAnimator = null;
            }
            subtitleView.setSheetTransitionActive(false);
            expandedStateListener.onSubtitleExpandedChanged(false, animate);
        }

        if (!animate || !root.isAttachedToWindow() || !root.isLaidOut()
                || !ValueAnimator.areAnimatorsEnabled()) {
            visibilityProgress = show ? 1f : 0f;
            if (show) {
                subtitleView.setVisibility(View.VISIBLE);
                applyVisibilityTransforms(1f);
            } else {
                resetToHidden(keepItemsIfHidden);
            }
            applyOrbAndHintChoreography(-1, false);
            return;
        }

        if (show) {
            animateEnter();
        } else {
            animateExit(keepItemsIfHidden);
        }
    }

    void cancel() {
        cancelPendingPreDraw();
        cancelVisibilityAndGlideAnimators();
        if (expandAnimator != null) {
            expandAnimator.cancel();
            expandAnimator = null;
        }
    }

    private void animateEnter() {
        boolean needsLayout = subtitleView.getVisibility() != View.VISIBLE;
        if (needsLayout) {
            expandProgress = 0f;
            subtitleView.setSheetTransitionActive(false);
            subtitleView.clearSheetTransition(0f);
            subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(-1);
            applySubtitleHorizontalMargin(0f);
            subtitleView.setVisibility(View.VISIBLE);
            applyVisibilityTransforms(visibilityProgress);
        }
        Runnable startEnterAnim = () -> {
            if (!targetVisible) {
                return;
            }
            float startVis = visibilityProgress;
            float startOrbY = currentOrbTranslationY;
            float startOrbScale = orbBaseScale;
            float startAmbientScale = currentAmbientScale;
            int subH = subtitleView.getHeight();
            float[] endPose = computeTargetOrbPose(subH, 1f, expandProgress);
            long duration = Math.max(160L, Math.round(SUBTITLE_ENTER_DURATION_MS * (1f - startVis)));

            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(duration);
            animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
            final boolean[] cancelled = {false};
            animator.addUpdateListener(anim -> {
                float t = (float) anim.getAnimatedValue();
                visibilityProgress = AppMotionSpecs.lerp(startVis, 1f, t);
                applyVisibilityTransforms(visibilityProgress);
                orbBaseScale = AppMotionSpecs.lerp(startOrbScale, endPose[1], t);
                currentAmbientScale = AppMotionSpecs.lerp(startAmbientScale, endPose[2], t);
                applyAmbientAndOrbTransforms(AppMotionSpecs.lerp(startOrbY, endPose[0], t));
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled[0] = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (visibilityAnimator == animation) {
                        visibilityAnimator = null;
                    }
                    if (!cancelled[0] && targetVisible) {
                        visibilityProgress = 1f;
                        applyVisibilityTransforms(1f);
                        orbBaseScale = endPose[1];
                        currentAmbientScale = endPose[2];
                        applyAmbientAndOrbTransforms(endPose[0]);
                    }
                }
            });
            visibilityAnimator = animator;
            animator.start();
        };
        if (needsLayout) {
            runOnSubtitlePreDraw(startEnterAnim);
        } else {
            startEnterAnim.run();
        }
    }

    private void animateExit(boolean keepItemsIfHidden) {
        if (subtitleView.getVisibility() != View.VISIBLE) {
            resetToHidden(keepItemsIfHidden);
            applyOrbAndHintChoreography(-1, false);
            return;
        }
        float startVis = visibilityProgress;
        float startExp = expandProgress;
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
            visibilityProgress = AppMotionSpecs.lerp(startVis, 0f, t);
            expandProgress = AppMotionSpecs.lerp(startExp, 0f, t);
            applyVisibilityTransforms(visibilityProgress);
            orbBaseScale = AppMotionSpecs.lerp(startOrbScale, endPose[1], t);
            currentAmbientScale = AppMotionSpecs.lerp(startAmbientScale, endPose[2], t);
            applyAmbientAndOrbTransforms(AppMotionSpecs.lerp(startOrbY, endPose[0], t));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (visibilityAnimator == animation) {
                    visibilityAnimator = null;
                }
                if (!cancelled[0] && !targetVisible) {
                    resetToHidden(keepItemsIfHidden);
                    applyOrbAndHintChoreography(-1, false);
                }
            }
        });
        visibilityAnimator = animator;
        animator.start();
    }

    private void toggleExpanded() {
        if (!targetVisible) {
            return;
        }
        setExpanded(!expanded, root.isAttachedToWindow() && root.isLaidOut());
    }

    private void beginDrag() {
        if (!targetVisible || subtitleView.getVisibility() != View.VISIBLE) {
            return;
        }
        cancelPendingPreDraw();
        if (expandAnimator != null) {
            expandAnimator.cancel();
            expandAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }
        prepareSheetTransitionHost();
        dragging = true;
        dragStartExpandProgress = expandProgress;
        applyInteractiveSheetProgress(expandProgress);
    }

    private void updateDrag(float totalDyPx) {
        if (!dragging || !targetVisible) {
            return;
        }
        int span = Math.max(1, activeExpandedHeightPx - activeCollapsedHeightPx);
        float rawProgress = dragStartExpandProgress - (totalDyPx / span);
        applyInteractiveSheetProgress(rawProgress);
    }

    private void endDrag(float velocityYPxPerSec, boolean cancelled) {
        if (!dragging) {
            return;
        }
        dragging = false;
        int span = Math.max(1, activeExpandedHeightPx - activeCollapsedHeightPx);
        float velocityProgressPerSec = cancelled ? 0f : (-velocityYPxPerSec / span);
        boolean nextExpanded = cancelled
                ? expanded
                : AiSubtitleLayoutMath.resolveDragTargetExpanded(expandProgress, velocityProgressPerSec);
        expanded = nextExpanded;
        expandedStateListener.onSubtitleExpandedChanged(nextExpanded, true);
        startSheetSpringTo(nextExpanded, velocityProgressPerSec, false);
    }

    private void setExpanded(boolean nextExpanded, boolean animate) {
        if (expanded == nextExpanded && !dragging && expandAnimator == null) {
            return;
        }
        expanded = nextExpanded;
        dragging = false;
        expandedStateListener.onSubtitleExpandedChanged(nextExpanded, animate);

        cancelPendingPreDraw();
        if (expandAnimator != null) {
            expandAnimator.cancel();
            expandAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }

        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int collapsedCardWidthPx = Math.max(0, root.getWidth() - collapsedMarginPx * 2);
        int expandedHeightPx = computeExpandedSubtitleHeightPx();
        int collapsedHeightPx = subtitleView.measureNaturalCollapsedHeight(collapsedCardWidthPx);

        if (!animate || !root.isAttachedToWindow() || !root.isLaidOut()
                || !ValueAnimator.areAnimatorsEnabled()) {
            expandProgress = nextExpanded ? 1f : 0f;
            suppressNextLayoutGlide = true;
            subtitleView.setSheetTransitionActive(false);
            subtitleView.clearSheetTransition(expandProgress);
            subtitleView.setHorizontalInnerPaddingDp(nextExpanded
                    ? AiSubtitleLayoutMath.EXPANDED_INNER_PADDING_DP
                    : AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(nextExpanded ? expandedHeightPx : -1);
            applySubtitleHorizontalMargin(expandProgress);
            applyOrbAndHintChoreography(nextExpanded ? expandedHeightPx : collapsedHeightPx, false);
            return;
        }

        boolean needsExpandLayout = prepareSheetTransitionHost();
        applyInteractiveSheetProgress(expandProgress);
        startSheetSpringTo(nextExpanded, 0f, needsExpandLayout);
    }

    private boolean prepareSheetTransitionHost() {
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int collapsedCardWidthPx = Math.max(0, root.getWidth() - collapsedMarginPx * 2);
        activeExpandedHeightPx = computeExpandedSubtitleHeightPx();
        activeCollapsedHeightPx = subtitleView.measureNaturalCollapsedHeight(collapsedCardWidthPx);

        subtitleView.setSheetTransitionActive(true);
        boolean needsLayout = subtitleView.getHeight() != activeExpandedHeightPx;
        if (needsLayout) {
            suppressNextLayoutGlide = true;
            subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.EXPANDED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(activeExpandedHeightPx);
            applySubtitleHorizontalMargin(1f);
        }
        return needsLayout;
    }

    private void applyInteractiveSheetProgress(float rawProgress) {
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int expandedMarginPx = theme.dp(AiSubtitleLayoutMath.EXPANDED_HORIZONTAL_MARGIN_DP);
        float maxSideInsetPx = Math.max(0, collapsedMarginPx - expandedMarginPx);

        AiSubtitleLayoutMath.SheetFrame frame = AiSubtitleLayoutMath.evaluateSheetFrame(
                rawProgress, activeCollapsedHeightPx, activeExpandedHeightPx, maxSideInsetPx);
        expandProgress = frame.expandProgress();
        subtitleView.applySheetFrame(frame);

        float[] orbPose = computeTargetOrbPose(
                Math.round(frame.visibleHeightPx()),
                visibilityProgress,
                frame.expandProgress());
        orbBaseScale = orbPose[1];
        currentAmbientScale = orbPose[2];
        applyAmbientAndOrbTransforms(orbPose[0]);
    }

    private void startSheetSpringTo(
            boolean targetExpanded,
            float initialVelocityProgressPerSec,
            boolean waitPreDraw) {
        float targetProgress = targetExpanded ? 1f : 0f;
        Runnable startSpring = () -> {
            if (expanded != targetExpanded || !targetVisible || dragging) {
                return;
            }
            if (waitPreDraw) {
                subtitleView.anchorBottomForSheetTransition();
            }
            AiSubtitleSheetSpring spring = new AiSubtitleSheetSpring(
                    expandProgress,
                    targetProgress,
                    initialVelocityProgressPerSec,
                    AiSubtitleSheetSpring.SHEET_STIFFNESS,
                    AiSubtitleSheetSpring.SHEET_DAMPING_RATIO);
            long startNanos = SystemClock.elapsedRealtimeNanos();
            final boolean[] cancelled = {false};

            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(1_300L);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(anim -> {
                if (cancelled[0] || dragging) {
                    return;
                }
                float elapsedSec = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000_000f;
                AiSubtitleSheetSpring.Sample sample = spring.evaluate(elapsedSec);
                applyInteractiveSheetProgress(sample.value());
                if (sample.settled()) {
                    anim.cancel();
                    if (expandAnimator == anim) {
                        expandAnimator = null;
                    }
                    finalizeSheetSettle(targetExpanded);
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled[0] = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (expandAnimator == animation) {
                        expandAnimator = null;
                    }
                    if (!cancelled[0] && !dragging) {
                        finalizeSheetSettle(targetExpanded);
                    }
                }
            });
            expandAnimator = animator;
            animator.start();
        };

        if (waitPreDraw) {
            runOnSubtitlePreDraw(startSpring);
        } else {
            startSpring.run();
        }
    }

    private void finalizeSheetSettle(boolean targetExpanded) {
        float finalProgress = targetExpanded ? 1f : 0f;
        expandProgress = finalProgress;
        subtitleView.setSheetTransitionActive(false);
        subtitleView.clearSheetTransition(finalProgress);
        if (!targetExpanded) {
            suppressNextLayoutGlide = true;
            subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
            subtitleView.setForcedHeightPx(-1);
            applySubtitleHorizontalMargin(0f);
        }
        applyOrbAndHintChoreography(targetExpanded ? activeExpandedHeightPx : activeCollapsedHeightPx, false);
    }

    private void resetToHidden(boolean keepItems) {
        cancelPendingPreDraw();
        visibilityProgress = 0f;
        expandProgress = 0f;
        expanded = false;
        dragging = false;
        suppressNextLayoutGlide = false;
        subtitleView.setSheetTransitionActive(false);
        subtitleView.clearSheetTransition(0f);
        subtitleView.setHorizontalInnerPaddingDp(AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP);
        subtitleView.setVisibility(View.GONE);
        subtitleView.setAlpha(1f);
        subtitleView.setTranslationY(0f);
        subtitleView.setScaleX(1f);
        subtitleView.setScaleY(1f);
        subtitleView.setForcedHeightPx(-1);
        applySubtitleHorizontalMargin(0f);
        if (!keepItems) {
            subtitleView.clearItems();
        }
    }

    private void applyVisibilityTransforms(float vis) {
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

    private void applySubtitleHorizontalMargin(float progress) {
        ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) subtitleView.getLayoutParams();
        if (lp == null) {
            return;
        }
        int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
        int expandedMarginPx = theme.dp(AiSubtitleLayoutMath.EXPANDED_HORIZONTAL_MARGIN_DP);
        int marginPx = AiSubtitleLayoutMath.computeHorizontalMarginPx(
                collapsedMarginPx, expandedMarginPx, progress);
        if (lp.leftMargin != marginPx || lp.rightMargin != marginPx) {
            lp.leftMargin = marginPx;
            lp.rightMargin = marginPx;
            subtitleView.setLayoutParams(lp);
        }
    }

    private int computeExpandedSubtitleHeightPx() {
        int headerBottom = headerView.getBottom();
        int dockTop = dockView.getTop();
        int stageHeight = Math.max(0, dockTop - headerBottom);
        return AiSubtitleLayoutMath.computeExpandedSubtitleHeightPx(
                stageHeight,
                theme.dp(AiSubtitleLayoutMath.EXPANDED_ORB_SIZE_DP),
                theme.dp(EXPANDED_ORB_TOP_GAP_DP),
                theme.dp(EXPANDED_ORB_TO_SUBTITLE_GAP_DP),
                theme.dp(SUBTITLE_BOTTOM_MARGIN_DP),
                theme.dp(AiCallSubtitleView.MAX_HEIGHT_DP));
    }

    private float[] computeTargetOrbPose(int subHeightPx, float visProgress, float expProgress) {
        int orbLayoutH = orbView.getHeight();
        int dockTop = dockView.getTop();
        int headerBottom = headerView.getBottom();
        if (orbLayoutH <= 0 || dockTop <= headerBottom) {
            return new float[]{0f, 1f, 1f};
        }
        int subBottomMarginPx = theme.dp(SUBTITLE_BOTTOM_MARGIN_DP);
        float stageTopY = headerBottom + theme.dp(EXPANDED_ORB_TOP_GAP_DP);
        float subtitleTopY = dockTop - subBottomMarginPx - subHeightPx - theme.dp(EXPANDED_ORB_TO_SUBTITLE_GAP_DP);
        float collapsedAvailableAboveSub = Math.max(0f,
                dockTop - subBottomMarginPx - Math.min(subHeightPx, theme.dp(AiCallSubtitleView.MAX_HEIGHT_DP)) - stageTopY);

        float targetScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutH,
                theme.dp(AiSubtitleLayoutMath.EXPANDED_ORB_SIZE_DP),
                collapsedAvailableAboveSub,
                theme.dp(AiTheme.SPACE_M),
                visProgress,
                expProgress);

        float layoutCenterY = (orbView.getTop() + orbView.getBottom()) * 0.5f;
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
        int orbLayoutH = orbView.getHeight();
        int dockTop = dockView.getTop();
        int headerBottom = headerView.getBottom();
        if (orbLayoutH <= 0 || dockTop <= headerBottom) {
            return;
        }
        int subHeightPx;
        if (overrideSubHeightPx >= 0) {
            subHeightPx = overrideSubHeightPx;
        } else if (subtitleView.getVisibility() == View.VISIBLE && subtitleView.getHeight() > 0) {
            subHeightPx = subtitleView.getHeight();
        } else if (visibilityProgress > 0f) {
            int collapsedMarginPx = theme.dp(AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP);
            subHeightPx = subtitleView.measureNaturalCollapsedHeight(
                    Math.max(0, root.getWidth() - collapsedMarginPx * 2));
        } else {
            subHeightPx = 0;
        }

        float[] pose = computeTargetOrbPose(subHeightPx, visibilityProgress, expandProgress);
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

    private void applyAmbientAndOrbTransforms(float translationY) {
        ambientBackdrop.setScaleX(currentAmbientScale);
        ambientBackdrop.setScaleY(currentAmbientScale);
        applyOrbCompositeScale();
        applyOrbAndHintTranslationY(translationY);
    }

    private void applyOrbCompositeScale() {
        float finalScale = orbBaseScale * orbPressScale;
        orbView.setScaleX(finalScale);
        orbView.setScaleY(finalScale);
    }

    private void applyOrbAndHintTranslationY(float translationY) {
        currentOrbTranslationY = translationY;
        orbView.setTranslationY(translationY);
        ambientBackdrop.setTranslationY(translationY);

        int orbLayoutH = orbView.getHeight();
        if (orbLayoutH > 0 && hintView.getTop() > 0) {
            float layoutCenterY = (orbView.getTop() + orbView.getBottom()) * 0.5f;
            float visualOrbBottom = layoutCenterY + translationY + (orbLayoutH * orbBaseScale) * 0.5f;
            float desiredHintTop = visualOrbBottom + theme.dp(AiTheme.SPACE_XS);
            hintView.setTranslationY(desiredHintTop - hintView.getTop());
        }
    }

    private void runOnSubtitlePreDraw(@NonNull Runnable action) {
        cancelPendingPreDraw();
        ViewTreeObserver vto = subtitleView.getViewTreeObserver();
        if (!vto.isAlive()) {
            action.run();
            return;
        }
        ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (pendingPreDraw == this) {
                    pendingPreDraw = null;
                }
                ViewTreeObserver currentVto = subtitleView.getViewTreeObserver();
                if (currentVto.isAlive()) {
                    currentVto.removeOnPreDrawListener(this);
                }
                action.run();
                return true;
            }
        };
        pendingPreDraw = listener;
        vto.addOnPreDrawListener(listener);
    }

    private void cancelPendingPreDraw() {
        if (pendingPreDraw != null) {
            ViewTreeObserver vto = subtitleView.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(pendingPreDraw);
            }
            pendingPreDraw = null;
        }
    }

    private void cancelVisibilityAndGlideAnimators() {
        if (visibilityAnimator != null) {
            visibilityAnimator.cancel();
            visibilityAnimator = null;
        }
        if (orbGlideAnimator != null) {
            orbGlideAnimator.cancel();
            orbGlideAnimator = null;
        }
    }
}
