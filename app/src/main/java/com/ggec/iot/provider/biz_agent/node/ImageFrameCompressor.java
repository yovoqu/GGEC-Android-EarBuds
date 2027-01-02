package com.ggec.iot.provider.biz_agent.node;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.diagnostics.AppLog;

import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.Objects;

/**
 * 实时多模态上行图片边缘压缩与轻量视觉特征提取器（运行于外设采集工作线程，绝不阻塞主线程）。
 * <ul>
 *   <li>单次 {@link Bitmap.Config#RGB_565} 降采样解码同时完成：</li>
 *   <li>1) {@code 9x8} 灰度网格 64-bit 差异感知哈希（{@code dHash64}，16 位小写十六进制，抗 JPEG 编码噪声）；</li>
 *   <li>2) {@code 9x8} 网格亮度均值（{@code lumaMean}，0..255）与标准差（{@code lumaStd}，0..128），用于准确识别遮挡/黑屏；</li>
 *   <li>3) 大于 {@value #PASSTHROUGH_MAX_BYTES} 字节的大图缩放至长边 {@value #MAX_LONG_EDGE_PX}px 并重编码为 JPEG，
 *       小图直通不重编码但同样提取轻量视觉特征。</li>
 * </ul>
 */
final class ImageFrameCompressor {

    private static final String TAG = "ImageFrameCompressor";
    private static final int MAX_LONG_EDGE_PX = 640;
    private static final int FEATURE_DECODE_MAX_EDGE_PX = 64;
    private static final int JPEG_QUALITY = 72;
    private static final int PASSTHROUGH_MAX_BYTES = 32 * 1024;
    static final int DHASH_GRID_WIDTH = 9;
    static final int DHASH_GRID_HEIGHT = 8;

    record ProcessedImage(
            @NonNull byte[] jpegBytes,
            @Nullable String dHash64Hex,
            @Nullable Float lumaMean,
            @Nullable Float lumaStd,
            int width,
            int height) {

        ProcessedImage {
            Objects.requireNonNull(jpegBytes, "jpegBytes");
            width = Math.max(0, width);
            height = Math.max(0, height);
        }
    }

    record VisualFeatures(
            @NonNull String dHash64Hex,
            float lumaMean,
            float lumaStd) {
    }

    private ImageFrameCompressor() {
    }

    @NonNull
    static byte[] compressForRealtime(@NonNull byte[] rawBytes, @NonNull String mimeType) {
        return processForPerception(rawBytes, mimeType).jpegBytes();
    }

    @NonNull
    static ProcessedImage processForPerception(@NonNull byte[] rawBytes, @NonNull String mimeType) {
        Objects.requireNonNull(rawBytes, "rawBytes");
        Objects.requireNonNull(mimeType, "mimeType");
        if (rawBytes.length == 0 || !mimeType.startsWith("image/")) {
            return new ProcessedImage(rawBytes, null, null, null, 0, 0);
        }
        int srcW = 0;
        int srcH = 0;
        Bitmap decoded = null;
        Bitmap tiny = null;
        Bitmap scaled = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
            srcW = bounds.outWidth;
            srcH = bounds.outHeight;
            if (srcW <= 0 || srcH <= 0) {
                AppLog.w(TAG, "Invalid image bounds for mime=" + mimeType + " bytes=" + rawBytes.length);
                return new ProcessedImage(rawBytes, null, null, null, 0, 0);
            }

            boolean needsReencode = rawBytes.length > PASSTHROUGH_MAX_BYTES;
            int decodeTargetEdge = needsReencode ? MAX_LONG_EDGE_PX : FEATURE_DECODE_MAX_EDGE_PX;
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = computeInSampleSize(srcW, srcH, decodeTargetEdge);
            decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;

            decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decodeOpts);
            if (decoded == null) {
                AppLog.w(TAG, "BitmapFactory.decodeByteArray returned null bytes=" + rawBytes.length);
                return new ProcessedImage(rawBytes, null, null, null, srcW, srcH);
            }

