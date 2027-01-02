package com.ggec.iot.ui.ai.call.subtitle;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.text.LineBreaker;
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

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiImagePreviewDialog;
import com.ggec.iot.ui.ai.common.AiMessageImageLoader;
import com.ggec.iot.ui.ai.common.AiToolStepCardView;
import com.ggec.iot.ui.ai.common.ToolCardExpandState;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

/**
 * 单条字幕回合独立视图组件 (Single Subtitle Turn Item View)。
 *
 * <p>遵循高内聚组件化原则：
 * <ul>
 *   <li><b>角色严格区分</b>：{@link AiSubtitleItem.Speaker#USER}（用户即时消息/语音）、
 *       {@link AiSubtitleItem.Speaker#TOOL}（设备/工具主动拍照）与 {@link AiSubtitleItem.Speaker#AI}（助手回复）；</li>
 *   <li><b>图片缩略图</b>：复用 {@link AiMessageImageLoader} 异步降采样与缓存，图片展开后触发高度联动回调；</li>
 *   <li><b>自适应正文</b>：采用 {@code WRAP_CONTENT} 与自然排版折行；</li>
 *   <li><b>严格基准线</b>：正文左边缘与标头垂直对齐，多行自然折行排版。</li>
 * </ul>
 * </p>
 */
public final class AiSubtitleItemView extends LinearLayout {

    private static final float MESSAGE_TEXT_SIZE_SP = 14.5f;
    private static final float ITEM_BOTTOM_GAP_DP = 12f;
    private static final float IMAGE_MAX_WIDTH_DP = 160f;
    private static final float IMAGE_HEIGHT_DP = 108f;
    private static final float IMAGE_RADIUS_DP = 12f;
    private static final int IMAGE_DECODE_MAX_PX = 480;
    private static final int TOOL_ACCENT_COLOR = 0xFF2CE5A7;

    private final AiTheme theme;
    private final LinearLayout roleHeader;
    private final View roleDot;
    private final TextView roleText;
    private final ImageView imageView;
    private final TextView contentText;
    private final AiToolStepCardView toolCard;
    @Nullable
    private final Runnable onImageVisible;
    @Nullable
    private final ToolCardExpandState toolExpandState;
    private boolean hasBound;

    public AiSubtitleItemView(@NonNull Context context, @NonNull AiTheme theme) {
        this(context, theme, null, null);
    }

