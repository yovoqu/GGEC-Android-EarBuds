package com.ggec.iot.ui.ai.common;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI 消息图片统一异步降采样解码与 LRU 缓存加载器：
 * <ul>
 *   <li>供通话实时字幕 ({@code AiSubtitleItemView}) 与文本对话页 ({@code AiUserMessageView} /
 *       {@code AiAssistantMessageView}) 共享复用，杜绝重复线程池与内存缓存；</li>
 *   <li>全部 {@link BitmapFactory} 解码在守护后台线程执行，零主线程阻塞；</li>
 *   <li>通过 {@code target.setTag(cacheKey)} 防止 RecyclerView 复用或列表变更导致错图覆盖；</li>
 *   <li>当图片从 {@code GONE -> VISIBLE} 展开高度时触发 {@code onVisibleLayout} 回调，
 *       驱动外层滚动容器即时补齐贴底偏移。</li>
 * </ul>
 */
public final class AiMessageImageLoader {

    private static final int BITMAP_CACHE_MAX_KB = 4 * 1024;

    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<>(BITMAP_CACHE_MAX_KB) {
        @Override
        protected int sizeOf(@NonNull String key, @NonNull Bitmap value) {
            return Math.max(1, value.getAllocationByteCount() / 1024);
        }
    };

    private static final ExecutorService DECODE_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ai-message-image-decode");
        thread.setDaemon(true);
        return thread;
    });

    private AiMessageImageLoader() {
    }

    @NonNull
    static String cacheKey(@NonNull String itemId, long byteLength, int maxEdgePx) {
        return itemId + ":" + byteLength + ":" + maxEdgePx;
    }

    public static void bind(
            @NonNull ImageView target,
            @NonNull String itemId,
            @NonNull byte[] imageBytes,
            int maxEdgePx,
            @Nullable Runnable onVisibleLayout) {
        if (imageBytes.length == 0) {
            clear(target);
            return;
        }
        String cacheKey = cacheKey(itemId, imageBytes.length, maxEdgePx);
        if (cacheKey.equals(target.getTag()) && target.getDrawable() != null) {
            if (target.getVisibility() != View.VISIBLE) {
                target.setVisibility(View.VISIBLE);
                if (onVisibleLayout != null) {
                    onVisibleLayout.run();
                }
            }
            return;
        }
        target.setTag(cacheKey);
        Bitmap cached = BITMAP_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            boolean wasHidden = target.getVisibility() != View.VISIBLE;
            target.setImageBitmap(cached);
            target.setVisibility(View.VISIBLE);
            if (wasHidden && onVisibleLayout != null) {
                onVisibleLayout.run();
            }
            return;
        }
        target.setImageDrawable(null);
        target.setVisibility(View.GONE);
        byte[] copy = imageBytes.clone();
        DECODE_EXECUTOR.execute(() -> {
            Bitmap decoded = decodeSampled(copy, maxEdgePx);
            if (decoded != null) {
                BITMAP_CACHE.put(cacheKey, decoded);
            }
            target.post(() -> {
                if (!cacheKey.equals(target.getTag())) {
                    return;
                }
                if (decoded != null) {
                    target.setImageBitmap(decoded);
                    target.setVisibility(View.VISIBLE);
                    if (onVisibleLayout != null) {
                        onVisibleLayout.run();
                    }
                } else {
                    target.setImageDrawable(null);
                    target.setVisibility(View.GONE);
                }
            });
        });
    }

    public static void clear(@NonNull ImageView target) {
        target.setTag(null);
        target.setImageDrawable(null);
        target.setVisibility(View.GONE);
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
}
