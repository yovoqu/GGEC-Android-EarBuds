package com.ggec.iot.record.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * AV 调试页的媒体网格（图片 + 音频），按日期分组（日期 header 跨整行）。
 */
public final class AvMediaGridAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public interface OnMediaClickListener {
        void onMediaClick(@NonNull PendantMediaItem item);
    }

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_MEDIA = 1;

    private static final class Row {
        final boolean header;
        final String label;
        @Nullable
        final PendantMediaItem item;

        private Row(boolean header, String label, @Nullable PendantMediaItem item) {
            this.header = header;
            this.label = label;
            this.item = item;
        }

        static Row header(@NonNull String label) {
            return new Row(true, label, null);
        }

        static Row media(@NonNull PendantMediaItem item) {
            return new Row(false, "", item);
        }
    }

    private final Context context;
    private final OnMediaClickListener listener;
    private final List<Row> rows = new ArrayList<>();

    public AvMediaGridAdapter(@NonNull Context context, @NonNull OnMediaClickListener listener) {
        this.context = context;
        this.listener = listener;
    }

    /** 按日期分组重建网格。yyyy-MM-dd 倒序；组内按修改时间倒序。 */
    public void submit(@NonNull List<PendantMediaItem> items) {
        rows.clear();
        List<PendantMediaItem> sorted = new ArrayList<>(items);
        sorted.sort((a, b) -> Long.compare(b.lastModifiedMs(), a.lastModifiedMs()));

        Map<String, List<PendantMediaItem>> grouped = new LinkedHashMap<>();
        for (PendantMediaItem item : sorted) {
            String date = dateOf(item.lastModifiedMs());
            List<PendantMediaItem> list = grouped.get(date);
            if (list == null) {
                list = new ArrayList<>();
                grouped.put(date, list);
            }
            list.add(item);
        }
        for (Map.Entry<String, List<PendantMediaItem>> entry : grouped.entrySet()) {
            rows.add(Row.header(context.getString(R.string.record_av_debug_media_date,
                    entry.getKey(), entry.getValue().size())));
            for (PendantMediaItem item : entry.getValue()) {
                rows.add(Row.media(item));
            }
        }
        notifyDataSetChanged();
    }

    private static String dateOf(long millis) {
        return Instant.ofEpochMilli(millis)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .toString();
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @Override
    public int getItemViewType(int position) {
        return rows.get(position).header ? TYPE_HEADER : TYPE_MEDIA;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_HEADER) {
            TextView text = new TextView(context);
            text.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            text.setPadding(dp(2), dp(10), dp(2), dp(4));
            text.setTextColor(ContextCompat.getColor(context, R.color.record_text_secondary));
            text.setTextSize(12f);
            text.setTypeface(null, Typeface.BOLD);
            return new HeaderVH(text);
        }
        return new MediaVH(new MediaCell(context));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Row row = rows.get(position);
        if (holder instanceof HeaderVH) {
            ((HeaderVH) holder).text.setText(row.label);
            return;
        }
        MediaVH vh = (MediaVH) holder;
        PendantMediaItem item = row.item;
        if (item == null) {
            return;
        }
        vh.cell.bind(item, listener);
    }

    private final class HeaderVH extends RecyclerView.ViewHolder {
        final TextView text;

        HeaderVH(@NonNull TextView text) {
            super(text);
            this.text = text;
        }
    }

    private final class MediaVH extends RecyclerView.ViewHolder {
        final MediaCell cell;

        MediaVH(@NonNull MediaCell cell) {
            super(cell);
            this.cell = cell;
        }
    }

    private final class MediaCell extends LinearLayout {
        final ImageView image;
        final TextView icon;
        final View scrim;
        final TextView durationBadge;
        final TextView name;
        final TextView meta;

        MediaCell(@NonNull Context ctx) {
            super(ctx);
            setOrientation(VERTICAL);
            setPadding(dp(4), dp(4), dp(4), dp(6));
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.record_overlay));
            setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            setClickable(true);
            setFocusable(true);
            AppMotion.attachPressFeedback(this, AppTokens.PRESS_SCALE_CARD);

            FrameLayout thumb = new FrameLayout(ctx);
            thumb.setLayoutParams(new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(84)));
            image = new ImageView(ctx);
            image.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.addView(image);
            icon = new TextView(ctx);
            icon.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            icon.setGravity(Gravity.CENTER);
            icon.setTextSize(15f);
            icon.setTypeface(null, Typeface.BOLD);
            icon.setTextColor(ContextCompat.getColor(ctx, R.color.record_text_primary));
            thumb.addView(icon);

            // 底部渐变遮罩：让时长从「图片」自然过渡出来（透明 → 深色）。
            scrim = new View(ctx);
            FrameLayout.LayoutParams scrimParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
            scrimParams.gravity = Gravity.BOTTOM;
            scrim.setLayoutParams(scrimParams);
            scrim.setBackgroundResource(R.drawable.bg_av_thumb_scrim);
            scrim.setVisibility(View.GONE);
            thumb.addView(scrim);

            // 音频时长（右下角）。
            durationBadge = new TextView(ctx);
            FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeParams.gravity = Gravity.BOTTOM | Gravity.END;
            badgeParams.setMargins(0, 0, dp(6), dp(5));
            durationBadge.setLayoutParams(badgeParams);
            durationBadge.setTextSize(10f);
            durationBadge.setVisibility(View.GONE);
            thumb.addView(durationBadge);
            addView(thumb);

            name = new TextView(ctx);
            name.setSingleLine(true);
            name.setTextSize(11f);
            name.setTextColor(ContextCompat.getColor(ctx, R.color.record_text_primary));
            addView(name);

            meta = new TextView(ctx);
            meta.setSingleLine(true);
            meta.setTextSize(10f);
            meta.setTextColor(ContextCompat.getColor(ctx, R.color.record_text_secondary));
            addView(meta);
        }

        void bind(@NonNull PendantMediaItem item, @NonNull OnMediaClickListener listener) {
            name.setText(item.fileName());
            String size = formatSize(item.sizeBytes());
            String duration = item.isImage() ? "" : pcmDurationText(item.fileName(), item.sizeBytes());
            meta.setText(context.getString(R.string.record_av_debug_media_meta, size));

            if (item.isImage()) {
                // 图片有画面内容，底部渐变让缩略图与下方文字过渡自然。
                scrim.setVisibility(View.VISIBLE);
                durationBadge.setVisibility(View.GONE);
                Bitmap bmp = decodeThumb(item.absolutePath());
                if (bmp != null) {
                    image.setImageBitmap(bmp);
                    image.setVisibility(View.VISIBLE);
                    icon.setVisibility(View.GONE);
                } else {
                    image.setImageDrawable(null);
                    image.setVisibility(View.GONE);
                    icon.setVisibility(View.VISIBLE);
                    icon.setText(R.string.record_av_debug_media_image);
                }
            } else {
                // 音频格子底色本身是深色，叠加黑渐变会发闷；时长用浅色胶囊点缀。
                scrim.setVisibility(View.GONE);
                image.setImageDrawable(null);
                image.setVisibility(View.GONE);
                icon.setVisibility(View.VISIBLE);
                icon.setText("♪ " + extensionOf(item.fileName()).toUpperCase(Locale.US));
                if (duration.isEmpty()) {
                    durationBadge.setVisibility(View.GONE);
                } else {
                    durationBadge.setBackgroundResource(R.drawable.bg_av_duration_pill);
                    durationBadge.setTextColor(ContextCompat.getColor(context,
                            R.color.record_text_primary));
                    durationBadge.setPadding(dp(6), dp(1), dp(6), dp(1));
                    durationBadge.setText(duration);
                    durationBadge.setVisibility(View.VISIBLE);
                }
            }
            setOnClickListener(v -> listener.onMediaClick(item));
        }
    }

    @Nullable
    private Bitmap decodeThumb(@NonNull String path) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int w = Math.max(1, bounds.outWidth);
            int h = Math.max(1, bounds.outHeight);
            int target = dp(100);
            int sample = 1;
            while ((w / sample) > target * 2 && (h / sample) > target * 2) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, options);
        } catch (Throwable t) {
            return null;
        }
    }

    @NonNull
    private static String extensionOf(@NonNull String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 && dot + 1 < fileName.length() ? fileName.substring(dot + 1) : "AUDIO";
    }

    @NonNull
    private String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    /** PCM 每秒字节数：16 kHz × 2 声道 × 16-bit。 */
    private static final long PCM_BYTES_PER_SECOND = 16_000L * 2L * 2L;

    /**
     * PCM 录音时长文本（mm:ss / h:mm:ss）；非 .pcm 返回空串表示不显示。
     */
    @NonNull
    private static String pcmDurationText(@NonNull String fileName, long sizeBytes) {
        if (!fileName.toLowerCase(Locale.US).endsWith(".pcm") || sizeBytes <= 0L) {
            return "";
        }
        return formatDuration(sizeBytes * 1000L / PCM_BYTES_PER_SECOND);
    }

    @NonNull
    private static String formatDuration(long millis) {
        long totalSec = Math.max(0L, millis) / 1000L;
        long hours = totalSec / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
