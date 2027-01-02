package com.ggec.iot.ui.ai.chat;

import android.graphics.Outline;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiImagePreviewDialog;
import com.ggec.iot.ui.ai.common.AiMessageImageLoader;
import com.ggec.iot.ui.ai.common.AiToolStepCardView;
import com.ggec.iot.ui.ai.common.ToolCardExpandState;
import com.ggec.iot.ui.ai.widget.AiTypingDotsView;
import com.ggec.iot.ui.ai.widget.MarkdownView;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;

import java.util.Objects;

/**
 * 助手或工具的一条消息：头部（头像和模型/工具名）、可折叠的思考过程、图片附件（如设备拍照结果）、
 * 正文（Markdown）、异常说明（停止、截断、出错）、底部的复制重试删除和耗时。
 * 流式输出时同一个视图会被反复 {@link #bind}，只有真正变化的部分才会重画。
 */
final class AiAssistantMessageView extends LinearLayout {

    private static final float IMAGE_WIDTH_DP = 216f;
    private static final float IMAGE_HEIGHT_DP = 152f;
    private static final float IMAGE_RADIUS_DP = 14f;
    private static final int IMAGE_DECODE_MAX_PX = 640;

    private final AiTheme theme;
    private final LinearLayout header;
    private final ImageView badge;
    private final TextView name;
    private final TextView originBadge;
    private final AiToolStepCardView toolCard;
    private final AiReasoningView reasoning;
    private final AiTypingDotsView typing;
    private final ImageView imageView;
    private final MarkdownView markdown;
    private final AiMessageNoticeView notice;
    private final AiAssistantFooterView footer;
    @Nullable
    private final Runnable onImageHeightChanged;
    @Nullable
    private final ToolCardExpandState toolExpandState;

    private AiMessageUi message;
    private String shownText = "";
    private String boundMessageId = "";

    AiAssistantMessageView(
            @NonNull AiTheme theme,
            @NonNull AiMessageActions actions,
            @Nullable Runnable onImageHeightChanged) {
        this(theme, actions, onImageHeightChanged, null);
    }

