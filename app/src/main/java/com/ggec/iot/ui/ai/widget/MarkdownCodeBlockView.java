package com.ggec.iot.ui.ai.widget;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.markdown.MdBlock;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;

/** Markdown 代码块：语言标签、复制动作和可横向滚动的正文。 */
final class MarkdownCodeBlockView extends LinearLayout {

    private final AiTheme theme;
    private final MarkdownView.Callbacks callbacks;
    private final TextView language;
    private final ImageView copyIcon;
    private final TextView copyLabel;
    private final TextView code;
    private final Runnable restoreCopy;
    private String current = "";

    MarkdownCodeBlockView(@NonNull AiTheme theme, @NonNull MarkdownView.Callbacks callbacks) {
        super(theme.context);
        this.theme = theme;
        this.callbacks = callbacks;
        setOrientation(VERTICAL);
        setBackground(theme.roundedStroke(theme.code, 14f, theme.cardStroke, 1f));
        setClipToOutline(true);
        setOutlineProvider(ViewOutlineProvider.BACKGROUND);

        LinearLayout header = new LinearLayout(theme.context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(theme.dp(12), 0, theme.dp(4), 0);
        language = theme.text(12, theme.text3, AiTheme.Weight.MEDIUM);
        header.addView(language, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout copy = new LinearLayout(theme.context);
        copy.setOrientation(HORIZONTAL);
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setPadding(theme.dp(8), 0, theme.dp(8), 0);
        copy.setBackground(theme.pressable(8));
        copy.setContentDescription(getContext().getString(R.string.ai_code_copy));
        copyIcon = theme.icon(R.drawable.ic_ai_copy, theme.text2);
        copy.addView(copyIcon, new LinearLayout.LayoutParams(theme.dp(14), theme.dp(14)));
        copyLabel = theme.text(12, theme.text2, AiTheme.Weight.MEDIUM);
        copyLabel.setText(R.string.ai_copy);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.setMarginStart(theme.dp(4));
        copy.addView(copyLabel, labelParams);
        header.addView(copy, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(34)));
        addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(36)));

        android.view.View divider = new android.view.View(theme.context);
        divider.setBackgroundColor(theme.cardStroke);
        addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(1f))));

        HorizontalScrollView scroller = new HorizontalScrollView(theme.context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(OVER_SCROLL_NEVER);
        code = theme.text(13, theme.text1);
        code.setTypeface(Typeface.MONOSPACE);
        code.setLineSpacing(theme.dpf(3), 1f);
        code.setPadding(theme.dp(12), theme.dp(2), theme.dp(12), theme.dp(12));
        scroller.addView(code, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroller, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        restoreCopy = () -> {
            copyIcon.setImageResource(R.drawable.ic_ai_copy);
            copyIcon.setColorFilter(theme.text2, android.graphics.PorterDuff.Mode.SRC_IN);
            AppMotion.animateTextColor(copyLabel, theme.text2, AppTokens.DURATION_EDGE);
            copyLabel.setText(R.string.ai_copy);
        };
        AppMotion.attachPressFeedback(copy, AppTokens.PRESS_SCALE_PILL);
        copy.setOnClickListener(view -> {
            callbacks.onCopyCode(current);
            copyIcon.setImageResource(R.drawable.ic_ai_check);
            copyIcon.setColorFilter(theme.confirm, android.graphics.PorterDuff.Mode.SRC_IN);
            AppMotion.pulseScale(copyIcon, 0.8f, AppTokens.DURATION_FAST);
            AppMotion.animateTextColor(copyLabel, theme.confirm, AppTokens.DURATION_EDGE);
            copyLabel.setText(R.string.ai_copied);
            removeCallbacks(restoreCopy);
            postDelayed(restoreCopy, 1500);
        });
    }

    void bind(@NonNull MdBlock.Code block) {
        current = block.text();
        String name = block.language() == null ? "" : block.language().strip();
        language.setText(name.isEmpty() ? "code" : name);
        if (!block.text().contentEquals(code.getText())) {
            code.setText(block.text());
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(restoreCopy);
        super.onDetachedFromWindow();
    }
}
