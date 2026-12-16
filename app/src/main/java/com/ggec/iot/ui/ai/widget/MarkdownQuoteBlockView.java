package com.ggec.iot.ui.ai.widget;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.markdown.MdBlock;

/** Markdown 引用块：左侧强调线与一份独立的嵌套 Markdown。 */
final class MarkdownQuoteBlockView extends LinearLayout {

    private final MarkdownView inner;

    MarkdownQuoteBlockView(@NonNull AiTheme theme, float textSp,
                           @NonNull MarkdownView.Callbacks callbacks) {
        super(theme.context);
        setOrientation(HORIZONTAL);
        setBackground(theme.rounded(theme.fill, 12f));
        int padH = theme.dp(12f);
        int padV = theme.dp(10f);
        setPadding(padH, padV, padH, padV);
        View bar = new View(theme.context);
        bar.setBackground(theme.gradient(theme.aiGlowStart, theme.aiGlowMid, 2f));
        addView(bar, new LinearLayout.LayoutParams(
                theme.dp(3), ViewGroup.LayoutParams.MATCH_PARENT));
        inner = new MarkdownView(theme, textSp, theme.text2, callbacks);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.setMarginStart(theme.dp(10));
        addView(inner, params);
    }

    void bind(@NonNull MdBlock.Quote block) {
        inner.setBlocks(block.blocks());
    }
}
