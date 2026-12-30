package com.ggec.iot.ui.ai.chat;

import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiMessageImageLoader;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;

/**
 * 用户发出的消息：靠右的浅色气泡，支持纯文本、纯图片（如即时消息图片）与图文混排。
 * 不用品牌色，长按弹出操作菜单。
 */
final class AiUserMessageView extends FrameLayout {

    /** 超过这个行数折叠：一屏都是自己说的话，就看不见回答了。 */
    private static final int MAX_COLLAPSED_LINES = 6;
    private static final float IMAGE_WIDTH_DP = 216f;
    private static final float IMAGE_HEIGHT_DP = 152f;
    private static final float IMAGE_RADIUS_DP = 16f;
    private static final int IMAGE_DECODE_MAX_PX = 640;

    private final AiTheme theme;
    private final LinearLayout column;
    private final ImageView imageView;
    private final TextView bubble;
    private final TextView expand;
    @Nullable
    private final Runnable onImageHeightChanged;
    private AiMessageUi message;
    private boolean expanded;

    AiUserMessageView(
            @NonNull AiTheme theme,
            @NonNull AiMessageActions actions,
            @Nullable Runnable onImageHeightChanged) {
        super(theme.context);
        this.theme = theme;
        this.onImageHeightChanged = onImageHeightChanged;
        setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_S),
                theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_S));

        column = new LinearLayout(theme.context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.END);
        addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END));

        imageView = new ImageView(theme.context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setContentDescription(theme.context.getString(R.string.ai_call_subtitle_image_desc));
        int radiusPx = theme.dp(IMAGE_RADIUS_DP);
        imageView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        imageView.setClipToOutline(true);
        imageView.setVisibility(GONE);
        LinearLayout.LayoutParams imgParams = new LinearLayout.LayoutParams(
                theme.dp(IMAGE_WIDTH_DP), theme.dp(IMAGE_HEIGHT_DP));
        column.addView(imageView, imgParams);

        bubble = theme.text(AiTheme.TEXT_BODY, theme.text1);
        bubble.setLineSpacing(theme.dpf(3), 1f);
        bubble.setPadding(theme.dp(16), theme.dp(11), theme.dp(16), theme.dp(11));
        bubble.setBackground(theme.corners(theme.fill, 20, 20, 6, 20));
        bubble.setMaxWidth(Math.round(theme.context.getResources().getDisplayMetrics().widthPixels * 0.82f));
        bubble.setTextIsSelectable(false);
        LinearLayout.LayoutParams bubbleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        column.addView(bubble, bubbleParams);

        expand = theme.text(AiTheme.TEXT_SUBHEAD, theme.brand);
        expand.setText(R.string.ai_message_expand);
        expand.setPadding(0, theme.dp(AiTheme.SPACE_XS), theme.dp(AiTheme.SPACE_S), 0);
        expand.setVisibility(GONE);
        AppMotion.attachPressFeedback(expand, AppTokens.PRESS_SCALE_PILL);
        expand.setOnClickListener(view -> {
            expanded = !expanded;
            if (isAttachedToWindow() && isLaidOut()) {
                LayoutBoundsChoreographer.beginHeightTransition(this);
            }
            applyFolding();
        });
        LinearLayout.LayoutParams expandParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        expandParams.topMargin = theme.dp(AiTheme.SPACE_XS);
        column.addView(expand, expandParams);

        OnLongClickListener longPress = view -> {
            if (message != null) {
                actions.onLongPress(column, message);
            }
            return true;
        };
        bubble.setOnLongClickListener(longPress);
        imageView.setOnLongClickListener(longPress);
    }

    void bind(@NonNull AiMessageUi next) {
        message = next;
        byte[] imageBytes = next.imageBytes();
        boolean hasImage = imageBytes != null && imageBytes.length > 0;
        if (hasImage) {
            AiMessageImageLoader.bind(
                    imageView, next.id(), imageBytes, IMAGE_DECODE_MAX_PX, onImageHeightChanged);
        } else {
            AiMessageImageLoader.clear(imageView);
        }

        boolean hasText = !next.text().isBlank();
        LinearLayout.LayoutParams bubbleLp = (LinearLayout.LayoutParams) bubble.getLayoutParams();
        int nextTopMargin = hasImage && hasText ? theme.dp(6f) : 0;
        if (bubbleLp.topMargin != nextTopMargin) {
            bubbleLp.topMargin = nextTopMargin;
            bubble.setLayoutParams(bubbleLp);
        }

        if (!hasText && hasImage) {
            bubble.setVisibility(GONE);
            bubble.setText("");
            expand.setVisibility(GONE);
            return;
        }
        bubble.setVisibility(VISIBLE);
        boolean sameText = next.text().contentEquals(bubble.getText());
        if (!sameText) {
            bubble.setText(next.text());
            expanded = false;
        }
        applyFolding();
    }

    /**
     * 折叠只在真的超过 6 行时出现。用 post 是因为行数要等布局完成才知道，
     * 之前按字符数估算，中英混排估错得很离谱。
     */
    private void applyFolding() {
        bubble.setMaxLines(MAX_COLLAPSED_LINES);
        bubble.post(() -> {
            if (bubble.getVisibility() != VISIBLE || bubble.getLineCount() <= MAX_COLLAPSED_LINES) {
                expand.setVisibility(GONE);
                return;
            }
            bubble.setMaxLines(Integer.MAX_VALUE);
            int fullHeight = bubble.getHeight();
            bubble.setMaxLines(MAX_COLLAPSED_LINES);
            boolean overflows = fullHeight > bubble.getHeight();
            expand.setVisibility(overflows || expanded ? VISIBLE : GONE);
            bubble.setMaxLines(expanded ? Integer.MAX_VALUE : MAX_COLLAPSED_LINES);
            expand.setText(expanded
                    ? R.string.ai_message_collapse
                    : R.string.ai_message_expand);
        });
    }
}
