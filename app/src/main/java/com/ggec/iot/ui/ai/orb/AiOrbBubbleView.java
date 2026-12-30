package com.ggec.iot.ui.ai.orb;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 悬浮球旁边的上下双气泡组件：
 * <ul>
 *   <li>上方：用户消息气泡（由 AI 设置开关控制，默认开启，仅当存在当前轮用户文本时显示）；</li>
 *   <li>下方：助手回复气泡（支持 9 态主题色、最多 3 行回复文本）；</li>
 *   <li>支持点击展开全屏通话与水平侧滑立即关闭。</li>
 * </ul>
 */
final class AiOrbBubbleView extends LinearLayout {

    private static final float MAX_WIDTH_DP = 232f;
    private static final float SWIPE_DISMISS_DP = 44f;

    private final AiTheme theme;

    // 上方用户气泡
    private final LinearLayout userBubble;
    private final TextView userBodyText;

    // 下方助手气泡
    private final LinearLayout assistantBubble;
    private final View statusDot;
    private final TextView statusLabel;
    private final TextView assistantBodyText;
    private final GradientDrawable assistantBg;
    private final GradientDrawable dotDrawable;

    @Nullable
    private String lastUserText;
    @Nullable
    private String lastAssistantText;
    @Nullable
    private OrbVisualState lastState;
    private boolean hiding;