    AiAssistantMessageView(
            @NonNull AiTheme theme,
            @NonNull AiMessageActions actions,
            @Nullable Runnable onImageHeightChanged,
            @Nullable ToolCardExpandState toolExpandState) {
        super(theme.context);
        this.theme = theme;
        this.onImageHeightChanged = onImageHeightChanged;
        this.toolExpandState = toolExpandState;
        setOrientation(VERTICAL);
        setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_M),
                theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_S));

        // 0. 统一 Agent 工具调用步骤卡片（当 Role.TOOL 携带结构化 ToolTrace 时独占渲染）
        toolCard = new AiToolStepCardView(theme.context, theme);
        toolCard.setVisibility(GONE);
        addView(toolCard, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. 头部：极光微徽标 + 模型名 / 工具调用名，清晰区分用户、工具与助手回合
        header = new LinearLayout(theme.context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        badge = theme.icon(R.drawable.ic_ai_bolt, theme.onBrand);
        int badgeSize = theme.dp(20f);
        int badgePad = theme.dp(4f);
        badge.setPadding(badgePad, badgePad, badgePad, badgePad);
        badge.setBackground(theme.gradient(theme.aiGlowStart, theme.aiGlowMid, 10f));
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(badgeSize, badgeSize);
        badgeParams.setMarginEnd(theme.dp(8f));
        header.addView(badge, badgeParams);

        name = theme.text(AiTheme.TEXT_CAPTION, theme.text2, AiTheme.Weight.MEDIUM);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        originBadge = theme.text(10.5f, theme.brand, AiTheme.Weight.MEDIUM);
        originBadge.setSingleLine(true);
        int pillPadH = theme.dp(7f);
        int pillPadV = theme.dp(2f);
        originBadge.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);
        originBadge.setBackground(theme.rounded(
                ColorUtils.setAlphaComponent(theme.brand, theme.isDark() ? 0x2E : 0x1A), 10f));
        originBadge.setVisibility(GONE);
        LinearLayout.LayoutParams originBadgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        originBadgeLp.setMarginStart(theme.dp(6f));
        header.addView(originBadge, originBadgeLp);

        addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        reasoning = new AiReasoningView(theme, actions);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = theme.dp(8);
        addView(reasoning, cardParams);

        // 等待首字
        typing = new AiTypingDotsView(theme.context, theme.text3, theme.density);
        LinearLayout.LayoutParams typingParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        typingParams.topMargin = theme.dp(6);
        addView(typing, typingParams);

        // 图片附件（例如主动感知触发缩略图，与右侧用户即时消息图片清晰区分，点击支持全屏预览）
        imageView = new ImageView(theme.context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setClickable(true);
        imageView.setFocusable(true);
        imageView.setContentDescription(theme.context.getString(R.string.ai_call_subtitle_image_desc));
        int radiusPx = theme.dp(IMAGE_RADIUS_DP);
        imageView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        imageView.setClipToOutline(true);
        AppMotion.attachPressFeedback(imageView, AppTokens.PRESS_SCALE_CARD);
        imageView.setVisibility(GONE);
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(
                theme.dp(IMAGE_WIDTH_DP), theme.dp(IMAGE_HEIGHT_DP));
        imageParams.topMargin = theme.dp(8);
        addView(imageView, imageParams);

        // 正文
        markdown = new MarkdownView(theme, AiTheme.TEXT_BODY, theme.text1, new MarkdownView.Callbacks() {
            @Override
            public void onLinkClick(@NonNull String url) {
                actions.onLink(url);
            }

            @Override
            public void onCopyCode(@NonNull String code) {
                actions.onCopyCode(code);
            }
        });
        LinearLayout.LayoutParams markdownParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        markdownParams.topMargin = theme.dp(8);
        addView(markdown, markdownParams);

        notice = new AiMessageNoticeView(theme, new AiMessageNoticeView.Listener() {
            @Override
            public void onContinue() {
                actions.onContinue();
            }

            @Override
            public void onRetry() {
                actions.onRegenerate();
            }
        });
        LinearLayout.LayoutParams noticeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noticeParams.topMargin = theme.dp(10);
        addView(notice, noticeParams);

        footer = new AiAssistantFooterView(theme, new AiAssistantFooterView.Listener() {
            @Override
            public void onCopy(@NonNull String text) {
                actions.onCopy(text);
            }

            @Override
            public void onRegenerate() {
                actions.onRegenerate();
            }

            @Override
            public void onDelete(@NonNull String messageId) {
                actions.onDelete(messageId);
            }
        });
        LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(40));
        footerParams.topMargin = theme.dp(4);
        footerParams.setMarginStart(-theme.dp(10));
        addView(footer, footerParams);

        setOnLongClickListener(view -> {
            if (message != null && !message.streaming() && !message.isTool()) {
                actions.onLongPress(this, message);
                return true;
            }
            return false;
        });
    }

    void bind(@NonNull AiMessageUi next) {
        boolean sameMessage = Objects.equals(next.id(), boundMessageId);
        boundMessageId = next.id();
        boolean animate = sameMessage && isAttachedToWindow() && isLaidOut();

        message = next;
        AgentToolPresentation presentation = next.toolPresentation();
        if (presentation != null) {
            hideMessageContentForToolCard();
            toolCard.bind(next.id(), presentation, toolExpandState, onImageHeightChanged);
            return;
        }

        toolCard.clear();
        if (next.isTool()) {
            hideAllMessageContent();
            return;
        }

        header.setVisibility(VISIBLE);
        switch (next.origin()) {
            case PROACTIVE_COMPANION -> {
                name.setText(R.string.ai_assistant_name);
                originBadge.setText(R.string.ai_origin_proactive_companion);
                originBadge.setVisibility(VISIBLE);
            }
            case SYSTEM2_INSIGHT -> {
                name.setText(R.string.ai_assistant_name);
                originBadge.setText(R.string.ai_origin_system2_insight);
                originBadge.setVisibility(VISIBLE);
            }
            default -> {
                originBadge.setVisibility(GONE);
                name.setText(next.modelLabel().isEmpty()
                        ? theme.context.getString(R.string.ai_assistant_name)
                        : next.modelLabel());
            }
        }
        reasoning.bind(next);
        AppMotion.setVisibilityFade(typing, next.waitingForFirstToken(), animate);

        byte[] imageBytes = next.imageBytes();
        if (imageBytes != null && imageBytes.length > 0) {
            AiMessageImageLoader.bind(
                    imageView, next.id(), imageBytes, IMAGE_DECODE_MAX_PX, onImageHeightChanged);
            String imageMessageId = next.id();
            imageView.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                AiImagePreviewDialog.show(v.getContext(), imageMessageId, imageBytes);
            });
        } else {
            imageView.setOnClickListener(null);
            AiMessageImageLoader.clear(imageView);
        }

        boolean hasText = !next.text().isEmpty();
        markdown.setVisibility(hasText ? VISIBLE : GONE);
        if (hasText && !next.text().equals(shownText)) {
            markdown.setMarkdown(next.text());
        }
        shownText = hasText ? next.text() : "";
        notice.bind(next, animate);
        footer.bind(next, animate);
    }

    private void hideAllMessageContent() {
        header.setVisibility(GONE);
        reasoning.setVisibility(GONE);
        typing.setVisibility(GONE);
        imageView.setOnClickListener(null);
        AiMessageImageLoader.clear(imageView);
        markdown.setVisibility(GONE);
        notice.setVisibility(GONE);
        footer.setVisibility(GONE);
    }

    private void hideMessageContentForToolCard() {
        hideAllMessageContent();
        toolCard.setVisibility(VISIBLE);
    }
}
