package com.ggec.iot.ui.design;

/**
 * Tier 1 — Primitive Tokens（原始设计原子：纯色板与基础常量，不承载语义）。
 *
 * <p>全仓 UI 层唯一允许声明原始十六进制色值的位置；所有业务视图必须经 {@link AppTheme}
 * 的 Tier-2 语义槽位取色，禁止在视图内散落魔法色值。</p>
 */
public final class DesignPrimitives {

    private DesignPrimitives() {
    }

    // ---- 基础黑白 ----
    public static final int WHITE = 0xFFFFFFFF;
    public static final int BLACK = 0xFF000000;
    public static final int RIPPLE_ON_ACCENT = 0x40FFFFFF;
    public static final int RIPPLE_ON_ALERT = 0x33FFFFFF;

    // ---- Apple HIG 系统分组色阶（浅色：iOS System Grouped #F2F2F7 + 纯白瓷面 + 极轻分隔线） ----
    public static final int SNOW_CANVAS = 0xFFF2F2F7;          // iOS systemGroupedBackground
    public static final int SNOW_SURFACE_TONAL = 0xFFEEEEF3;   // iOS tertiarySystemFill
    public static final int SNOW_BORDER = 0xFFE5E5EA;          // iOS opaqueSeparator
    public static final int SNOW_PILL_ELEVATED = 0xF5FFFFFF;

    // ---- Apple HIG 深色模式（True Black #000000 + Space Gray #1C1C1E） ----
    public static final int SAND_DARK_CANVAS = 0xFF000000;     // iOS dark systemGroupedBackground
    public static final int SAND_DARK_SURFACE = 0xFF1C1C1E;    // iOS dark secondarySystemGroupedBackground
    public static final int SAND_DARK_TONAL = 0xFF2C2C2E;      // iOS dark tertiarySystemGroupedBackground
    public static final int SAND_DARK_BORDER = 0xFF38383A;     // iOS dark separator

    // ---- Apple HIG 文本与系统蓝品牌色 ----
    public static final int MATTE_INK_LIGHT = 0xFF1C1C1E;      // iOS label
    public static final int MATTE_INK_DARK = 0xFFF2F2F7;       // iOS dark label
    public static final int APPLE_BLUE_LIGHT = 0xFF007AFF;     // iOS systemBlue
    public static final int APPLE_BLUE_DARK = 0xFF0A84FF;      // iOS dark systemBlue
    public static final int ONLINE_EMERALD_LIGHT = 0xFF34C759; // iOS systemGreen
    public static final int ONLINE_EMERALD_DARK = 0xFF30D158;

    // ---- 深空黑曜石基底（Immersive Obsidian） ----
    public static final int OBSIDIAN_TOP = 0xFF060911;
    public static final int OBSIDIAN_MID = 0xFF0E1529;
    public static final int OBSIDIAN_BOTTOM = 0xFF070B14;
    public static final int OBSIDIAN_PAGE = 0xFF070A12;
    public static final int OBSIDIAN_SURFACE = 0xFF111624;
    public static final int OBSIDIAN_SURFACE_ELEVATED = 0xFF182033;
    public static final int OBSIDIAN_GLASS_BASE = 0xFF151C2E;
    public static final int OBSIDIAN_PILL_ELEVATED = 0xEE1E293B;
    public static final int OBSIDIAN_AMBIENT_TOP = 0xFF0E162B;
    public static final int OBSIDIAN_IDLE_AURA = 0xFF334155;

    // ---- 黑曜石文本色阶 ----
    public static final int OBSIDIAN_TEXT_1 = 0xFFF8FAFC;
    public static final int OBSIDIAN_TEXT_2 = 0xFFB6C2D9;
    public static final int OBSIDIAN_TEXT_3 = 0xFF7B89A6;
    public static final int OBSIDIAN_HINT = 0xFF5A6680;

    // ---- 品牌与状态色 ----
    public static final int OBSIDIAN_BRAND = 0xFF5B9BFF;
    public static final int OBSIDIAN_ALERT = 0xFFF87171;
    public static final int OBSIDIAN_WARNING = 0xFFFBBF24;
    public static final int OBSIDIAN_CONFIRM = 0xFF34D399;

