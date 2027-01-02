package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 通话页字幕抽屉与顶部 AI 形象联动动效的纯几何计算模块（零 Android View 依赖，完全可单测）。
 *
 * <p>核心架构不变量：
 * <ul>
 *   <li><b>文本宽度守恒</b>：收起态与展开态的「水平外边距 + 水平内边距」恒定为 {@code 34dp}，
 *       展开/收起全程零文本折行刷新；</li>
 *   <li><b>独立顶栏防穿透</b>：顶部手柄栏拥有专属固定高度，内容列表严格从手柄栏下方起算并做局部裁切，
 *       杜绝图片/文本上卷穿透手柄栏；</li>
 *   <li><b>连续抽屉进度映射</b>：点击切换与手动上下拖拽共用同一连续进度 {@code p ∈ [0, 1]}，
 *       支持越界橡皮筋阻尼与松手惯性判定。</li>
 * </ul></p>
 */
public final class AiSubtitleLayoutMath {

    public static final float COLLAPSED_HORIZONTAL_MARGIN_DP = 20f;
    public static final float EXPANDED_HORIZONTAL_MARGIN_DP = 8f;
    /** 收起/展开态卡片左右内边距：与外边距之和恒定（34dp），保证文本区宽度严格不变、零折行刷新。 */
    public static final float COLLAPSED_INNER_PADDING_DP = 14f;
    public static final float EXPANDED_INNER_PADDING_DP = 26f;
    public static final float COLLAPSED_CORNER_RADIUS_DP = 24f;
    public static final float EXPANDED_CORNER_RADIUS_DP = 20f;
    public static final float EXPANDED_ORB_SIZE_DP = 112f;
    public static final float EXPANDED_AMBIENT_SCALE = 0.56f;
    public static final float MIN_ORB_SCALE = 0.36f;

    /** 单帧抽屉视觉呈现快照：驱动卡片高度、内缩、圆角、手柄栏同步形变（零内容抖动）。 */
    public record SheetFrame(
            float expandProgress,
            float visibleHeightPx,
            float topInsetPx,
            float sideInsetPx,
            float cornerRadiusDp,
            float chevronRotationDeg,
            float headerDividerAlpha,
            float contentParallaxY) {
    }

    private static final float VELOCITY_PROJECTION_SEC = 0.14f;
    private static final float FLING_VELOCITY_THRESHOLD_FRAC_PER_SEC = 1.35f;

    private AiSubtitleLayoutMath() {
    }

    /**
     * 计算展开态下字幕面板的目标高度（向上展开至缩小后的顶部 AI 形象下方）。
     */
    public static int computeExpandedSubtitleHeightPx(
            int stageHeightPx,
            int expandedOrbPx,
            int topGapPx,
            int orbToSubtitleGapPx,
            int bottomMarginPx,
            int minExpandedHeightPx) {
        if (stageHeightPx <= 0) {
            return Math.max(0, minExpandedHeightPx);
        }
        int available = stageHeightPx - topGapPx - expandedOrbPx - orbToSubtitleGapPx - bottomMarginPx;
        int floor = Math.min(Math.max(0, minExpandedHeightPx), Math.max(0, stageHeightPx - bottomMarginPx));
        return Math.max(floor, available);
    }

    /**
     * 计算任意展开进度 {@code rawProgress}（可因拖拽略微超出 [0, 1]）下的完整抽屉视觉帧。
     */
    @NonNull
    public static SheetFrame evaluateSheetFrame(
            float rawProgress,
            int collapsedHeightPx,
            int expandedHeightPx,
            float maxSideInsetPx) {
        float clamped = AppMotionSpecs.clamp01(rawProgress);
        float minH = Math.max(0, Math.min(collapsedHeightPx, expandedHeightPx));
        float maxH = Math.max(minH, expandedHeightPx);
        float span = maxH - minH;
        // 允许极轻微的橡皮筋回弹余量而不穿透顶栏
        float rubberProgress = applyProgressRubberBand(rawProgress, 0.045f);
        float visibleH = Math.max(0f, minH + span * rubberProgress);
        float topInset = Math.max(0f, maxH - visibleH);
        float sideInset = Math.max(0f, maxSideInsetPx * (1f - clamped));
        float cornerDp = computeCornerRadiusDp(clamped);
        float chevronDeg = computeChevronRotation(clamped);
        // 展开后顶栏微弱分隔线自然浮现（收起态 0.25 -> 展开态 0.65），始终清晰托起手柄栏
        float dividerAlpha = AppMotionSpecs.lerp(0.25f, 0.65f, clamped);
        // 内容保持物理静止锚定（0px 伪视差），让用户清晰感知“面板顶缘向上揭开/向下合拢历史内容”，杜绝上下抖动
        float parallaxY = 0f;
        return new SheetFrame(
                clamped,
                visibleH,
                topInset,
                sideInset,
                cornerDp,
                chevronDeg,
                dividerAlpha,
                parallaxY);
    }

    /**
     * 手动拖拽手柄栏时将越界进度映射为渐近橡皮筋阻力，保持跟手感同时绝不硬撞停。
     */
    public static float applyProgressRubberBand(float rawProgress, float maxOver) {
        if (rawProgress >= 0f && rawProgress <= 1f) {
            return rawProgress;
        }
        float limit = Math.max(0f, maxOver);
        if (limit <= 0f) {
            return AppMotionSpecs.clamp01(rawProgress);
        }
        if (rawProgress < 0f) {
            float excess = -rawProgress;
            return -(float) (limit * (1.0 - Math.exp(-excess / limit)));
        }
        float excess = rawProgress - 1f;
        return 1f + (float) (limit * (1.0 - Math.exp(-excess / limit)));
    }

