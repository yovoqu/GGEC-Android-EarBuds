package com.ggec.iot.ui.ai.chat;

import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiKeyboard;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.yohu.youi.api.theme.YoFonts;

/**
 * 悬浮光感底部输入舱：
 * 聚焦时边框轻亮品牌细线，输入后切换为高对比渐变发送胶囊，生成中切换为停止按钮。
 */
public final class AiComposerView extends LinearLayout {

    public interface Listener {
        void onSend(@NonNull String text);
        void onStop();
        void onDraftChanged(@NonNull String draft);
    }

    private static final int MAX_LINES = 5;
    private static final int LOOK_SEND = 1;
    private static final int LOOK_STOP = 2;
    private static final int LOOK_DISABLED = 3;

    private final AiTheme theme;
    private final LinearLayout field;
    private final EditText input;
    private final TextView meta;
    private final ImageView actionButton;

    @Nullable
    private Listener listener;
    private boolean enabled;
    private boolean generating;
    private boolean applyingDraft;
    private boolean focused;
    private int actionLook = -1;
    private int hintRes;

    public AiComposerView(@NonNull AiTheme theme) {
        super(theme.context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_S),
                theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_M));

        meta = theme.text(AiTheme.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(theme.dp(10f), theme.dp(4f), theme.dp(10f), theme.dp(4f));
        meta.setBackground(theme.rounded(theme.fill, AppTokens.RADIUS_PILL));
        LayoutParams metaParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        addView(meta, metaParams);

        field = new LinearLayout(theme.context);
        field.setOrientation(HORIZONTAL);
        field.setGravity(Gravity.BOTTOM);
        field.setElevation(theme.dp(4f));
        field.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(
                theme.dark ? AiTheme.MEDIA_BLACK : theme.text1, theme.dark ? 0x40 : 0x10));
        field.setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(
                theme.dark ? AiTheme.MEDIA_BLACK : theme.text1, theme.dark ? 0x20 : 0x08));
        addView(field, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        input = new EditText(theme.context);
        input.setBackground(null);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, AiTheme.TEXT_INPUT);
        input.setTextColor(theme.text1);
        input.setHintTextColor(theme.hint);
        input.setHint(R.string.ai_composer_hint);
        input.setMaxLines(MAX_LINES);
        input.setMinLines(1);
        input.setIncludeFontPadding(false);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setLineSpacing(theme.dpf(3f), 1f);
        input.setPadding(theme.dp(18f), theme.dp(13f), theme.dp(AiTheme.SPACE_S), theme.dp(13f));
        YoFonts.applyRegular(input);
        field.addView(input, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        actionButton = new ImageView(theme.context);
        actionButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = theme.dp(9f);
        actionButton.setPadding(pad, pad, pad, pad);
        LayoutParams sendParams = new LayoutParams(theme.dp(38f), theme.dp(38f));
        sendParams.setMarginEnd(theme.dp(6f));
        sendParams.bottomMargin = theme.dp(6f);
        field.addView(actionButton, sendParams);

        input.setOnFocusChangeListener((v, hasFocus) -> {
            focused = hasFocus;
            refreshFieldSurface();
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                refreshActionButton();
                if (!applyingDraft && listener != null) {
                    listener.onDraftChanged(text.toString());
                }
            }
        });
        actionButton.setOnClickListener(view -> onActionClick());
        applyState(false, false, null);
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    private void applyState(boolean enabled, boolean generating, @Nullable String modelChip) {
        boolean wasEnabled = this.enabled;
        this.enabled = enabled;
        this.generating = generating;
        input.setFocusable(enabled);
        input.setFocusableInTouchMode(enabled);
        int nextHint = enabled ? R.string.ai_composer_hint : R.string.ai_composer_hint_setup;
        if (nextHint != hintRes) {
            hintRes = nextHint;
            input.setHint(nextHint);
            input.setHintTextColor(enabled ? theme.hint : theme.text3);
        }
        String text = modelChip != null && !modelChip.isEmpty()
                ? modelChip : theme.context.getString(R.string.ai_model_none);
        if (!text.contentEquals(meta.getText())) {
            meta.setText(text);
        }
        boolean hasModel = modelChip != null && !modelChip.isEmpty();
        setVisibleState(meta, !hasModel);
        if (wasEnabled && !enabled) {
            input.clearFocus();
            focused = false;
        }
        refreshFieldSurface();
        refreshActionButton();
    }

    public void setState(@NonNull AiChatUiState.Composer state) {
        applyState(state.enabled(), state.generating(), state.modelChip());
    }

    private void refreshFieldSurface() {
        int bgColor = enabled ? theme.cardElevated : theme.fill;
        int strokeColor = (enabled && focused) ? theme.brandBorder : theme.cardStroke;
        float strokeWidth = (enabled && focused) ? 1.3f : 1f;
        field.setBackground(theme.roundedStroke(bgColor, 26f, strokeColor, strokeWidth));
    }

    public void setDraft(@NonNull String draft) {
        if (draft.contentEquals(input.getText())) {
            return;
        }
        applyingDraft = true;
        try {
            input.setText(draft);
            input.setSelection(input.length());
        } finally {
            applyingDraft = false;
        }
    }

    public void hideKeyboard() {
        AiKeyboard.hide(input);
    }

    private void onActionClick() {
        if (listener == null) {
            return;
        }
        if (generating) {
            listener.onStop();
            return;
        }
        String text = input.getText().toString().strip();
        if (enabled && !text.isEmpty()) {
            input.setText("");
            listener.onSend(text);
        }
    }

    private void setVisibleState(@NonNull View view, boolean visible) {
        int target = visible ? VISIBLE : GONE;
        if (view.getVisibility() != target) {
            view.setVisibility(target);
        }
    }

    private void refreshActionButton() {
        boolean hasText = !input.getText().toString().isBlank();
        int look = generating ? LOOK_STOP
                : (enabled && hasText) ? LOOK_SEND
                : LOOK_DISABLED;
        actionButton.setEnabled(look != LOOK_DISABLED);
        if (look == actionLook) {
            return;
        }
        actionLook = look;
        switch (look) {
            case LOOK_SEND -> {
                actionButton.setImageResource(R.drawable.ic_ai_send);
                actionButton.setColorFilter(theme.onBrand, PorterDuff.Mode.SRC_IN);
                actionButton.setAlpha(1f);
                GradientDrawable bg = theme.gradient(theme.brand, theme.aiGlowMid, 19f);
                actionButton.setBackground(theme.pressable(bg, 19f));
                actionButton.setContentDescription(theme.context.getString(R.string.ai_send));
            }
            case LOOK_STOP -> {
                actionButton.setImageResource(R.drawable.ic_ai_stop);
                actionButton.setColorFilter(theme.onBrand, PorterDuff.Mode.SRC_IN);
                actionButton.setAlpha(1f);
                actionButton.setBackground(theme.pressable(theme.circle(theme.text1), 19f));
                actionButton.setContentDescription(theme.context.getString(R.string.ai_stop));
            }
            case LOOK_DISABLED -> {
                actionButton.setImageResource(R.drawable.ic_ai_send);
                actionButton.setColorFilter(theme.text3, PorterDuff.Mode.SRC_IN);
                actionButton.setAlpha(0.55f);
                actionButton.setBackground(theme.circle(theme.fill));
                actionButton.setContentDescription(theme.context.getString(R.string.ai_send));
            }
            default -> {
            }
        }
    }
}
