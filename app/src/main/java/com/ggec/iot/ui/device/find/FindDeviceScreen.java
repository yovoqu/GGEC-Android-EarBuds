package com.ggec.iot.ui.device.find;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.RadarPulseView;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceCardView;
import com.yohu.youi.api.platform.YoSystemBar;

/**
 * 查找设备页视图：居中耳机主图（响铃时触发同心声波扩散）+ 设备名 + 状态提示 +
 * 左右耳响铃高亮卡 + 停止响铃。纯渲染，所有意图经 {@link Listener} 上送。
 */
public final class FindDeviceScreen {

    public interface Listener {
        void onBack();

        void onRingLeft();

        void onRingRight();

        void onStop();
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final Listener listener;

    private final LinearLayout root;
    private final TextView nameView;
    private final TextView subtitleView;
    private final LinearLayout leftCard;
    private final TextView leftLabel;
    private final LinearLayout rightCard;
    private final TextView rightLabel;
    private final LinearLayout stopCard;
    private View heroGlow;
    private RadarPulseView soundWave;
    private ImageView heroImage;
    @Nullable
    private ObjectAnimator glowPulse;
    private boolean glowActive;

    public FindDeviceScreen(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        this.activity = activity;
        this.theme = DeviceTheme.of(activity);
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.page);

        LinearLayout headerBlock = new LinearLayout(activity);
        headerBlock.setOrientation(LinearLayout.VERTICAL);
        headerBlock.setBackgroundColor(theme.page);
        headerBlock.addView(buildHeader(), matchWrap());
        View headerHairline = ScrollEdgeController.createHairline(theme.base);
        headerBlock.addView(headerHairline);
        root.addView(headerBlock, matchWrap());

        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        ScrollEdgeController.attach(scroll, headerBlock, headerHairline, 2f);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        int side = theme.dp(DeviceTheme.PAGE_INSET);
        content.setPadding(side, theme.dp(DeviceTheme.SPACE_S), side,
                theme.dp(DeviceTheme.SPACE_XL));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(buildHero(), matchWrap());
        nameView = theme.text(DeviceTheme.TEXT_HEADLINE, theme.text1, DeviceTheme.Weight.MEDIUM);
        nameView.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams nameParams = matchWrap();
        nameParams.topMargin = theme.dp(DeviceTheme.SPACE_L);
        content.addView(nameView, nameParams);

        subtitleView = theme.text(DeviceTheme.TEXT_CALLOUT, theme.text3);
        subtitleView.setText(R.string.find_device_subtitle);
        subtitleView.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams subtitleParams = matchWrap();
        subtitleParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        content.addView(subtitleView, subtitleParams);

        TextView hint = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.text3);
        hint.setText(R.string.find_device_hint);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams hintParams = matchWrap();
        hintParams.topMargin = theme.dp(DeviceTheme.SPACE_XL);
        content.addView(hint, hintParams);

        LinearLayout cardsRow = new LinearLayout(activity);
        cardsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cardsParams = matchWrap();
        cardsParams.topMargin = theme.dp(DeviceTheme.SPACE_M);
        content.addView(cardsRow, cardsParams);

        leftLabel = theme.text(DeviceTheme.TEXT_TITLE, theme.text1, DeviceTheme.Weight.MEDIUM);
        leftLabel.setText(R.string.find_device_left);
        leftCard = ringCard(leftLabel, "L", listener::onRingLeft);

