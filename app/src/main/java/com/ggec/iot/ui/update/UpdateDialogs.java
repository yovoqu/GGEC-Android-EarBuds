package com.ggec.iot.ui.update;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.update.port.UpdateUiPort;
import com.ggec.iot.ui.design.AppTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.feedback.YoLoadingProgress;
import com.yohu.youi.api.theme.YoFonts;

import java.util.ArrayList;
import java.util.List;

/**
 * 更新弹层的视图实现：弹窗壳与内容布局都在这里，控件用 YoUI（{@link YoDialog}），不用框架对话框。
 *
 * <p>只做「怎么摆」：文案取自 {@code strings_update.xml}，选项、段数、进度值都由调用方给出。</p>
 */
public final class UpdateDialogs {

    /** 下载方式选择回调。 */
    public interface DownloadModeSelection {
        void onMode(@NonNull UpdateUiPort.DownloadChoice choice);
    }

    /** 本地安装包选择回调（下标对应传入顺序）。 */
    public interface LocalApkSelection {
        void onPick(int index);
    }

    private static final float DIALOG_DP_MESSAGE = 15f;

    private UpdateDialogs() {
    }

    /**
     * 更新弹窗：说明 + 下载方式单选 + 「立即更新 / 稍后」。强制更新时不给「稍后」。
     */
    @NonNull
    public static YoDialog showUpdatePrompt(@NonNull Context context,
                                            @NonNull UpdateUiPort.Prompt prompt,
                                            @NonNull DownloadModeSelection selection,
                                            @NonNull Runnable onLater) {
        String description = prompt.description().isEmpty()
                ? context.getString(R.string.update_no_description)
                : prompt.description();
        ModeRows rows = new ModeRows(context);
        YoDialog.Builder builder = YoDialog.create(context)
                .setTitle(context.getString(R.string.update_title_new_version, prompt.version()))
                .setContentView(rows.body(description));
        // 操作区按添加顺序从左到右排：先加「稍后」，再加「立即更新」，得到「稍后 | 立即更新」。
        if (!prompt.forceUpdate()) {
            builder.setNegativeButton(context.getString(R.string.update_action_later), onLater);
        }
        builder.setPositiveButton(context.getString(R.string.update_action_download),
                () -> selection.onMode(rows.selectedMode()));
        YoDialog dialog = builder.build();
        dialog.show();
        return dialog;
    }

    /** 安装确认：只有一句话与两个按钮。 */
    @NonNull
    public static YoDialog showInstallConfirm(@NonNull Context context,
                                              @NonNull String apkFileName,
                                              @NonNull Runnable onInstall) {
        YoDialog dialog = YoDialog.create(context)
                .setTitle(context.getString(R.string.update_install_title))
                .setMessage(context.getString(R.string.update_install_message, apkFileName))
                .setPositiveButton(context.getString(R.string.update_install_positive), onInstall)
                .setNegativeButton(context.getString(R.string.update_install_negative), () -> { })
                .build();
        dialog.show();
        return dialog;
    }

    /** 本地安装包选择：给多份包时让用户选一份；只有一份也走同一套界面，避免分支。 */
    @NonNull
    public static YoDialog showLocalApkPicker(@NonNull Context context,
                                              @NonNull List<String> fileNames,
                                              @NonNull LocalApkSelection selection) {
        FileRows rows = new FileRows(context, fileNames);
        YoDialog dialog = YoDialog.create(context)
                .setTitle(context.getString(R.string.update_local_picker_title))
                .setContentView(rows.body())
                .setPositiveButton(context.getString(R.string.update_local_picker_positive),
                        () -> selection.onPick(rows.selectedIndex()))
                .setNegativeButton(context.getString(R.string.update_local_picker_negative), () -> { })
                .build();
        dialog.show();
        return dialog;
    }

    /** 下载进度：百分比与进度条都归它管，状态变化只改这里。 */
    @NonNull
    public static ProgressHandle showProgress(@NonNull Context context) {
        ProgressHandle handle = new ProgressHandle(context);
        handle.show();
        return handle;
    }

    /**
     * 检查更新的 Loading：直接把 YoUI 的 {@link YoLoadingProgress} 叠到宿主内容根中央，
     * 不走 Loading 弹窗（{@code YoDialog}）。外层套一层轻遮罩拦截触摸，检查结束由调用方移除。
     */
    @NonNull
    public static LoadingHandle showLoading(@NonNull Context context) {
        LoadingHandle handle = new LoadingHandle(context);
        handle.show();
        return handle;
    }