    public AiSubtitleItemView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @Nullable Runnable onImageVisible) {
        this(context, theme, onImageVisible, null);
    }

    public AiSubtitleItemView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @Nullable Runnable onImageVisible,
            @Nullable ToolCardExpandState toolExpandState) {
        super(context);
        this.theme = theme;
        this.onImageVisible = onImageVisible;
        this.toolExpandState = toolExpandState;
        setOrientation(VERTICAL);

        // 1. 角色标识行：[微型彩色状态点] [角色标签 "你" / "工具" / "GGEC Bot"]
        roleHeader = new LinearLayout(context);
        roleHeader.setOrientation(HORIZONTAL);
        roleHeader.setGravity(Gravity.CENTER_VERTICAL);

        roleDot = new View(context);
        int dotSize = theme.dp(5f);
        roleDot.setBackground(createDotDrawable(theme.brand));
        LayoutParams dotLp = new LayoutParams(dotSize, dotSize);
        dotLp.rightMargin = theme.dp(5f);
        roleHeader.addView(roleDot, dotLp);

        roleText = theme.text(11.5f, theme.brand, AiTheme.Weight.BOLD);
        roleText.setSingleLine(true);
        roleHeader.addView(roleText, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addView(roleHeader, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. 图片消息缩略图（仅包含图片时可见，点击可展开全屏预览框）
        imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setClickable(true);
        imageView.setFocusable(true);
        imageView.setContentDescription(context.getString(R.string.ai_call_subtitle_image_desc));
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
        LayoutParams imgLp = new LayoutParams(theme.dp(IMAGE_MAX_WIDTH_DP), theme.dp(IMAGE_HEIGHT_DP));
        imgLp.topMargin = theme.dp(4f);
        addView(imageView, imgLp);

        // 3. 消息正文：自适应高度包裹，多行自然折行
        contentText = theme.text(MESSAGE_TEXT_SIZE_SP, theme.text1);
        contentText.setLineSpacing(theme.dp(2f), 1.25f);
        contentText.setGravity(Gravity.START);
        contentText.setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY);

        LayoutParams contentLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        contentLp.topMargin = theme.dp(2.5f);
        addView(contentText, contentLp);

        // 4. 结构化工具调用步骤卡片（仅 Speaker.TOOL 显示，支持默认简洁与详细两档展开）
        toolCard = new AiToolStepCardView(context, theme);
        toolCard.setVisibility(GONE);
        addView(toolCard, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void bind(@NonNull AiSubtitleItem item, boolean isLast) {
        // 用自身 bottomPadding 承载条目间距，彻底与宿主容器 LayoutParams 类型解耦（兼容 RecyclerView / 任意 ViewGroup 及离屏测量）
        int nextBottomPad = isLast ? 0 : theme.dp(ITEM_BOTTOM_GAP_DP);
        if (getPaddingBottom() != nextBottomPad) {
            setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), nextBottomPad);
        }

        AgentToolPresentation presentation = item.toolPresentation();
        if (presentation != null) {
            roleHeader.setVisibility(GONE);
            imageView.setOnClickListener(null);
            AiMessageImageLoader.clear(imageView);
            contentText.setVisibility(GONE);
            toolCard.bind(item.id(), presentation, toolExpandState, onImageVisible);
            hasBound = true;
            return;
        }

        toolCard.clear();
        roleHeader.setVisibility(VISIBLE);

        boolean animate = hasBound && isAttachedToWindow() && isLaidOut();
        hasBound = true;
        int roleColor = switch (item.speaker()) {
            case USER -> theme.text3;
            case TOOL -> TOOL_ACCENT_COLOR;
            case AI -> theme.brand;
        };
        int roleLabelRes = resolveRoleLabelRes(item.speaker(), item.origin());
        SurfaceEdgeAnimator.apply(roleDot,
                SurfaceEdgeSpec.oval(roleColor, 0, 0f, 0f), animate);
        AppMotion.animateTextColor(roleText, roleColor, animate ? AppTokens.DURATION_EDGE : 0L);
        roleText.setText(roleLabelRes);
        AppMotion.animateTextColor(contentText, isLast ? theme.text1 : theme.text2,
                animate ? AppTokens.DURATION_EDGE : 0L);

        // 图片缩略图绑定（共享异步降采样解码 + 缓存，点击展开高清预览框）
        byte[] imgBytes = item.imageBytes();
        if (item.hasImage() && imgBytes != null) {
            AiMessageImageLoader.bind(
                    imageView, item.id(), imgBytes, IMAGE_DECODE_MAX_PX, onImageVisible);
            imageView.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                AiImagePreviewDialog.show(v.getContext(), item.id(), imgBytes);
            });
        } else {
            imageView.setOnClickListener(null);
            AiMessageImageLoader.clear(imageView);
        }

        String displayText = item.text();
        if (displayText.isEmpty() && item.hasImage()) {
            contentText.setVisibility(GONE);
            contentText.setText("");
        } else {
            if (!item.isFinal() && !displayText.endsWith("…")) {
                displayText = displayText + "…";
            }
            contentText.setVisibility(VISIBLE);
            if (!displayText.contentEquals(contentText.getText())) {
                contentText.setText(displayText);
            }
        }
    }

    private static int resolveRoleLabelRes(
            @NonNull AiSubtitleItem.Speaker speaker,
            @NonNull AiMessageOrigin origin) {
        return switch (speaker) {
            case USER -> R.string.ai_call_tag_user;
            case TOOL -> R.string.ai_call_tag_tool;
            case AI -> switch (origin) {
                case PROACTIVE_COMPANION -> R.string.ai_call_tag_ai_proactive;
                case SYSTEM2_INSIGHT -> R.string.ai_call_tag_ai_system2;
                default -> R.string.ai_call_tag_ai;
            };
        };
    }

    private static GradientDrawable createDotDrawable(int color) {
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(color);
        return dotBg;
    }
}