    /**
     * 根据松手时的当前进度与归一化速度（单位：progress/sec，向上拖为正）决定落位为展开还是收起。
     */
    public static boolean resolveDragTargetExpanded(
            float currentProgress,
            float velocityProgressPerSec) {
        if (velocityProgressPerSec >= FLING_VELOCITY_THRESHOLD_FRAC_PER_SEC) {
            return true;
        }
        if (velocityProgressPerSec <= -FLING_VELOCITY_THRESHOLD_FRAC_PER_SEC) {
            return false;
        }
        float projected = currentProgress + velocityProgressPerSec * VELOCITY_PROJECTION_SEC;
        return projected >= 0.5f;
    }

    /**
     * 计算顶部 AI 形象的等比例缩放系数：
     * <ul>
     *   <li>字幕隐藏时回归 {@code 1.0f}；</li>
     *   <li>字幕收起态时默认 {@code 1.0f}，在极矮屏幕上按剩余空间安全等比微缩以防重叠；</li>
     *   <li>字幕展开态时平滑等比缩小至 {@code expandedOrbPx / orbLayoutSizePx}。</li>
     * </ul>
     */
    public static float computeOrbTargetScale(
            float orbLayoutSizePx,
            float expandedOrbPx,
            float availableAboveCollapsedSubPx,
            float verticalPaddingPx,
            float visibilityProgress,
            float expandProgress) {
        if (orbLayoutSizePx <= 0f) {
            return 1f;
        }
        float vis = AppMotionSpecs.clamp01(visibilityProgress);
        float exp = AppMotionSpecs.clamp01(expandProgress);

        float collapsedVisibleScale = 1f;
        if (availableAboveCollapsedSubPx > 0f) {
            float maxFit = (availableAboveCollapsedSubPx - Math.max(0f, verticalPaddingPx)) / orbLayoutSizePx;
            if (maxFit < 1f) {
                collapsedVisibleScale = Math.max(MIN_ORB_SCALE, Math.min(1f, maxFit));
            }
        }

        float expandedScale = Math.max(MIN_ORB_SCALE, Math.min(1f, expandedOrbPx / orbLayoutSizePx));
        float visibleScale = AppMotionSpecs.lerp(collapsedVisibleScale, expandedScale, exp);
        return AppMotionSpecs.lerp(1f, visibleScale, vis);
    }

    /**
     * 计算弥散环境光晕的等比例缩放系数，确保与缩小后的 AI 形象保持柔和比例。
     */
    public static float computeAmbientTargetScale(float visibilityProgress, float expandProgress) {
        float effectiveExpand = AppMotionSpecs.clamp01(visibilityProgress) * AppMotionSpecs.clamp01(expandProgress);
        return AppMotionSpecs.lerp(1f, EXPANDED_AMBIENT_SCALE, effectiveExpand);
    }

    /**
     * 计算顶部 AI 形象的目标视觉中心 Y 坐标：
     * <ul>
     *   <li>字幕隐藏时停留在布局默认中心 {@code layoutCenterY}；</li>
     *   <li>字幕显示（收起或展开）时平滑居中于顶栏下方与字幕面板顶部之间的可用区域；</li>
     *   <li>始终保证视觉上边界不侵入顶栏、下边界不压入字幕面板。</li>
     * </ul>
     */
    public static float computeOrbTargetCenterY(
            float layoutCenterY,
            float stageTopY,
            float subtitleTopY,
            float orbVisualSizePx,
            float visibilityProgress,
            float expandProgress) {
        float vis = AppMotionSpecs.clamp01(visibilityProgress);
        float exp = AppMotionSpecs.clamp01(expandProgress);
        if (vis <= 0f) {
            return layoutCenterY;
        }
        float availableSpan = Math.max(0f, subtitleTopY - stageTopY);
        float bias = AppMotionSpecs.lerp(0.45f, 0.50f, exp);
        float visibleCenter = stageTopY + availableSpan * bias;

        float halfOrb = orbVisualSizePx * 0.5f;
        float minCenter = stageTopY + halfOrb;
        float maxCenter = subtitleTopY - halfOrb;
        if (minCenter <= maxCenter) {
            visibleCenter = Math.max(minCenter, Math.min(maxCenter, visibleCenter));
        } else {
            visibleCenter = stageTopY + availableSpan * 0.5f;
        }
        return AppMotionSpecs.lerp(layoutCenterY, visibleCenter, vis);
    }

    /** 计算字幕面板左右外边距（展开时适当收窄外边距以展开宽度）。 */
    public static int computeHorizontalMarginPx(
            int collapsedMarginPx,
            int expandedMarginPx,
            float expandProgress) {
        return AppMotionSpecs.lerpInt(collapsedMarginPx, expandedMarginPx, expandProgress);
    }

    /** 计算字幕面板圆角半径（dp）。 */
    public static float computeCornerRadiusDp(float expandProgress) {
        return AppMotionSpecs.lerp(COLLAPSED_CORNER_RADIUS_DP, EXPANDED_CORNER_RADIUS_DP, expandProgress);
    }

    /** 计算顶部展开/收起箭头图标的旋转角度：收起态 180°（向上箭头），展开态 0°（向下箭头）。 */
    public static float computeChevronRotation(float expandProgress) {
        return AppMotionSpecs.lerp(180f, 0f, expandProgress);
    }
}
