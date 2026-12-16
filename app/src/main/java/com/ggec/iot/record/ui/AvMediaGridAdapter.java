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
        final TextView name;
        final TextView meta;

        MediaCell(@NonNull Context ctx) {
            super(ctx);
            setOrientation(VERTICAL);
            setPadding(dp(4), dp(4), dp(4), dp(6));
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.record_overlay));
            setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
            meta.setText(context.getString(R.string.record_av_debug_media_meta,
                    formatSize(item.sizeBytes())));

            if (item.isImage()) {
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
                image.setImageDrawable(null);
                image.setVisibility(View.GONE);
                icon.setVisibility(View.VISIBLE);
                icon.setText("♪ " + extensionOf(item.fileName()).toUpperCase(Locale.US));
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

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