            VisualFeatures features = null;
            tiny = Bitmap.createScaledBitmap(decoded, DHASH_GRID_WIDTH, DHASH_GRID_HEIGHT, true);
            if (tiny != null) {
                int[] pixels = new int[DHASH_GRID_WIDTH * DHASH_GRID_HEIGHT];
                tiny.getPixels(pixels, 0, DHASH_GRID_WIDTH, 0, 0, DHASH_GRID_WIDTH, DHASH_GRID_HEIGHT);
                features = computeVisualFeaturesFromPixels(pixels);
            }

            String dHashHex = features != null ? features.dHash64Hex() : null;
            Float lumaMean = features != null ? features.lumaMean() : null;
            Float lumaStd = features != null ? features.lumaStd() : null;

            if (!needsReencode) {
                return new ProcessedImage(rawBytes, dHashHex, lumaMean, lumaStd, srcW, srcH);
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
                return new ProcessedImage(rawBytes, dHashHex, lumaMean, lumaStd, srcW, srcH);
            }
            byte[] compressed = out.toByteArray();
            if (compressed.length > 0 && compressed.length < rawBytes.length) {
                return new ProcessedImage(
                        compressed, dHashHex, lumaMean, lumaStd, target.getWidth(), target.getHeight());
            }
            return new ProcessedImage(rawBytes, dHashHex, lumaMean, lumaStd, srcW, srcH);
        } catch (RuntimeException | OutOfMemoryError ex) {
            AppLog.w(TAG, "processForPerception failed, falling back to raw bytes=" + rawBytes.length, ex);
            return new ProcessedImage(rawBytes, null, null, null, srcW, srcH);
        } finally {
            if (tiny != null && tiny != decoded && tiny != scaled) {
                tiny.recycle();
            }
            if (scaled != null && scaled != decoded) {
                scaled.recycle();
            }
            if (decoded != null) {
                decoded.recycle();
            }
        }
    }

    /**
     * 从 {@code 9x8} ARGB 像素网格计算 64-bit dHash 与亮度均值/标准差（纯 Java 运算，便于 JVM 单测）。
     */
    @NonNull
    static VisualFeatures computeVisualFeaturesFromPixels(@NonNull int[] argbPixels9x8) {
        int expectedLen = DHASH_GRID_WIDTH * DHASH_GRID_HEIGHT;
        if (argbPixels9x8.length != expectedLen) {
            throw new IllegalArgumentException(
                    "Expected " + expectedLen + " pixels (9x8), got " + argbPixels9x8.length);
        }
        float[] luma = new float[expectedLen];
        double sum = 0.0;
        for (int i = 0; i < expectedLen; i++) {
            int pixel = argbPixels9x8[i];
            int r = (pixel >>> 16) & 0xFF;
            int g = (pixel >>> 8) & 0xFF;
            int b = pixel & 0xFF;
            float y = 0.299f * r + 0.587f * g + 0.114f * b;
            luma[i] = y;
            sum += y;
        }
        double mean = sum / expectedLen;
        double sqDiffSum = 0.0;
        for (int i = 0; i < expectedLen; i++) {
            double diff = luma[i] - mean;
            sqDiffSum += diff * diff;
        }
        double std = Math.sqrt(sqDiffSum / expectedLen);

        long hash = 0L;
        int bitIndex = 0;
        for (int row = 0; row < DHASH_GRID_HEIGHT; row++) {
            int rowOffset = row * DHASH_GRID_WIDTH;
            for (int col = 0; col < DHASH_GRID_WIDTH - 1; col++) {
                if (luma[rowOffset + col] > luma[rowOffset + col + 1]) {
                    hash |= (1L << (63 - bitIndex));
                }
                bitIndex++;
            }
        }
        String dHashHex = String.format(Locale.US, "%016x", hash);
        return new VisualFeatures(dHashHex, (float) mean, (float) std);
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
