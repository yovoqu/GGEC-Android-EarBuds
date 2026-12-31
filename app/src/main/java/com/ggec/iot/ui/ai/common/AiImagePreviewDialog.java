package com.ggec.iot.ui.ai.common;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 拍摄照片 / 图片消息全屏预览框：
 * <ul>
 *   <li>深空半透明暗幕 + 丝滑缩放淡入/淡出动效，通话过程中随时展开查看不中断会话；</li>
 *   <li>复用 {@link AiMessageImageLoader#bindHighRes} 缩略图即时占位 + 后台高清 ARGB_8888 解码；</li>
 *   <li>支持双指捏合缩放（1x~4x）、双击放大/复原、放大后拖拽平移与点击空白/关闭键退出。</li>
 * </ul>
 */
public final class AiImagePreviewDialog {

    private static final int HIGH_RES_MAX_EDGE_PX = 2048;
    private static final float CLOSE_BTN_SIZE_DP = 40f;
    private static final float CLOSE_ICON_SIZE_DP = 18f;

    private AiImagePreviewDialog() {
    }

    public static void show(
            @NonNull Context context,
            @NonNull String itemId,
            @NonNull byte[] imageBytes) {
        if (imageBytes.length == 0) {
            return;
        }
        float density = context.getResources().getDisplayMetrics().density;
        Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(0xE6080B12);
        root.setAlpha(0f);

        final boolean[] dismissing = {false};
        Runnable dismissAnimated = () -> {
            if (dismissing[0] || !dialog.isShowing()) {
                return;
            }
            dismissing[0] = true;
            root.animate().cancel();
            root.animate()
                    .alpha(0f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE)
                    .withEndAction(() -> {
                        if (dialog.isShowing()) {
                            dialog.dismiss();
                        }
                    })
                    .start();
        };

        ZoomableImageView imageView = new ZoomableImageView(context, dismissAnimated);
        imageView.setScaleX(0.92f);
        imageView.setScaleY(0.92f);
        root.addView(imageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部右侧悬浮磨砂关闭按钮
        int closeSizePx = Math.round(CLOSE_BTN_SIZE_DP * density);
        int closeIconPx = Math.round(CLOSE_ICON_SIZE_DP * density);
        FrameLayout closeButton = new FrameLayout(context);
        closeButton.setClickable(true);
        closeButton.setFocusable(true);
        closeButton.setContentDescription(context.getString(R.string.ai_call_image_preview_close));
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(ColorUtils.setAlphaComponent(0xFF1A2233, 0xCC));
        closeBg.setStroke(Math.max(1, Math.round(density)), ColorUtils.setAlphaComponent(Color.WHITE, 0x2E));
        closeButton.setBackground(closeBg);

        ImageView closeIcon = new ImageView(context);
        closeIcon.setImageResource(R.drawable.ic_ai_close);
        closeIcon.setColorFilter(Color.WHITE);
        closeButton.addView(closeIcon, new FrameLayout.LayoutParams(
                closeIconPx, closeIconPx, Gravity.CENTER));
        AppMotion.attachPressFeedback(closeButton, AppTokens.PRESS_SCALE_BUTTON);
        closeButton.setOnClickListener(v -> dismissAnimated.run());

        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(closeSizePx, closeSizePx);
        closeLp.gravity = Gravity.TOP | Gravity.END;
        int marginPx = Math.round(16f * density);
        closeLp.topMargin = marginPx;
        closeLp.rightMargin = marginPx;
        root.addView(closeButton, closeLp);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets topInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) closeButton.getLayoutParams();
            if (lp != null) {
                lp.topMargin = topInsets.top + marginPx;
                closeButton.setLayoutParams(lp);
            }
            return insets;
        });

        dialog.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.setWindowAnimations(0);
            WindowCompat.setDecorFitsSystemWindows(window, false);
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(window, window.getDecorView());
            if (controller != null) {
                controller.setAppearanceLightStatusBars(false);
                controller.setAppearanceLightNavigationBars(false);
            }
        }

        AiMessageImageLoader.bindHighRes(imageView, itemId, imageBytes, HIGH_RES_MAX_EDGE_PX);
        dialog.show();

        root.animate()
                .alpha(1f)
                .setDuration(AppTokens.DURATION_NORMAL)
                .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                .start();
        imageView.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(AppTokens.DURATION_NORMAL)
                .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                .start();
    }

    /**
     * 轻量级矩阵缩放视图：支持双指缩放、双击放大/复位、拖拽浏览与单击关闭。
     */
    private static final class ZoomableImageView extends androidx.appcompat.widget.AppCompatImageView {

        private static final float MIN_ZOOM = 1f;
        private static final float MAX_ZOOM = 4f;
        private static final float DOUBLE_TAP_ZOOM = 2.4f;

        private final Matrix drawMatrix = new Matrix();
        private final float[] matrixValues = new float[9];
        private final PointF lastTouch = new PointF();
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;

        private float baseScale = 1f;
        private float currentZoom = 1f;
        private boolean dragging;
        private boolean matrixInitialized;

        ZoomableImageView(@NonNull Context context, @NonNull Runnable onSingleTap) {
            super(context);
            setScaleType(ScaleType.MATRIX);

            scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(@NonNull ScaleGestureDetector detector) {
                    float factor = detector.getScaleFactor();
                    float targetZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, currentZoom * factor));
                    float applied = targetZoom / currentZoom;
                    currentZoom = targetZoom;
                    drawMatrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
                    clampTranslation();
                    setImageMatrix(drawMatrix);
                    return true;
                }
            });

            gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                    onSingleTap.run();
                    return true;
                }

                @Override
                public boolean onDoubleTap(@NonNull MotionEvent e) {
                    if (currentZoom > 1.2f) {
                        fitCenter();
                    } else {
                        float applied = DOUBLE_TAP_ZOOM / currentZoom;
                        currentZoom = DOUBLE_TAP_ZOOM;
                        drawMatrix.postScale(applied, applied, e.getX(), e.getY());
                        clampTranslation();
                        setImageMatrix(drawMatrix);
                    }
                    return true;
                }
            });
        }

        @Override
        public void setImageDrawable(Drawable drawable) {
            super.setImageDrawable(drawable);
            matrixInitialized = false;
            fitCenter();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (!matrixInitialized || currentZoom <= 1.01f) {
                fitCenter();
            } else {
                clampTranslation();
                setImageMatrix(drawMatrix);
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(@NonNull MotionEvent event) {
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    lastTouch.set(event.getX(), event.getY());
                    dragging = true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (dragging && !scaleDetector.isInProgress() && currentZoom > 1.01f) {
                        float dx = event.getX() - lastTouch.x;
                        float dy = event.getY() - lastTouch.y;
                        drawMatrix.postTranslate(dx, dy);
                        clampTranslation();
                        setImageMatrix(drawMatrix);
                        lastTouch.set(event.getX(), event.getY());
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false;
                default -> {
                }
            }
            return true;
        }

        private void fitCenter() {
            Drawable d = getDrawable();
            int vw = getWidth();
            int vh = getHeight();
            if (d == null || vw <= 0 || vh <= 0) {
                return;
            }
            int dw = d.getIntrinsicWidth();
            int dh = d.getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) {
                return;
            }
            baseScale = Math.min((float) vw / dw, (float) vh / dh);
            currentZoom = 1f;
            float dx = (vw - dw * baseScale) * 0.5f;
            float dy = (vh - dh * baseScale) * 0.5f;
            drawMatrix.reset();
            drawMatrix.postScale(baseScale, baseScale);
            drawMatrix.postTranslate(dx, dy);
            setImageMatrix(drawMatrix);
            matrixInitialized = true;
        }

        private void clampTranslation() {
            Drawable d = getDrawable();
            int vw = getWidth();
            int vh = getHeight();
            if (d == null || vw <= 0 || vh <= 0) {
                return;
            }
            drawMatrix.getValues(matrixValues);
            float scaleX = matrixValues[Matrix.MSCALE_X];
            float transX = matrixValues[Matrix.MTRANS_X];
            float transY = matrixValues[Matrix.MTRANS_Y];
            float contentW = d.getIntrinsicWidth() * scaleX;
            float contentH = d.getIntrinsicHeight() * scaleX;

            float fixX = 0f;
            if (contentW <= vw) {
                fixX = (vw - contentW) * 0.5f - transX;
            } else if (transX > 0f) {
                fixX = -transX;
            } else if (transX + contentW < vw) {
                fixX = vw - (transX + contentW);
            }

            float fixY = 0f;
            if (contentH <= vh) {
                fixY = (vh - contentH) * 0.5f - transY;
            } else if (transY > 0f) {
                fixY = -transY;
            } else if (transY + contentH < vh) {
                fixY = vh - (transY + contentH);
            }

            if (fixX != 0f || fixY != 0f) {
                drawMatrix.postTranslate(fixX, fixY);
            }
        }
    }
}
