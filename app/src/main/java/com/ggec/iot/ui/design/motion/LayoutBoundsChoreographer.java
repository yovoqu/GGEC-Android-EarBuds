package com.ggec.iot.ui.design.motion;

import android.transition.ChangeBounds;
import android.transition.Fade;
import android.transition.Transition;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import com.ggec.iot.ui.design.AppTokens;

/**
 * 容器边界与兄弟节点重排协调器。
 *
 * <p>内建安全门控：仅在宿主已附着且完成首次布局后才调度 {@link TransitionManager}，
 * 避免冷启动首帧闪烁；调度前先清理未完成的残留过渡，并排除高频刷新子视图（如声场光球、计时器）。</p>
 *
 * <p>使用边界契约：
 * <ul>
 *   <li>{@link #beginHeightTransition} 含 {@link Fade} 淡入淡出，仅适用于子视图持久化存在、只改变显隐或高度的场景；</li>
 *   <li>{@link #beginBoundsTransition} 仅做 {@link ChangeBounds}，不会将已移除并即将销毁的 YoUI 子视图放入
 *       {@code ViewGroupOverlay} 残留渲染，适用于重建子树类的宿主容器；</li>
 *   <li>宿主的 {@code destroy()} 须先调用 {@link #cancel}，清掉尚未结束的覆盖层过渡再释放组件。</li>
 * </ul></p>
 */
public final class LayoutBoundsChoreographer {

    private LayoutBoundsChoreographer() {
    }

    public static void cancel(@NonNull ViewGroup sceneRoot) {
        TransitionManager.endTransitions(sceneRoot);
    }

    public static void beginHeightTransition(@NonNull ViewGroup sceneRoot,
                                             @NonNull View... excluded) {
        if (!canAnimate(sceneRoot)) {
            return;
        }
        TransitionManager.endTransitions(sceneRoot);
        TransitionSet set = new TransitionSet();
        set.setOrdering(TransitionSet.ORDERING_TOGETHER);

        ChangeBounds bounds = new ChangeBounds();
        Fade fadeOut = new Fade(Fade.OUT);
        Fade fadeIn = new Fade(Fade.IN);

        set.addTransition(bounds);
        set.addTransition(fadeOut);
        set.addTransition(fadeIn);
        set.setDuration(AppTokens.DURATION_HEIGHT);
        set.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        excludeTargets(set, excluded);
        TransitionManager.beginDelayedTransition(sceneRoot, set);
    }

    public static void beginBoundsTransition(@NonNull ViewGroup sceneRoot,
                                             long durationMs,
                                             @NonNull View... excluded) {
        if (!canAnimate(sceneRoot) || durationMs <= 0L) {
            return;
        }
        TransitionManager.endTransitions(sceneRoot);
        ChangeBounds bounds = new ChangeBounds();
        bounds.setDuration(durationMs);
        bounds.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        excludeTargets(bounds, excluded);
        TransitionManager.beginDelayedTransition(sceneRoot, bounds);
    }

    public static void beginStateSwitch(@NonNull ViewGroup sceneRoot,
                                        @NonNull View... excluded) {
        if (!canAnimate(sceneRoot)) {
            return;
        }
        TransitionManager.endTransitions(sceneRoot);
        TransitionSet set = new TransitionSet();
        set.setOrdering(TransitionSet.ORDERING_TOGETHER);
        set.addTransition(new ChangeBounds());
        set.addTransition(new Fade(Fade.OUT));
        set.addTransition(new Fade(Fade.IN));
        set.setDuration(AppTokens.DURATION_PANEL);
        set.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        excludeTargets(set, excluded);
        TransitionManager.beginDelayedTransition(sceneRoot, set);
    }

    private static boolean canAnimate(@NonNull ViewGroup sceneRoot) {
        return sceneRoot.isAttachedToWindow() && sceneRoot.isLaidOut();
    }

    private static void excludeTargets(@NonNull Transition transition,
                                       @NonNull View... excluded) {
        for (View view : excluded) {
            if (view != null) {
                transition.excludeTarget(view, true);
                if (view instanceof ViewGroup) {
                    transition.excludeChildren(view, true);
                }
            }
        }
    }
}
