package com.ggec.iot.ui.ai.call.subtitle;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.text.LineBreaker;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 单条字幕回合独立视图组件 (Single Subtitle Turn Item View)。
 *
 * <p>遵循高内聚组件化原则：
 * <ul>
 *   <li><b>独立标头</b>：角色微型微光圆点指示灯与角色字标；</li>
 *   <li><b>图片缩略图</b>：支持 AI 记录仪/吊坠拍照回传图片消息展示（安全降采样与按 id 缓存）；</li>
 *   <li><b>自适应正文</b>：采用 {@code WRAP_CONTENT} 与自然排版折行；</li>
 *   <li><b>严格基准线</b>：正文左边缘与标头垂直对齐，多行自然折行排版。</li>
 * </ul>
 * </p>
 */
public final class AiSubtitleItemView extends LinearLayout {

    private static final float MESSAGE_TEXT_SIZE_SP = 14.5f;
    private static final float IMAGE_MAX_WIDTH_DP = 160f;
    private static final float IMAGE_HEIGHT_DP = 108f;
    private static final float IMAGE_RADIUS_DP = 12f;
    private static final int IMAGE_DECODE_MAX_PX = 480;
    private static final int BITMAP_CACHE_MAX_KB = 4 * 1024;

    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<>(BITMAP_CACHE_MAX_KB) {
        @Override
        protected int sizeOf(@NonNull String key, @NonNull Bitmap value) {
            return Math.max(1, value.getAllocationByteCount() / 1024);
        }
    };
    private static final ExecutorService DECODE_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ai-subtitle-image-decode");
        thread.setDaemon(true);
        return thread;
    });

    private final AiTheme theme;
    private final View roleDot;
    private final TextView roleText;
    private final ImageView imageView;
    private final TextView contentText;
    private boolean hasBound;
    @Nullable
    private String boundImageKey;

    public AiSubtitleItemView(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);

        // 1. 角色标识行：[微型彩色状态点] [角色标签 "AI" / "你"]
        LinearLayout roleHeader = new LinearLayout(context);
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

        // 2. 图片消息缩略图（仅包含图片时可见）
        imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setContentDescription(context.getString(R.string.ai_call_subtitle_image_desc));
        int radiusPx = theme.dp(IMAGE_RADIUS_DP);
        imageView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        imageView.setClipToOutline(true);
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
    }

    public void bind(@NonNull AiSubtitleItem item, boolean isLast) {
        int nextBottomMargin = isLast ? 0 : theme.dp(12f);
        LayoutParams lp = (LayoutParams) getLayoutParams();
        if (lp == null) {
            lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = nextBottomMargin;
            setLayoutParams(lp);
        } else if (lp.bottomMargin != nextBottomMargin) {
            lp.bottomMargin = nextBottomMargin;
            setLayoutParams(lp);
        }

        boolean animate = hasBound && isAttachedToWindow() && isLaidOut();
        hasBound = true;
        int roleColor = item.isUser() ? theme.text3 : theme.brand;
        SurfaceEdgeAnimator.apply(roleDot,
                SurfaceEdgeSpec.oval(roleColor, 0, 0f, 0f), animate);
        AppMotion.animateTextColor(roleText, roleColor, animate ? AppTokens.DURATION_EDGE : 0L);
        roleText.setText(item.isUser() ? R.string.ai_call_tag_user : R.string.ai_call_tag_ai);
        AppMotion.animateTextColor(contentText, isLast ? theme.text1 : theme.text2,
                animate ? AppTokens.DURATION_EDGE : 0L);

        // 图片缩略图绑定（按 itemId LRU 缓存 + 后台线程异步降采样解码，绝不阻塞主线程）
        if (item.hasImage() && item.imageBytes() != null) {
            String key = item.id();
            if (!key.equals(boundImageKey)) {
                boundImageKey = key;
                Bitmap cached = BITMAP_CACHE.get(key);
                if (cached != null) {
                    imageView.setImageBitmap(cached);
                    imageView.setVisibility(VISIBLE);
                } else {
                    imageView.setImageDrawable(null);
                    imageView.setVisibility(GONE);
                    byte[] rawBytes = item.imageBytes();
                    DECODE_EXECUTOR.execute(() -> {
                        Bitmap decoded = decodeSampled(rawBytes, IMAGE_DECODE_MAX_PX);
                        if (decoded != null) {
                            BITMAP_CACHE.put(key, decoded);
                        }
                        post(() -> {
                            if (!key.equals(boundImageKey)) {
                                return;
                            }
                            if (decoded != null) {
                                imageView.setImageBitmap(decoded);
                                imageView.setVisibility(VISIBLE);
                            } else {
                                imageView.setImageDrawable(null);
                                imageView.setVisibility(GONE);
                            }
                        });
                    });
                }
            } else if (imageView.getDrawable() != null) {
                imageView.setVisibility(VISIBLE);
            }
        } else {
            boundImageKey = null;
            imageView.setImageDrawable(null);
            imageView.setVisibility(GONE);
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

    @Nullable
    private static Bitmap decodeSampled(@NonNull byte[] bytes, int maxEdgePx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while (bounds.outWidth / sample > maxEdgePx || bounds.outHeight / sample > maxEdgePx) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private static GradientDrawable createDotDrawable(int color) {
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(color);
        return dotBg;
    }
}
