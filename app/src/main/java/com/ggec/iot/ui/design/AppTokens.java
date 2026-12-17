package com.ggec.iot.ui.design;

/**
 * 全应用统一设计令牌（Single Source of Truth）。
 *
 * <p>极简高级光感风（Minimalist Luminous）：
 * 间距以 4dp 为基准网格，圆角按容器体量分层，字号采用清晰的内容/标题/展示阶梯，
 * 动效时长统一收敛到快/常/强调三档。</p>
 */
public final class AppTokens {

    private AppTokens() {
    }

    // ---- 间距阶梯 (dp) ----
    public static final float SPACE_2 = 2f;
    public static final float SPACE_4 = 4f;
    public static final float SPACE_6 = 6f;
    public static final float SPACE_8 = 8f;
    public static final float SPACE_10 = 10f;
    public static final float SPACE_12 = 12f;
    public static final float SPACE_14 = 14f;
    public static final float SPACE_16 = 16f;
    public static final float SPACE_20 = 20f;
    public static final float SPACE_24 = 24f;
    public static final float SPACE_32 = 32f;

    // ---- 圆角阶梯 (dp) ----
    public static final float RADIUS_XS = 8f;
    public static final float RADIUS_SM = 12f;
    public static final float RADIUS_MD = 16f;
    public static final float RADIUS_LG = 20f;
    public static final float RADIUS_XL = 24f;
    public static final float RADIUS_HERO = 28f;
    public static final float RADIUS_PILL = 999f;

    // ---- 字号阶梯 (sp) ----
    public static final float TEXT_MICRO = 11f;
    public static final float TEXT_CAPTION = 12f;
    public static final float TEXT_CAPTION_LARGE = 12.5f;
    public static final float TEXT_SUBHEAD = 13f;
    public static final float TEXT_CALLOUT = 14f;
    public static final float TEXT_BODY = 15f;
    public static final float TEXT_INPUT = 16f;
    public static final float TEXT_SECTION = 16f;
    public static final float TEXT_TITLE = 17f;
    public static final float TEXT_HEADLINE = 20f;
    public static final float TEXT_DISPLAY = 26f;

    // ---- 布局与触控尺寸 (dp) ----
    public static final float PAGE_INSET = 20f;
    public static final float LIST_EDGE = 16f;
    public static final float HEADER_HEIGHT = 56f;
    public static final float HEADER_BUTTON_SIZE = 40f;
    public static final float ROW_HEIGHT = 56f;
    public static final float TOUCH_TARGET = 40f;
    public static final float PRIMARY_ACTION_HEIGHT = 48f;
    public static final float EMPTY_TOP = 72f;

    // ---- 动效时长 (ms) ----
    public static final long DURATION_XS = 120L;
    public static final long DURATION_FAST = 150L;
    public static final long DURATION_EDGE = 200L;
    public static final long DURATION_NORMAL = 220L;
    public static final long DURATION_HEIGHT = 260L;
    public static final long DURATION_PANEL = 280L;
    public static final long DURATION_EMPHASIS = 320L;
    public static final long DURATION_SCROLL_SETTLE = 300L;

    // ---- 动效几何与按压参数 ----
    public static final float SCROLL_EDGE_THRESHOLD_DP = 18f;
    public static final float PRESS_SCALE_BUTTON = 0.92f;
    public static final float PRESS_SCALE_PILL = 0.95f;
    public static final float PRESS_SCALE_CARD = 0.975f;
}
