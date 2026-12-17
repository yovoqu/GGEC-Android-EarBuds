package com.ggec.iot.ui.design.motion;

import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.ui.design.AppTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 滚动联动页头边缘连续控制器。
 *
 * <p>根据页面实际滚动距离在 {@code 0 .. 18dp} 间连续驱动页头底部分隔发丝线的透明度与页头投影高度，
 * 替代生硬的二值显隐跳变。</p>
 */
public final class ScrollEdgeController {

    public interface EdgeFractionListener {
        void onScrollEdgeFraction(float fraction);
    }

    private ScrollEdgeController() {
    }

    @NonNull
    public static View createHairline(@NonNull AppTheme theme) {
        View line = new View(theme.context);
        line.setBackgroundColor(theme.divider);
        line.setAlpha(0f);
        line.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.5f))));
        return line;
    }

    public static void attach(@NonNull NestedScrollView scroll,
                              @NonNull View header,
                              @Nullable View hairline,
                              float maxElevationDp) {
        float thresholdPx = thresholdPx(header);
        float maxElevationPx = elevationPx(header, maxElevationDp);
        applyFraction(AppMotionSpecs.scrollEdgeFraction(scroll.getScrollY(), thresholdPx),
                header, hairline, maxElevationPx);
        scroll.setOnScrollChangeListener(
                (NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                        applyFraction(AppMotionSpecs.scrollEdgeFraction(scrollY, thresholdPx),
                                header, hairline, maxElevationPx));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                applyFraction(AppMotionSpecs.scrollEdgeFraction(v.getScrollY(), thresholdPx),
                        header, hairline, maxElevationPx));
    }

    public static void attach(@NonNull ScrollView scroll,
                              @NonNull View header,
                              @Nullable View hairline,
                              float maxElevationDp) {
        float thresholdPx = thresholdPx(header);
        float maxElevationPx = elevationPx(header, maxElevationDp);
        applyFraction(AppMotionSpecs.scrollEdgeFraction(scroll.getScrollY(), thresholdPx),
                header, hairline, maxElevationPx);
        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                applyFraction(AppMotionSpecs.scrollEdgeFraction(scrollY, thresholdPx),
                        header, hairline, maxElevationPx));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                applyFraction(AppMotionSpecs.scrollEdgeFraction(v.getScrollY(), thresholdPx),
                        header, hairline, maxElevationPx));
    }

    public static void attach(@NonNull RecyclerView recycler,
                              @NonNull View header,
                              @Nullable View hairline,
                              float maxElevationDp) {
        float thresholdPx = thresholdPx(header);
        float maxElevationPx = elevationPx(header, maxElevationDp);
        applyFraction(AppMotionSpecs.scrollEdgeFraction(recycler.computeVerticalScrollOffset(), thresholdPx),
                header, hairline, maxElevationPx);
        recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                int offset = rv.computeVerticalScrollOffset();
                applyFraction(AppMotionSpecs.scrollEdgeFraction(offset, thresholdPx),
                        header, hairline, maxElevationPx);
            }
        });
        recycler.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                applyFraction(AppMotionSpecs.scrollEdgeFraction(recycler.computeVerticalScrollOffset(), thresholdPx),
                        header, hairline, maxElevationPx));
    }

    public static void attach(@NonNull RecyclerView recycler,
                              @NonNull EdgeFractionListener listener) {
        float thresholdPx = thresholdPx(recycler);
        listener.onScrollEdgeFraction(
                AppMotionSpecs.scrollEdgeFraction(recycler.computeVerticalScrollOffset(), thresholdPx));
        recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                int offset = rv.computeVerticalScrollOffset();
                listener.onScrollEdgeFraction(AppMotionSpecs.scrollEdgeFraction(offset, thresholdPx));
            }
        });
        recycler.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                listener.onScrollEdgeFraction(
                        AppMotionSpecs.scrollEdgeFraction(recycler.computeVerticalScrollOffset(), thresholdPx)));
    }

    public static void attach(@NonNull NestedScrollView scroll,
                              @NonNull EdgeFractionListener listener) {
        float thresholdPx = thresholdPx(scroll);
        listener.onScrollEdgeFraction(
                AppMotionSpecs.scrollEdgeFraction(scroll.getScrollY(), thresholdPx));
        scroll.setOnScrollChangeListener(
                (NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                        listener.onScrollEdgeFraction(AppMotionSpecs.scrollEdgeFraction(scrollY, thresholdPx)));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                listener.onScrollEdgeFraction(
                        AppMotionSpecs.scrollEdgeFraction(v.getScrollY(), thresholdPx)));
    }

    private static void applyFraction(float fraction,
                                      @NonNull View header,
                                      @Nullable View hairline,
                                      float maxElevationPx) {
        if (hairline != null && hairline.getAlpha() != fraction) {
            hairline.setAlpha(fraction);
        }
        float targetElevation = fraction * maxElevationPx;
        if (header.getElevation() != targetElevation) {
            header.setElevation(targetElevation);
        }
    }

    private static float thresholdPx(@NonNull View view) {
        return AppTokens.SCROLL_EDGE_THRESHOLD_DP * view.getResources().getDisplayMetrics().density;
    }

    private static float elevationPx(@NonNull View view, float dp) {
        return Math.max(0f, dp) * view.getResources().getDisplayMetrics().density;
    }
}
