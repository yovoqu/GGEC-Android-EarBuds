package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;

/**
 * 通话异常中断恢复面板 (AiCallErrorView)：
 * 全面基于 {@link AiTheme} 语义化调色系统构建，严禁硬编码，自适应深浅色模式。
 */
public final class AiCallErrorView extends LinearLayout {

    public interface Listener {
        void onErrorAction(@NonNull AiCallUiState.Action action);
    }

    private final AiTheme theme;
    private final TextView reasonText;
    private final TextView actionButton;
    private final Listener listener;

    private AiCallUiState.Action currentAction = AiCallUiState.Action.NONE;

    public AiCallErrorView(@NonNull Context context, @NonNull AiTheme theme, @NonNull Listener listener) {
        super(context);
        this.theme = theme;
        this.listener = listener;

        int padH = theme.dp(AiTheme.PAGE_INSET);
        int padV = theme.dp(AiTheme.SPACE_L);

        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(padH, padV, padH, padV);

        // 沉浸磨砂恢复卡片底座
        GradientDrawable bg = theme.roundedStroke(
                theme.glass, AiTheme.RADIUS_FIELD, theme.alertSoft, 1.2f);
        setBackground(bg);

        // 警告图标
        ImageView icon = theme.icon(R.drawable.ic_ai_warning, theme.alert);
        int iconSize = theme.dp(32f);
        addView(icon, new LayoutParams(iconSize, iconSize));

        // 错误原因描述
        reasonText = theme.text(AiTheme.TEXT_BODY, theme.text2);
        reasonText.setGravity(Gravity.CENTER);
        LayoutParams reasonParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        reasonParams.topMargin = theme.dp(AiTheme.SPACE_M);
        reasonParams.bottomMargin = theme.dp(AiTheme.SPACE_L);
        addView(reasonText, reasonParams);

        // 操作恢复按钮
        actionButton = theme.text(AiTheme.TEXT_BODY, AiTheme.MEDIA_WHITE, AiTheme.Weight.MEDIUM);
        actionButton.setGravity(Gravity.CENTER);
        actionButton.setPadding(theme.dp(AiTheme.SPACE_XL), theme.dp(AiTheme.SPACE_M),
                theme.dp(AiTheme.SPACE_XL), theme.dp(AiTheme.SPACE_M));

        GradientDrawable btnBg = theme.rounded(theme.alert, 999f);
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(theme.base.rippleOnAlert), btnBg, null);
        actionButton.setBackground(ripple);
        actionButton.setClickable(true);
        actionButton.setFocusable(true);
        AppMotion.attachPressFeedback(actionButton, AppTokens.PRESS_SCALE_PILL);
        actionButton.setOnClickListener(v -> {
            if (currentAction != AiCallUiState.Action.NONE) {
                listener.onErrorAction(currentAction);
            }
        });

        LayoutParams btnParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(actionButton, btnParams);

        setVisibility(GONE);
    }

    public void render(@Nullable @StringRes Integer reasonRes, @NonNull AiCallUiState.Action action) {
        this.currentAction = action;
        boolean animate = isAttachedToWindow() && isLaidOut();
        if (action == AiCallUiState.Action.NONE && reasonRes == null) {
            AppMotion.setVisibilityScaleFade(this, false, animate);
            return;
        }

        AppMotion.setVisibilityScaleFade(this, true, animate);
        // 失败分类缺失时只说“出了点问题”，不替协议编一个具体原因（原先显示成网络失败）。
        reasonText.setText(reasonRes != null ? reasonRes : R.string.ai_call_error_unknown);

        boolean hasAction = action != AiCallUiState.Action.NONE;
        if (hasAction) {
            actionButton.setText(action == AiCallUiState.Action.SETTINGS
                    ? R.string.ai_call_failed_action
                    : R.string.ai_call_retry);
        }
        HeightRevealAnimator.setExpanded(actionButton, hasAction, animate, AppTokens.DURATION_EDGE);
    }
}