    AiOrbBubbleView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @NonNull Runnable onTap,
            @NonNull Runnable onSwipeDismiss) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setGravity(Gravity.END);
        setClipChildren(false);
        setClipToPadding(false);

        // ---- 上方：用户消息气泡 ----
        userBubble = new LinearLayout(context);
        userBubble.setOrientation(VERTICAL);
        userBubble.setPadding(theme.dp(11f), theme.dp(7f), theme.dp(11f), theme.dp(7f));
        userBubble.setElevation(theme.dpf(6f));
        GradientDrawable userBg = new GradientDrawable();
        userBg.setColor(ColorUtils.setAlphaComponent(theme.brand, 0xE6));
        userBg.setCornerRadius(theme.dpf(14f));
        userBubble.setBackground(userBg);

        TextView userLabel = theme.text(10f, ColorUtils.setAlphaComponent(0xFFFFFFFF, 0xCC), AiTheme.Weight.MEDIUM);
        userLabel.setSingleLine(true);
        userLabel.setText(R.string.ai_orb_user_label);
        userBubble.addView(userLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        userBodyText = theme.text(AiTheme.TEXT_CAPTION, 0xFFFFFFFF, AiTheme.Weight.REGULAR);
        userBodyText.setMaxLines(2);
        userBodyText.setEllipsize(TextUtils.TruncateAt.END);
        userBodyText.setMaxWidth(theme.dp(MAX_WIDTH_DP));
        LinearLayout.LayoutParams userBodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        userBodyLp.topMargin = theme.dp(2f);
        userBubble.addView(userBodyText, userBodyLp);

        LinearLayout.LayoutParams userCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        userCardLp.bottomMargin = theme.dp(5f);
        userBubble.setVisibility(GONE);
        addView(userBubble, userCardLp);

        // ---- 下方：助手回复气泡 ----
        assistantBubble = new LinearLayout(context);
        assistantBubble.setOrientation(VERTICAL);
        assistantBubble.setPadding(theme.dp(12f), theme.dp(9f), theme.dp(12f), theme.dp(9f));
        assistantBubble.setElevation(theme.dpf(8f));

        assistantBg = new GradientDrawable();
        assistantBg.setColor(ColorUtils.setAlphaComponent(theme.cardElevated, 0xF2));
        assistantBg.setCornerRadius(theme.dpf(16f));
        assistantBg.setStroke(Math.max(1, theme.dp(1f)), theme.brandBorder);
        assistantBubble.setBackground(assistantBg);

        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(context);
        dotDrawable = new GradientDrawable();
        dotDrawable.setShape(GradientDrawable.OVAL);
        dotDrawable.setColor(theme.brand);
        statusDot.setBackground(dotDrawable);
        int dotSize = theme.dp(6f);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.setMarginEnd(theme.dp(6f));
        headerRow.addView(statusDot, dotLp);

        statusLabel = theme.text(11f, theme.text3, AiTheme.Weight.MEDIUM);
        statusLabel.setSingleLine(true);
        headerRow.addView(statusLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        assistantBubble.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        assistantBodyText = theme.text(AiTheme.TEXT_CAPTION, theme.text1, AiTheme.Weight.REGULAR);
        assistantBodyText.setMaxLines(3);
        assistantBodyText.setEllipsize(TextUtils.TruncateAt.END);
        assistantBodyText.setMaxWidth(theme.dp(MAX_WIDTH_DP));
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = theme.dp(3f);
        assistantBubble.addView(assistantBodyText, bodyLp);

        assistantBubble.setVisibility(GONE);
        addView(assistantBubble, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        installTouchGestures(onTap, onSwipeDismiss);
        setVisibility(GONE);
    }

    void setDockSide(boolean rightDocked) {
        setGravity(rightDocked ? Gravity.END : Gravity.START);
    }

    void render(
            @NonNull OrbVisualState state,
            @Nullable String userText,
            boolean showUser,
            @Nullable String assistantText,
            boolean showAssistant) {
        String uTrim = userText == null ? "" : userText.trim();
        String aTrim = assistantText == null ? "" : assistantText.trim();
        boolean visibleUser = showUser && !uTrim.isEmpty();
        boolean visibleAssistant = showAssistant && !aTrim.isEmpty();
        boolean visibleAny = visibleUser || visibleAssistant;

        if (!visibleAny) {
            if (getVisibility() == VISIBLE && !hiding) {
                hiding = true;
                animate().cancel();
                animate().alpha(0f).scaleX(0.92f).scaleY(0.92f)
                        .setDuration(AppTokens.DURATION_FAST)
                        .withEndAction(() -> {
                            if (!hiding) {
                                return;
                            }
                            hiding = false;
                            setTranslationX(0f);
                            setVisibility(GONE);
                            userBubble.setVisibility(GONE);
                            assistantBubble.setVisibility(GONE);
                        })
                        .start();
            }
            lastUserText = null;
            lastAssistantText = null;
            return;
        }

        if (visibleUser) {
            if (!uTrim.equals(lastUserText)) {
                lastUserText = uTrim;
                userBodyText.setText(uTrim);
            }
            userBubble.setVisibility(VISIBLE);
        } else {
            lastUserText = null;
            userBubble.setVisibility(GONE);
        }

        if (visibleAssistant) {
            if (lastState != state) {
                lastState = state;
                int accent = accentFor(state);
                dotDrawable.setColor(accent);
                assistantBg.setStroke(Math.max(1, theme.dp(1f)),
                        ColorUtils.setAlphaComponent(accent, 0x66));
                statusLabel.setText(labelFor(state));
            }
            if (!aTrim.equals(lastAssistantText)) {
                lastAssistantText = aTrim;
                assistantBodyText.setText(aTrim);
            }
            assistantBubble.setVisibility(VISIBLE);
        } else {
            lastAssistantText = null;
            assistantBubble.setVisibility(GONE);
        }

        // 无条件取消在途动画（尤其是正在淡出的隐藏动画），防止旧 withEndAction 吞掉新消息。
        animate().cancel();
        if (getVisibility() != VISIBLE || hiding || getAlpha() < 1f || getScaleX() < 1f) {
            boolean wasGone = getVisibility() != VISIBLE;
            hiding = false;
            setTranslationX(0f);
            if (wasGone) {
                setAlpha(0f);
                setScaleX(0.92f);
                setScaleY(0.92f);
                setVisibility(VISIBLE);
            }
            animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .start();
        }
    }

    private void installTouchGestures(@NonNull Runnable onTap, @NonNull Runnable onSwipeDismiss) {
        float dismissThreshold = theme.dpf(SWIPE_DISMISS_DP);
        float tapSlop = theme.dpf(8f);
        setOnTouchListener(new OnTouchListener() {
            private float downX;
            private float downY;
            private boolean swiping;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        downX = e.getRawX();
                        downY = e.getRawY();
                        swiping = false;
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = e.getRawX() - downX;
                        if (Math.abs(dx) > tapSlop) {
                            swiping = true;
                            setTranslationX(dx * 0.6f);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (swiping && Math.abs(dx) >= dismissThreshold) {
                            onSwipeDismiss.run();
                        } else if (!swiping && Math.hypot(dx, dy) <= tapSlop) {
                            onTap.run();
                        } else {
                            animate().translationX(0f).setDuration(150L).start();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        animate().translationX(0f).setDuration(150L).start();
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        });
    }

    private int accentFor(@NonNull OrbVisualState state) {
        return switch (state) {
            case CONNECTED_READY -> 0xFF2CE5A7;
            case VISUAL_OBSERVING -> 0xFF2EF2CE;
            case SILENT_LISTENING -> 0xFF38B6C8;
            case THINKING -> 0xFFB080FF;
            case SUSPENDED -> theme.warning;
            case ERROR -> 0xFFE5534B;
            case LISTENING_ACTIVE, SPEAKING, CONNECTING, WAKING -> theme.brand;
            case MUTED, PAUSED, IDLE_READY, WAKEUP_STANDBY, ENDED, HIDDEN -> theme.text3;
        };
    }

    @NonNull
    private String labelFor(@NonNull OrbVisualState state) {
        Context c = getContext();
        return switch (state) {
            case SPEAKING -> c.getString(R.string.ai_orb_state_speaking);
            case THINKING -> c.getString(R.string.ai_orb_state_thinking);
            case LISTENING_ACTIVE -> c.getString(R.string.ai_orb_state_listening);
            case VISUAL_OBSERVING -> c.getString(R.string.ai_orb_state_watching);
            case SILENT_LISTENING -> c.getString(R.string.ai_orb_state_silent_listening);
            case CONNECTED_READY -> c.getString(R.string.ai_orb_state_connected_ready);
            case WAKEUP_STANDBY -> c.getString(R.string.ai_orb_state_standby);
            case WAKING -> c.getString(R.string.ai_orb_state_waking);
            case CONNECTING -> c.getString(R.string.ai_orb_state_connecting);
            case SUSPENDED -> c.getString(R.string.ai_orb_state_reconnecting);
            case MUTED -> c.getString(R.string.ai_orb_state_muted);
            case PAUSED -> c.getString(R.string.ai_call_phase_paused);
            case ENDED -> c.getString(R.string.ai_orb_state_ended);
            case ERROR -> c.getString(R.string.ai_orb_state_error);
            default -> c.getString(R.string.ai_orb_state_listening);
        };
    }
}
