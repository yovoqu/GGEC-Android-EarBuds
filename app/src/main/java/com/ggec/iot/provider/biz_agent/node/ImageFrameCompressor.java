package com.ggec.iot.provider.biz_agent.node;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.diagnostics.AppLog;

import java.io.ByteArrayOutputStream;

/**
 * 实时多模态上行图片边缘压缩器（运行于外设采集工作线程，绝不阻塞主线程）。
 * 将挂件原始大图（~120–166 KB）缩放并重编码为适合海外 Realtime 链路的长边 640px JPEG，
 * 采用 {@link Bitmap.Config#RGB_565} 减半解码峰值内存，显著降低首字节提交延迟与 Base64 序列化体积。
 */
final class ImageFrameCompressor {

    private static final String TAG = "ImageFrameCompressor";
    private static final int MAX_LONG_EDGE_PX = 640;
    private static final int JPEG_QUALITY = 72;
    private static final int PASSTHROUGH_MAX_BYTES = 32 * 1024;

    private ImageFrameCompressor() {
    }

    @NonNull
    static byte[] compressForRealtime(@NonNull byte[] rawBytes, @NonNull String mimeType) {
        if (rawBytes.length <= PASSTHROUGH_MAX_BYTES || !mimeType.startsWith("image/")) {
            return rawBytes;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
        int srcW = bounds.outWidth;
        int srcH = bounds.outHeight;
        if (srcW <= 0 || srcH <= 0) {
            AppLog.w(TAG, "Invalid image bounds for mime=" + mimeType + " bytes=" + rawBytes.length);
            return rawBytes;
        }

        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = computeInSampleSize(srcW, srcH, MAX_LONG_EDGE_PX);
        decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = null;
        Bitmap scaled = null;
        try {
            decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decodeOpts);
            if (decoded == null) {
                AppLog.w(TAG, "BitmapFactory.decodeByteArray returned null bytes=" + rawBytes.length);
                return rawBytes;
            }
            int w = decoded.getWidth();
            int h = decoded.getHeight();
            int longEdge = Math.max(w, h);
            Bitmap target = decoded;
            if (longEdge > MAX_LONG_EDGE_PX) {
                float scale = (float) MAX_LONG_EDGE_PX / longEdge;
                int dstW = Math.max(1, Math.round(w * scale));
                int dstH = Math.max(1, Math.round(h * scale));
                scaled = Bitmap.createScaledBitmap(decoded, dstW, dstH, true);
                if (scaled != null) {
                    target = scaled;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(rawBytes.length, 32 * 1024));
            if (!target.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                AppLog.w(TAG, "Bitmap.compress(JPEG) returned false");
                return rawBytes;
            }
            byte[] compressed = out.toByteArray();
            return (compressed.length > 0 && compressed.length < rawBytes.length) ? compressed : rawBytes;
        } catch (RuntimeException | OutOfMemoryError ex) {
            AppLog.w(TAG, "compressForRealtime failed, falling back to raw bytes=" + rawBytes.length, ex);
            return rawBytes;
        } finally {
            if (scaled != null && scaled != decoded) {
                scaled.recycle();
            }
            if (decoded != null) {
                decoded.recycle();
            }
        }
    }

    private static int computeInSampleSize(int width, int height, int maxLongEdge) {
        int sampleSize = 1;
        int longEdge = Math.max(width, height);
        while (longEdge / (sampleSize * 2) >= maxLongEdge) {
            sampleSize *= 2;
        }
        return sampleSize;
    }
}
