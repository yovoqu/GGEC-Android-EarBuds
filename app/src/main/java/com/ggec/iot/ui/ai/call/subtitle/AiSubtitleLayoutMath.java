package com.ggec.iot.ui.ai.call.subtitle;

import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 通话页字幕面板与顶部 AI 形象联动动效的纯几何计算模块。
 *
 * <p>零 Android View 依赖，可在 JVM 单元测试中直接验证不同屏幕高度、展开进度与显隐进度下的
 * 比例缩放、垂直居中及防重叠约束。</p>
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