    private static int dp(@NonNull Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static LinearLayout column(@NonNull Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static TextView messageText(@NonNull AppTheme theme, @NonNull String text) {
        TextView view = theme.text(AppTokens.TEXT_CALLOUT, theme.text2);
        view.setText(text);
        view.setLineSpacing(theme.dp(4), 1f);
        return view;
    }

    private static View sectionDivider(@NonNull AppTheme theme) {
        View divider = new View(theme.context);
        divider.setBackgroundColor(theme.divider);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.8f)));
        params.topMargin = theme.dp(AppTokens.SPACE_16);
        params.bottomMargin = theme.dp(AppTokens.SPACE_14);
        divider.setLayoutParams(params);
        return divider;
    }

    /** 单选卡片行：标题 + 可选副标题 + 右侧单选指示器，选中态以品牌轻底与描边高亮。 */
    private static final class OptionRow {

        private final AppTheme theme;
        private final LinearLayout root;
        private final TextView titleView;
        private final FrameLayout radioOuter;
        private final View radioInner;

        OptionRow(@NonNull AppTheme theme, @NonNull String label, @Nullable String subtitle,
                  boolean selected) {
            this.theme = theme;
            this.root = new LinearLayout(theme.context);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            int padH = theme.dp(AppTokens.SPACE_14);
            int padV = theme.dp(AppTokens.SPACE_12);
            root.setPadding(padH, padV, padH, padV);
            root.setMinimumHeight(theme.dp(50f));
            root.setClickable(true);
            root.setFocusable(true);
            AppMotion.attachPressFeedback(root, AppTokens.PRESS_SCALE_CARD);

            LinearLayout textColumn = column(theme.context);
            this.titleView = theme.text(AppTokens.TEXT_BODY, theme.text1);
            titleView.setText(label);
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            textColumn.addView(titleView, matchWrap());

            if (subtitle != null && !subtitle.isEmpty()) {
                TextView subView = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
                subView.setText(subtitle);
                subView.setMaxLines(1);
                subView.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subParams = matchWrap();
                subParams.topMargin = theme.dp(3f);
                textColumn.addView(subView, subParams);
            }

            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            root.addView(textColumn, textParams);

            int radioSize = theme.dp(20f);
            this.radioOuter = new FrameLayout(theme.context);
            LinearLayout.LayoutParams radioParams = new LinearLayout.LayoutParams(radioSize, radioSize);
            radioParams.leftMargin = theme.dp(AppTokens.SPACE_12);
            root.addView(radioOuter, radioParams);

            int dotSize = theme.dp(8f);
            this.radioInner = new View(theme.context);
            radioInner.setBackground(theme.circle(theme.onBrand));
            FrameLayout.LayoutParams dotParams = new FrameLayout.LayoutParams(
                    dotSize, dotSize, Gravity.CENTER);
            radioOuter.addView(radioInner, dotParams);

            setSelected(selected);
        }

        @NonNull
        View view() {
            return root;
        }

        void setOnClickListener(@NonNull View.OnClickListener listener) {
            root.setOnClickListener(listener);
        }

        void setSelected(boolean selected) {
            root.setSelected(selected);
            if (selected) {
                root.setBackground(theme.pressable(
                        theme.roundedStroke(theme.brandSoft, AppTokens.RADIUS_SM,
                                theme.brandBorder, 1.25f),
                        AppTokens.RADIUS_SM));
                titleView.setTextColor(theme.brand);
                YoFonts.applyMedium(titleView);
                radioOuter.setBackground(theme.circle(theme.brand));
                radioInner.setVisibility(View.VISIBLE);
            } else {
                root.setBackground(theme.pressable(
                        theme.roundedStroke(theme.surfaceSubtle, AppTokens.RADIUS_SM,
                                theme.stroke, 1f),
                        AppTokens.RADIUS_SM));
                titleView.setTextColor(theme.text1);
                YoFonts.applyRegular(titleView);
                radioOuter.setBackground(theme.ring(theme.strokeStrong, 1.5f));
                radioInner.setVisibility(View.GONE);
            }
        }
    }

    /** 下载方式三选一。 */
    private static final class ModeRows {

        private final Context context;
        private final AppTheme theme;
        private final List<UpdateUiPort.DownloadChoice> modes = List.of(
                UpdateUiPort.DownloadChoice.INTERNAL,
                UpdateUiPort.DownloadChoice.SYSTEM,
                UpdateUiPort.DownloadChoice.BROWSER);
        private UpdateUiPort.DownloadChoice selected =
                UpdateUiPort.DownloadChoice.INTERNAL;
        private LinearLayout rowsContainer;
        private final List<OptionRow> rowViews = new ArrayList<>(3);

        ModeRows(@NonNull Context context) {
            this.context = context;
            this.theme = AppTheme.of(context);
        }

        @NonNull
        View body(@NonNull String description) {
            LinearLayout column = column(context);
            column.setPadding(0, 0, 0, theme.dp(AppTokens.SPACE_4));

            TextView descriptionView = messageText(theme, description);
            column.addView(descriptionView, matchWrap());
            column.addView(sectionDivider(theme));

            TextView title = theme.text(AppTokens.TEXT_SUBHEAD, theme.text3, AppTheme.Weight.MEDIUM);
            title.setText(R.string.update_mode_title);
            LinearLayout.LayoutParams titleParams = matchWrap();
            titleParams.bottomMargin = theme.dp(AppTokens.SPACE_10);
            column.addView(title, titleParams);

            rowsContainer = column(context);
            buildRows();
            column.addView(rowsContainer, matchWrap());
            return column;
        }

        @NonNull
        UpdateUiPort.DownloadChoice selectedMode() {
            return selected;
        }

        private void buildRows() {
            rowViews.clear();
            int gap = theme.dp(AppTokens.SPACE_8);
            for (int index = 0; index < modes.size(); index++) {
                UpdateUiPort.DownloadChoice mode = modes.get(index);
                OptionRow row = new OptionRow(theme, labelOf(mode), subtitleOf(mode), mode == selected);
                row.setOnClickListener(v -> select(mode));
                rowViews.add(row);
                LinearLayout.LayoutParams params = matchWrap();
                if (index < modes.size() - 1) {
                    params.bottomMargin = gap;
                }
                rowsContainer.addView(row.view(), params);
            }
        }

        private void select(@NonNull UpdateUiPort.DownloadChoice mode) {
            if (selected == mode) {
                return;
            }
            selected = mode;
            for (int index = 0; index < modes.size() && index < rowViews.size(); index++) {
                rowViews.get(index).setSelected(modes.get(index) == selected);
            }
        }

        @NonNull
        private String labelOf(@NonNull UpdateUiPort.DownloadChoice mode) {
            return switch (mode) {
                case INTERNAL -> context.getString(R.string.update_mode_internal);
                case SYSTEM -> context.getString(R.string.update_mode_system);
                case BROWSER -> context.getString(R.string.update_mode_browser);
            };
        }

        @NonNull
        private String subtitleOf(@NonNull UpdateUiPort.DownloadChoice mode) {
            return switch (mode) {
                case INTERNAL -> context.getString(R.string.update_mode_internal_desc);
                case SYSTEM -> context.getString(R.string.update_mode_system_desc);
                case BROWSER -> context.getString(R.string.update_mode_browser_desc);
            };
        }
    }

    /** 本地安装包列表：文件名即选项文案。 */
    private static final class FileRows {

        private final AppTheme theme;
        private final List<String> fileNames;
        private final LinearLayout container;
        private final List<OptionRow> rowViews = new ArrayList<>();
        private int selectedIndex;

        FileRows(@NonNull Context context, @NonNull List<String> fileNames) {
            this.theme = AppTheme.of(context);
            this.fileNames = fileNames;
            this.container = column(context);
            this.container.setPadding(0, 0, 0, theme.dp(AppTokens.SPACE_4));
        }

        @NonNull
        View body() {
            if (rowViews.isEmpty()) {
                buildRows();
            }
            return container;
        }

        int selectedIndex() {
            return selectedIndex;
        }

        private void buildRows() {
            rowViews.clear();
            int gap = theme.dp(AppTokens.SPACE_8);
            for (int index = 0; index < fileNames.size(); index++) {
                int rowIndex = index;
                OptionRow row = new OptionRow(theme, fileNames.get(index), null, index == selectedIndex);
                row.setOnClickListener(v -> selectIndex(rowIndex));
                rowViews.add(row);
                LinearLayout.LayoutParams params = matchWrap();
                if (index < fileNames.size() - 1) {
                    params.bottomMargin = gap;
                }
                container.addView(row.view(), params);
            }
        }

        private void selectIndex(int nextIndex) {
            if (selectedIndex == nextIndex) {
                return;
            }
            selectedIndex = nextIndex;
            for (int index = 0; index < fileNames.size() && index < rowViews.size(); index++) {
                rowViews.get(index).setSelected(index == selectedIndex);
            }
        }
    }

    /** 检查更新的 Loading 叠加层：YoUI 的转圈直接挂在宿主内容根上，不经过弹窗。 */
    public static final class LoadingHandle {

        private final Context context;
        private final YoLoadingProgress loading;

        @Nullable
        private ViewGroup host;
        @Nullable
        private FrameLayout overlay;
        private boolean destroyed;

        LoadingHandle(@NonNull Context context) {
            this.context = context;
            this.loading = YoLoadingProgress.create(context)
                    .setStyle(YoLoadingProgress.Style.SPINNER)
                    .setSize(YoLoadingProgress.Size.NORMAL)
                    .setMessage(context.getString(R.string.update_checking_title))
                    .setAnimating(true)
                    .build();
        }

        void show() {
            if (overlay != null || destroyed) {
                return;
            }
            ViewGroup root = contentRoot();
            if (root == null) {
                return;
            }
            FrameLayout layer = new FrameLayout(context);
            // 轻遮罩拦截触摸，加载期间不让用户误触页面。
            layer.setClickable(true);
            layer.setFocusable(true);
            layer.setBackgroundColor(0x40000000);
            layer.setAlpha(0f);
            layer.addView(loading.getView(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            root.addView(layer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            layer.animate()
                    .alpha(1f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .start();
            this.host = root;
            this.overlay = layer;
        }

        public void dismiss() {
            if (destroyed) {
                return;
            }
            destroyed = true;
            ViewGroup targetHost = host;
            FrameLayout targetOverlay = overlay;
            host = null;
            overlay = null;
            if (targetHost != null && targetOverlay != null) {
                targetOverlay.animate().cancel();
                if (targetOverlay.isAttachedToWindow()) {
                    targetOverlay.animate()
                            .alpha(0f)
                            .setDuration(AppTokens.DURATION_XS)
                            .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE)
                            .withEndAction(() -> {
                                targetHost.removeView(targetOverlay);
                                loading.destroy();
                            })
                            .start();
                    return;
                }
                targetHost.removeView(targetOverlay);
            }
            loading.destroy();
        }

        @Nullable
        private ViewGroup contentRoot() {
            Context current = context;
            while (current instanceof ContextWrapper wrapper) {
                if (current instanceof Activity activity
                        && !activity.isFinishing() && !activity.isDestroyed()) {
                    return activity.findViewById(android.R.id.content);
                }
                current = wrapper.getBaseContext();
            }
            return null;
        }
    }

    /** 下载进度弹窗句柄：状态变化直接改这里，不需要重建弹窗。 */
    public static final class ProgressHandle {

        private final Context context;
        private final LinearLayout content;
        private final ProgressBar progressBar;
        private final TextView progressText;
        private YoDialog dialog;

        ProgressHandle(@NonNull Context context) {
            this.context = context;
            LinearLayout column = column(context);

            this.progressText = new TextView(context);
            this.progressText.setTextSize(DIALOG_DP_MESSAGE);
            this.progressText.setText(context.getString(R.string.update_progress_text, 0));
            this.progressText.setPadding(0, 0, 0, dp(context, 10));
            column.addView(this.progressText, matchWrap());

            this.progressBar = new ProgressBar(context, null,
                    android.R.attr.progressBarStyleHorizontal);
            this.progressBar.setMax(100);
            this.progressBar.setProgress(0);
            column.addView(this.progressBar, matchWrap());
            this.content = column;
        }

        void show() {
            dialog = YoDialog.create(context)
                    .setTitle(context.getString(R.string.update_progress_title))
                    .setContentView(content)
                    // 「后台下载」只关闭这个进度弹窗，下载本身继续；动作交给弹窗自身的关闭。
                    .setNegativeButton(context.getString(R.string.update_progress_background),
                            () -> { })
                    .setCancelableOnTouchOutside(false)
                    .build();
            dialog.show();
        }

        public void setPercent(int percent) {
            progressBar.setProgress(percent);
            progressText.setText(context.getString(R.string.update_progress_text, percent));
        }

        public void dismiss() {
            if (dialog != null) {
                dialog.dismiss();
                dialog = null;
            }
        }
    }
}
