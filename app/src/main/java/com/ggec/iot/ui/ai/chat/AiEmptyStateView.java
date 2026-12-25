package com.ggec.iot.ui.ai.chat;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.orb.AiAvatarOrbView;
import com.ggec.iot.ui.ai.orb.OrbVisualState;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;

import java.util.ArrayList;
import java.util.List;

/**
 * 对话页空状态：极简光感居中视觉 + 就绪态快捷提问胶囊，消除首次进入的“空白页焦虑”。
 */
public final class AiEmptyStateView extends ScrollView {

    public interface Listener {
        void onSuggestion(@NonNull String text);
        void onOpenSettings();
    }

    private static final int[] STARTER_PROMPTS = {
            R.string.ai_starter_prompt_1,
            R.string.ai_starter_prompt_2,
            R.string.ai_starter_prompt_3
    };

    private static final float EMPTY_AVATAR_SIZE_DP = 88f;

    private final AiTheme theme;
    private final Listener listener;
    private final AiAvatarOrbView avatarOrb;
    private final AppAmbientEmptyView ambient;
    private final LinearLayout promptsContainer;
    private final List<View> starterChips = new ArrayList<>();

    private AiChatUiState.Welcome mode;
    private boolean voiceReady;
    private boolean chipsAnimated;

    public AiEmptyStateView(@NonNull AiTheme theme, @NonNull Listener listener) {
        super(theme.context);
        this.theme = theme;
        this.listener = listener;
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipToPadding(false);

        LinearLayout column = new LinearLayout(theme.context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        int padH = theme.dp(AiTheme.PAGE_INSET);
        column.setPadding(padH, theme.dp(AiTheme.SPACE_XL), padH, theme.dp(AiTheme.SPACE_XL));
        addView(column, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        avatarOrb = new AiAvatarOrbView(theme.context);
        avatarOrb.setOrbState(OrbVisualState.IDLE_READY, false, 0f);
        int orbPx = theme.dp(EMPTY_AVATAR_SIZE_DP);
        LinearLayout.LayoutParams orbLp = new LinearLayout.LayoutParams(orbPx, orbPx);
        orbLp.bottomMargin = theme.dp(AppTokens.SPACE_12);
        column.addView(avatarOrb, orbLp);

        ambient = new AppAmbientEmptyView(theme.context, theme.base);
        column.addView(ambient, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        promptsContainer = new LinearLayout(theme.context);
        promptsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams promptsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        promptsLp.topMargin = theme.dp(AppTokens.SPACE_24);
        column.addView(promptsContainer, promptsLp);
        buildStarterChips();
    }

    private void buildStarterChips() {
        for (int i = 0; i < STARTER_PROMPTS.length; i++) {
            @StringRes int promptRes = STARTER_PROMPTS[i];
            LinearLayout chip = new LinearLayout(theme.context);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(theme.dp(14f), theme.dp(12f), theme.dp(14f), theme.dp(12f));
            chip.setBackground(theme.pressable(
                    theme.roundedStroke(theme.cardElevated, AppTokens.RADIUS_MD, theme.cardStroke, 1f),
                    AppTokens.RADIUS_MD));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> listener.onSuggestion(theme.context.getString(promptRes)));
            AppMotion.attachPressFeedback(chip, AppTokens.PRESS_SCALE_CARD);

            TextView label = theme.text(AppTokens.TEXT_CALLOUT, theme.text1);
            label.setText(promptRes);
            label.setLineSpacing(theme.dpf(2f), 1f);
            chip.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView arrow = theme.icon(R.drawable.ic_dev_chevron_right, theme.text3);
            LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
                    theme.dp(16f), theme.dp(16f));
            arrowLp.setMarginStart(theme.dp(AppTokens.SPACE_8));
            chip.addView(arrow, arrowLp);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.topMargin = theme.dp(AppTokens.SPACE_8);
            }
            promptsContainer.addView(chip, lp);
            starterChips.add(chip);
        }
    }

    void setMode(@NonNull AiChatUiState.Welcome next) {
        setMode(next, false);
    }

    void setMode(@NonNull AiChatUiState.Welcome next, boolean voiceReady) {
        if (next == mode && voiceReady == this.voiceReady) {
            return;
        }
        mode = next;
        this.voiceReady = voiceReady;
        rebuild(next);
        ambient.playEntranceOnce();
    }

    private void rebuild(@NonNull AiChatUiState.Welcome next) {
        boolean animate = isAttachedToWindow() && isLaidOut();
        switch (next) {
            case SUGGESTIONS -> {
                avatarOrb.setOrbState(OrbVisualState.IDLE_READY, false, 0f);
                ambient.setEmblem(0, theme.brand, theme.aiGlowMid);
                ambient.setTitle(R.string.ai_welcome_title);
                ambient.setAction(0, null);
                ambient.setFootnote(0);
                HeightRevealAnimator.setExpanded(promptsContainer, true, animate);
                if (!chipsAnimated) {
                    chipsAnimated = true;
                    AppMotion.staggerEntrance(starterChips, 12f, 45L);
                }
            }
            case NEEDS_PLATFORM -> {
                avatarOrb.setOrbState(OrbVisualState.IDLE_READY, false, 0f);
                ambient.setEmblem(0, theme.brand, theme.aiGlowStart);
                ambient.setTitle(R.string.ai_setup_title);
                ambient.setAction(R.string.ai_call_failed_action, v -> listener.onOpenSettings());
                ambient.setFootnote(R.string.ai_privacy_hint);
                HeightRevealAnimator.setExpanded(promptsContainer, false, animate);
            }
            case NEEDS_MODEL -> {
                avatarOrb.setOrbState(OrbVisualState.IDLE_READY, false, 0f);
                ambient.setEmblem(0, theme.aiGlowMid, theme.aiGlowMid);
                ambient.setTitle(R.string.ai_pick_model_title);
                ambient.setAction(R.string.ai_call_failed_action, v -> listener.onOpenSettings());
                ambient.setFootnote(0);
                HeightRevealAnimator.setExpanded(promptsContainer, false, animate);
            }
            default -> {
            }
        }
    }
}