        rightLabel = theme.text(DeviceTheme.TEXT_TITLE, theme.text1, DeviceTheme.Weight.MEDIUM);
        rightLabel.setText(R.string.find_device_right);
        rightCard = ringCard(rightLabel, "R", listener::onRingRight);

        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        leftParams.rightMargin = theme.dp(DeviceTheme.CARD_GAP);
        cardsRow.addView(leftCard, leftParams);
        cardsRow.addView(rightCard, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        stopCard = stopCard();
        LinearLayout.LayoutParams stopParams = matchWrap();
        stopParams.topMargin = theme.dp(DeviceTheme.CARD_GAP);
        content.addView(stopCard, stopParams);

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = YoSystemBar.systemBarsAndCutout(insets);
            view.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
                if (glowActive) {
                    updateGlowPulse(true);
                }
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                updateGlowPulse(false);
            }
        });
    }

    @NonNull
    public View view() {
        return root;
    }

    public void render(@NonNull FindDeviceUiState state) {
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        FindDevicePhase phase = state.phase();
        boolean interactive = phase.isInteractive();
        boolean leftRinging = phase.isRinging(FindDevicePhase.RingSide.LEFT);
        boolean rightRinging = phase.isRinging(FindDevicePhase.RingSide.RIGHT);
        boolean anyRinging = phase.isRinging();

        nameView.setText(state.name().isEmpty()
                ? activity.getString(R.string.find_device_name_unknown)
                : state.name());
        subtitleView.setText(interactive
                ? R.string.find_device_subtitle
                : R.string.find_device_disconnected);

        if (heroImage != null) {
            AppMotion.animateAlpha(heroImage, interactive ? 1.0f : 0.45f,
                    animate ? AppTokens.DURATION_NORMAL : 0L);
        }
        if (soundWave != null) {
            soundWave.setActive(anyRinging);
        }

        leftLabel.setText(leftRinging ? R.string.find_device_left_ringing : R.string.find_device_left);
        rightLabel.setText(rightRinging ? R.string.find_device_right_ringing : R.string.find_device_right);
        styleRingCard(leftCard, leftLabel, leftRinging, interactive, animate);
        styleRingCard(rightCard, rightLabel, rightRinging, interactive, animate);

        setEnabled(stopCard, interactive);
        HeightRevealAnimator.setExpanded(stopCard, anyRinging || interactive, animate);
        SurfaceEdgeAnimator.apply(stopCard,
                SurfaceEdgeSpec.rounded(
                        anyRinging
                                ? ColorUtils.setAlphaComponent(theme.alert, theme.dark ? 0x24 : 0x10)
                                : theme.card,
                        anyRinging ? theme.alert : (theme.base.dark ? theme.base.stroke : 0),
                        anyRinging ? Math.max(1f, theme.base.dpf(1.2f))
                                : (theme.base.dark ? Math.max(1f, theme.base.dpf(0.75f)) : 0f),
                        theme.base.dpf(16f),
                        0f),
                animate);

        glowActive = interactive && !anyRinging;
        updateGlowPulse(glowActive);
    }

    private void styleRingCard(@NonNull LinearLayout card,
                               @NonNull TextView label,
                               boolean ringing,
                               boolean interactive,
                               boolean animate) {
        setEnabled(card, interactive);
        SurfaceEdgeSpec spec = SurfaceEdgeSpec.rounded(
                ringing
                        ? ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x24 : 0x10)
                        : theme.card,
                ringing ? theme.brand : (theme.base.dark ? theme.base.stroke : 0),
                ringing ? Math.max(1f, theme.base.dpf(1.25f))
                        : (theme.base.dark ? Math.max(1f, theme.base.dpf(0.75f)) : 0f),
                theme.base.dpf(16f),
                0f);
        SurfaceEdgeAnimator.apply(card, spec, animate);
        AppMotion.animateTextColor(label, ringing ? theme.brand : theme.text1,
                animate ? AppTokens.DURATION_EDGE : 0L);
    }

    private void setEnabled(@NonNull LinearLayout card, boolean enabled) {
        card.setEnabled(enabled);
        AppMotion.animateAlpha(card, enabled ? 1f : 0.4f, AppTokens.DURATION_FAST);
        card.setClickable(enabled);
    }

    private void updateGlowPulse(boolean active) {
        if (!active) {
            if (glowPulse != null) {
                glowPulse.cancel();
                glowPulse = null;
            }
            if (heroGlow != null) {
                heroGlow.setScaleX(1f);
                heroGlow.setScaleY(1f);
                heroGlow.setAlpha(0.75f);
            }
            return;
        }
        if (heroGlow == null || (glowPulse != null && glowPulse.isRunning())) {
            return;
        }
        glowPulse = ObjectAnimator.ofPropertyValuesHolder(
                heroGlow,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, 1.06f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f, 1.06f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.65f, 1.0f));
        glowPulse.setDuration(2400L);
        glowPulse.setRepeatCount(ValueAnimator.INFINITE);
        glowPulse.setRepeatMode(ValueAnimator.REVERSE);
        glowPulse.setInterpolator(new AccelerateDecelerateInterpolator());
        glowPulse.start();
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(theme.dp(DeviceTheme.HEADER_HEIGHT));
        int side = theme.dp(DeviceTheme.PAGE_INSET);
        header.setPadding(side, 0, side, 0);

        AppHeaderButton back = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.device_back)
                .onClick(v -> listener.onBack());
        header.addView(back, back.createLinearLayoutParams());

        TextView title = theme.text(DeviceTheme.TEXT_HEADLINE, theme.text1,
                DeviceTheme.Weight.MEDIUM);
        title.setText(R.string.find_device_title);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(DeviceTheme.SPACE_M));
        header.addView(title, titleParams);
        return header;
    }

    private View buildHero() {
        FrameLayout hero = new FrameLayout(activity);
        hero.setClipChildren(false);
        hero.setClipToPadding(false);
        hero.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(200f)));

        View glow = new View(activity);
        glow.setVisibility(View.GONE);
        heroGlow = glow;
        FrameLayout.LayoutParams glowParams = new FrameLayout.LayoutParams(
                theme.dp(200f), theme.dp(200f), Gravity.CENTER);
        hero.addView(glow, glowParams);

        soundWave = new RadarPulseView(activity);
        soundWave.setColor(theme.brand);
        soundWave.setActive(false);
        hero.addView(soundWave, new FrameLayout.LayoutParams(
                theme.dp(200f), theme.dp(200f), Gravity.CENTER));

        heroImage = new ImageView(activity);
        heroImage.setImageResource(R.drawable.ic_device_earbuds_placeholder);
        heroImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        hero.addView(heroImage, new FrameLayout.LayoutParams(
                theme.dp(140f), theme.dp(140f), Gravity.CENTER));
        return hero;
    }

    private LinearLayout ringCard(@NonNull TextView label, String badge, Runnable onClick) {
        LinearLayout card = DeviceCardView.pressable(activity, theme);

        card.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badgeView = theme.text(DeviceTheme.TEXT_CALLOUT, theme.onBrand,
                DeviceTheme.Weight.MEDIUM);
        badgeView.setText(badge);
        badgeView.setGravity(Gravity.CENTER);
        badgeView.setBackground(theme.circle(theme.brand));
        int size = theme.dp(28f);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(size, size);
        card.addView(badgeView, badgeParams);

        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    private LinearLayout stopCard() {
        LinearLayout card = DeviceCardView.pressable(activity, theme);
        card.setGravity(Gravity.CENTER);

        TextView label = theme.text(DeviceTheme.TEXT_TITLE, theme.alert,
                DeviceTheme.Weight.MEDIUM);
        label.setText(R.string.find_device_stop);
        card.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOnClickListener(v -> listener.onStop());
        return card;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
