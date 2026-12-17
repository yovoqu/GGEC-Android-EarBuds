package com.ggec.iot.ui.ai.history;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;

/** 历史面板的互斥四态：加载、内容、空、失败。 */
final class AiHistoryStateView {

    interface Listener {
        void onRetry();
        void onStartNew();
        void onOpen(@NonNull AiHistoryItemUi item);
        void onRename(@NonNull AiHistoryItemUi item);
        void onDelete(@NonNull AiHistoryItemUi item);
    }

    private final AppCompatActivity activity;
    private final AiTheme theme;
    private final FrameLayout view;
    private final NestedScrollView scroll;
    private final AiHistoryListContent list;
    private final TextView loading;
    private final AppAmbientEmptyView empty;
    private final AppAmbientEmptyView failed;
    @Nullable
    private ScrollEdgeController.EdgeFractionListener edgeListener;

    AiHistoryStateView(@NonNull AppCompatActivity activity, @NonNull AiTheme theme,
                       @NonNull YoComponents components, @NonNull Listener listener) {
        this.activity = activity;
        this.theme = theme;
        view = new FrameLayout(activity);

        scroll = new NestedScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setPadding(0, 0, 0, theme.dp(AiTheme.SPACE_S));
        list = new AiHistoryListContent(activity, theme,
                new AiHistoryListContent.Listener() {
                    @Override
                    public void onOpen(@NonNull AiHistoryItemUi item) {
                        listener.onOpen(item);
                    }

                    @Override
                    public void onRename(@NonNull AiHistoryItemUi item) {
                        listener.onRename(item);
                    }

                    @Override
                    public void onDelete(@NonNull AiHistoryItemUi item) {
                        listener.onDelete(item);
                    }
                });
        scroll.addView(list.view(), new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        view.addView(scroll, matchParent());
        scroll.setVisibility(View.GONE);

        loading = theme.text(AiTheme.TEXT_SUBHEAD, theme.text3);
        loading.setText(R.string.ai_history_loading);
        loading.setGravity(Gravity.CENTER);
        view.addView(loading, centeredWrap());
        loading.setVisibility(View.GONE);

        empty = ambientState(R.drawable.ic_ai_chat, theme.brand, theme.aiGlowMid,
                R.string.ai_history_empty_title, R.string.ai_history_empty_action,
                ignored -> listener.onStartNew());
        view.addView(empty, centeredMatchWidth());
        empty.setVisibility(View.GONE);

        failed = ambientState(R.drawable.ic_ai_warning, theme.alert, theme.alert,
                R.string.ai_history_load_failed_title, R.string.ai_history_load_failed_action,
                ignored -> listener.onRetry());
        view.addView(failed, centeredMatchWidth());
        failed.setVisibility(View.GONE);
    }

    @NonNull
    View view() {
        return view;
    }

    void setScrollEdgeListener(@NonNull ScrollEdgeController.EdgeFractionListener listener) {
        this.edgeListener = listener;
        ScrollEdgeController.attach(scroll, listener);
    }

    void bind(@NonNull AiHistoryUiState state) {
        boolean animate = view.isAttachedToWindow() && view.isLaidOut();
        AppMotion.setVisibilityFade(loading, state.loading(), animate);
        AppMotion.setVisibilityFade(scroll, state.content(), animate);
        if (!state.content() && edgeListener != null) {
            edgeListener.onScrollEdgeFraction(0f);
        }
        AppMotion.setVisibilityFade(empty, state.empty(), animate);
        if (state.empty()) {
            empty.playEntranceOnce();
        }
        boolean showFailed = state.failed() && !state.content();
        AppMotion.setVisibilityFade(failed, showFailed, animate);
        if (showFailed) {
            failed.playEntranceOnce();
        }
        if (state.content()) {
            list.render(state.items());
        }
    }

    void release() {
        list.release();
    }

    @NonNull
    private AppAmbientEmptyView ambientState(@DrawableRes int iconRes, @ColorInt int tint,
                                             @ColorInt int glow, @StringRes int titleRes,
                                             @StringRes int actionRes,
                                             @NonNull View.OnClickListener onClick) {
        AppAmbientEmptyView state = new AppAmbientEmptyView(activity, theme.base);
        int padH = theme.dp(AiTheme.PAGE_INSET);
        state.setPadding(padH, 0, padH, 0);
        state.setEmblem(iconRes, tint, glow);
        state.setTitle(titleRes);
        state.setAction(actionRes, onClick);
        state.setFootnote(0);
        return state;
    }

    @NonNull
    private static FrameLayout.LayoutParams centeredWrap() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
    }

    @NonNull
    private static FrameLayout.LayoutParams centeredMatchWidth() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
    }

    @NonNull
    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }
}