    public static final int CALL_HANGUP_START = 0xFFEF4444;
    public static final int CALL_HANGUP_END = 0xFFDC2626;
    public static final int CALL_START_START = 0xFF10B981;
    public static final int CALL_START_END = 0xFF059669;

    // ---- AI 极光色阶（Light / Dark） ----
    public static final int AURORA_LIGHT_START = 0xFF2563EB;
    public static final int AURORA_LIGHT_MID = 0xFF6366F1;
    public static final int AURORA_LIGHT_END = 0xFF0EA5E9;

    public static final int AURORA_DARK_START = 0xFF38BDF8;
    public static final int AURORA_DARK_MID = 0xFF8B5CF6;
    public static final int AURORA_DARK_END = 0xFF22D3EE;

    public static final int AURORA_OBSIDIAN_START = 0xFF38BDF8;
    public static final int AURORA_OBSIDIAN_MID = 0xFF818CF8;
    public static final int AURORA_OBSIDIAN_END = 0xFFC084FC;

    // ---- 声场相位原色（Dark / Light） ----
    public static final int CALL_LISTEN_DARK_A = 0xFF22D3EE;
    public static final int CALL_LISTEN_DARK_B = 0xFF3B82F6;
    public static final int CALL_LISTEN_DARK_C = 0xFF34D399;
    public static final int CALL_LISTEN_DARK_GLOW = 0xFF38BDF8;

    public static final int CALL_LISTEN_LIGHT_A = 0xFF00B4D8;
    public static final int CALL_LISTEN_LIGHT_B = 0xFF0077B6;
    public static final int CALL_LISTEN_LIGHT_C = 0xFF10B981;
    public static final int CALL_LISTEN_LIGHT_GLOW = 0xFF00B4D8;

    public static final int CALL_SPEAK_DARK_A = 0xFF60A5FA;
    public static final int CALL_SPEAK_DARK_B = 0xFFA78BFA;
    public static final int CALL_SPEAK_DARK_C = 0xFFF472B6;
    public static final int CALL_SPEAK_DARK_GLOW = 0xFF818CF8;

    public static final int CALL_SPEAK_LIGHT_A = 0xFF2563EB;
    public static final int CALL_SPEAK_LIGHT_B = 0xFF7C3AED;
    public static final int CALL_SPEAK_LIGHT_C = 0xFFDB2777;
    public static final int CALL_SPEAK_LIGHT_GLOW = 0xFF4F46E5;

    public static final int CALL_THINK_DARK_A = 0xFF818CF8;
    public static final int CALL_THINK_DARK_B = 0xFFC084FC;
    public static final int CALL_THINK_DARK_C = 0xFF38BDF8;
    public static final int CALL_THINK_DARK_GLOW = 0xFFA855F7;

    public static final int CALL_THINK_LIGHT_A = 0xFF6366F1;
    public static final int CALL_THINK_LIGHT_B = 0xFFA855F7;
    public static final int CALL_THINK_LIGHT_C = 0xFF0284C7;
    public static final int CALL_THINK_LIGHT_GLOW = 0xFF7C3AED;

    public static final int CALL_CONNECT_DARK_A = 0xFF06B6D4;
    public static final int CALL_CONNECT_DARK_B = 0xFF38BDF8;
    public static final int CALL_CONNECT_DARK_C = 0xFF6366F1;
    public static final int CALL_CONNECT_DARK_GLOW = 0xFF0EA5E9;

    public static final int CALL_CONNECT_LIGHT_A = 0xFF0891B2;
    public static final int CALL_CONNECT_LIGHT_B = 0xFF0369A1;
    public static final int CALL_CONNECT_LIGHT_C = 0xFF1D4ED8;
    public static final int CALL_CONNECT_LIGHT_GLOW = 0xFF0891B2;

    // ---- 6 级 Elevation 标尺 (dp，对齐 Material 3) ----
    public static final float ELEVATION_L0 = 0f;
    public static final float ELEVATION_L1 = 1f;
    public static final float ELEVATION_L2 = 3f;
    public static final float ELEVATION_L3 = 6f;
    public static final float ELEVATION_L4 = 8f;
    public static final float ELEVATION_L5 = 12f;
}
