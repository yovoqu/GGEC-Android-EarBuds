package com.ggec.iot.ui.device.record;

import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.PlaybackOutput;
import com.ggec.iot.domain.device.model.RecordMode;
import com.ggec.iot.domain.device.model.SavedRecordItem;
import com.ggec.iot.domain.device.record.RecordState;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;
import com.yohu.youi.api.controls.YoButton;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.navigation.YoMenu;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 随录随传视图面板：展示录音主看板（阶段 / 计时 / 波形 / 操作按钮）与手机已存录音列表。
 *
 * <p>本地文件卡按路径复用，播放进度刷新只原地更新文本与进度条，展开/收起进度条与切换播放源图标
 * 均带连续边缘及高度动画，不再整列重建闪烁。</p>
 */
public final class StreamRecordPanel {

    public interface Listener {
        void onStartStreamRecord();
        void onStopStreamRecord();
        void onTogglePlay(@NonNull SavedRecordItem item);
        void onDeleteLocalFile(@NonNull SavedRecordItem item);
        void onSelectPlaybackOutput(@NonNull String outputId);
    }

    private static final String DATE_PATTERN = "yyyy-MM-dd HH:mm";

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final Listener listener;
    private final YoComponents components = new YoComponents();

    private final LinearLayout root;
    private final TextView timerText;
    private final WaveformView waveformView;
    private final TextView statusHintText;
    private final YoButton recordActionButton;

    private final TextView localFilesHeader;
    private final LinearLayout filesContainer;
    private final TextView emptyText;
    private final Map<String, FileCardHolder> cardHolders = new LinkedHashMap<>();
    private final SimpleDateFormat dateFormat = new SimpleDateFormat(DATE_PATTERN, Locale.getDefault());
    private List<String> renderedPaths = List.of();
    private boolean renderedEmpty;

    public StreamRecordPanel(@NonNull AppCompatActivity activity, @NonNull DeviceTheme theme,
                             @NonNull Listener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // 1. 录音主看板卡片
        LinearLayout boardCard = new LinearLayout(activity);
        boardCard.setOrientation(LinearLayout.VERTICAL);
        boardCard.setGravity(Gravity.CENTER_HORIZONTAL);
        boardCard.setPadding(theme.dp(DeviceTheme.SPACE_L), theme.dp(DeviceTheme.SPACE_XL),
                theme.dp(DeviceTheme.SPACE_L), theme.dp(DeviceTheme.SPACE_XL));
        boardCard.setBackground(theme.roundedStroke(theme.card, DeviceTheme.RADIUS_ROW,
                theme.cardStroke, 1f));

        // 计时器大字号展示
        timerText = theme.text(36f, theme.text1, DeviceTheme.Weight.BOLD);
        timerText.setText(R.string.earbuds_record_stream_timer_default);
        timerText.setGravity(Gravity.CENTER_HORIZONTAL);
        boardCard.addView(timerText, wrapContent());

        // 动态音频波形
        waveformView = new WaveformView(activity, theme);
        LinearLayout.LayoutParams waveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(48f));
        waveParams.topMargin = theme.dp(DeviceTheme.SPACE_M);
        waveParams.bottomMargin = theme.dp(DeviceTheme.SPACE_M);
        boardCard.addView(waveformView, waveParams);

        // 状态说明提示
        statusHintText = theme.text(DeviceTheme.TEXT_CALLOUT, theme.hint);
        statusHintText.setGravity(Gravity.CENTER_HORIZONTAL);
        statusHintText.setText(R.string.earbuds_record_stream_idle_hint);
        boardCard.addView(statusHintText, wrapContent());

        // 操作主按键
        recordActionButton = YoButton.create(activity)
                .setSize(YoButton.Size.MEDIUM)
                .build();
        components.own(recordActionButton::destroy);
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                theme.dp(160f), ViewGroup.LayoutParams.WRAP_CONTENT);
        btnParams.topMargin = theme.dp(DeviceTheme.SPACE_L);
        boardCard.addView(recordActionButton.getView(), btnParams);

        LinearLayout.LayoutParams boardParams = matchWrap();
        boardParams.leftMargin = theme.dp(DeviceTheme.LIST_EDGE);
        boardParams.rightMargin = theme.dp(DeviceTheme.LIST_EDGE);
        boardParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        root.addView(boardCard, boardParams);

        // 2. 本地已存文件分区标题
        localFilesHeader = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.text2, DeviceTheme.Weight.MEDIUM);
        localFilesHeader.setPadding(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_XL),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S));
        root.addView(localFilesHeader, matchWrap());

        // 本地文件卡片列表容器
        filesContainer = new LinearLayout(activity);
        filesContainer.setOrientation(LinearLayout.VERTICAL);
        filesContainer.setClipChildren(false);
        filesContainer.setClipToPadding(false);
        LinearLayout.LayoutParams filesParams = matchWrap();
        filesParams.leftMargin = theme.dp(DeviceTheme.LIST_EDGE);
        filesParams.rightMargin = theme.dp(DeviceTheme.LIST_EDGE);
        filesParams.bottomMargin = theme.dp(DeviceTheme.SPACE_XL);
        root.addView(filesContainer, filesParams);

        emptyText = theme.text(DeviceTheme.TEXT_CALLOUT, theme.hint);
        emptyText.setText(R.string.earbuds_record_file_empty);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(0, theme.dp(DeviceTheme.SPACE_XL), 0, theme.dp(DeviceTheme.SPACE_XL));
    }

    @NonNull
    public View view() {
        return root;
    }

    /** 释放面板自持的 YoUI 组件（按键、播放源切换菜单）。 */
    public void destroy() {
        cardHolders.clear();
        renderedPaths = List.of();
        components.close();
    }

    public void render(@NonNull RecordUiState state) {
        renderBoard(state);
        renderLocalFiles(state);
    }

    private void renderBoard(@NonNull RecordUiState state) {
        boolean recording = state.streamPhase() == RecordState.StreamPhase.RECORDING;
        waveformView.setRecording(recording);
        waveformView.setAmplitude(state.streamAmplitude());

        timerText.setText(recording
                ? DeviceFormats.duration(state.streamDurationMs())
                : activity.getString(R.string.earbuds_record_stream_timer_default));
        statusHintText.setText(hintRes(state));

        boolean active = state.streamActive();
        recordActionButton.setText(activity.getString(active
                ? R.string.earbuds_record_stream_btn_stop
                : R.string.earbuds_record_stream_btn_start));
        recordActionButton.setEnabled(state.canRecord(RecordMode.STREAM));
        if (active) {
            recordActionButton.setOnClickListener(v -> listener.onStopStreamRecord());
            return;
        }
        recordActionButton.setOnClickListener(v -> listener.onStartStreamRecord());
    }

    private void renderLocalFiles(@NonNull RecordUiState state) {
        List<SavedRecordItem> files = state.localFiles();
        localFilesHeader.setText(activity.getString(R.string.earbuds_record_files_title_count,
                activity.getString(R.string.earbuds_record_local_files_title), files.size()));
        boolean animate = filesContainer.isAttachedToWindow() && filesContainer.isLaidOut();

        if (files.isEmpty()) {
            if (!renderedEmpty && animate) {
                LayoutBoundsChoreographer.beginHeightTransition(filesContainer);
            }
            renderedEmpty = true;
            renderedPaths = List.of();
            cardHolders.clear();
            filesContainer.removeAllViews();
            filesContainer.addView(emptyText, matchWrap());
            return;
        }

        List<String> paths = new ArrayList<>(files.size());
        for (SavedRecordItem file : files) {
            paths.add(file.filePath());
        }

        if (!renderedEmpty && paths.equals(renderedPaths)
                && filesContainer.getChildCount() == files.size()) {
            for (SavedRecordItem file : files) {
                FileCardHolder holder = cardHolders.get(file.filePath());
                if (holder != null) {
                    holder.bind(file, state, animate);
                }
            }
            return;
        }

        if (animate && (renderedEmpty || !renderedPaths.isEmpty())) {
            LayoutBoundsChoreographer.beginHeightTransition(filesContainer);
        }
        renderedEmpty = false;
        renderedPaths = List.copyOf(paths);
        filesContainer.removeAllViews();

        Map<String, FileCardHolder> nextHolders = new LinkedHashMap<>();
        for (SavedRecordItem file : files) {
            String key = file.filePath();
            FileCardHolder existing = cardHolders.get(key);
            boolean reused = existing != null;
            FileCardHolder holder = reused ? existing : new FileCardHolder();
            holder.bind(file, state, reused && animate);
            nextHolders.put(key, holder);
            filesContainer.addView(holder.card);
        }
        cardHolders.clear();
        cardHolders.putAll(nextHolders);
    }

    @StringRes
    private int hintRes(@NonNull RecordUiState state) {
        if (!state.canRecord(RecordMode.STREAM)) {
            return R.string.earbuds_record_hint_unavailable;
        }
        return switch (state.streamPhase()) {
            case IDLE -> R.string.earbuds_record_stream_idle_hint;
            case STARTING, WAITING_DATA -> R.string.earbuds_record_stream_waiting_hint;
            case RECORDING -> R.string.earbuds_record_stream_recording_hint;
            case STOPPING -> R.string.earbuds_record_stream_stopping_hint;
        };
    }

    private void showOutputChooser(@NonNull RecordUiState state) {
        List<PlaybackOutput> outputs = state.playbackOutputs();
        if (outputs.isEmpty()) {
            return;
        }
        String currentId = state.playbackOutput().map(PlaybackOutput::id).orElse("");
        YoMenu.Builder builder = YoMenu.create(activity)
                .setAnchorView(activity.findViewById(android.R.id.content));
        for (int index = 0; index < outputs.size(); index++) {
            PlaybackOutput output = outputs.get(index);
            String mark = output.id().equals(currentId)
                    ? activity.getString(R.string.earbuds_record_playback_output_current_mark)
                    : "";
            builder.addItem(index, outputLabel(output) + mark);
        }
        YoMenu menu = builder
                .setOnItemClickListener(id -> {
                    if (id < 0 || id >= outputs.size()) {
                        return;
                    }
                    PlaybackOutput selected = outputs.get(id);
                    if (!selected.id().equals(currentId)) {
                        listener.onSelectPlaybackOutput(selected.id());
                    }
                })
                .build();
        components.own(menu::destroy);
        menu.show();
    }

    @DrawableRes
    private int outputIconRes(@Nullable PlaybackOutput output) {
        if (output == null) {
            return R.drawable.ic_record_output_other;
        }
        return switch (output.kind()) {
            case EARBUDS -> R.drawable.ic_record_output_earbuds;
            case PHONE_SPEAKER -> R.drawable.ic_record_output_speaker;
            case EARPIECE -> R.drawable.ic_record_output_earpiece;
            case WIRED -> R.drawable.ic_record_output_wired;
            case USB -> R.drawable.ic_record_output_usb;
            case OTHER -> R.drawable.ic_record_output_other;
        };
    }

    @NonNull
    private String outputLabel(@Nullable PlaybackOutput output) {
        if (output == null) {
            return activity.getString(R.string.earbuds_record_playback_output_unknown);
        }
        return switch (output.kind()) {
            case EARBUDS -> activity.getString(R.string.earbuds_record_playback_output_earbuds);
            case PHONE_SPEAKER -> activity.getString(R.string.earbuds_record_playback_output_speaker);
            case EARPIECE -> activity.getString(R.string.earbuds_record_playback_output_earpiece);
            case WIRED -> activity.getString(R.string.earbuds_record_playback_output_wired);
            case USB -> activity.getString(R.string.earbuds_record_playback_output_usb);
            case OTHER -> activity.getString(R.string.earbuds_record_playback_output_other);
        };
    }

    private void showDeleteConfirm(@NonNull SavedRecordItem item) {
        YoDialog.create(activity)
                .setTitle(activity.getString(R.string.earbuds_record_delete_confirm_title))
                .setMessage(activity.getString(R.string.earbuds_record_delete_confirm_msg))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel), null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm),
                                () -> listener.onDeleteLocalFile(item))
                )
                .show();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapContent() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private final class FileCardHolder {
        private final LinearLayout card;
        private final LinearLayout playCircle;
        private final ImageView playIcon;
        private final TextView nameText;
        private final TextView metaText;
        private final ImageView outputSlot;
        private final ImageView deleteBtn;
        private final LinearLayout progressRow;
        private final TextView positionText;
        private final ProgressBar progressBar;
        private final TextView durationText;

        @Nullable
        private SavedRecordItem boundItem;
        @Nullable
        private RecordUiState latestState;
        @Nullable
        private Boolean lastPlaying;

        private FileCardHolder() {
            card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(theme.dp(DeviceTheme.SPACE_M), theme.dp(DeviceTheme.SPACE_M),
                    theme.dp(DeviceTheme.SPACE_M), theme.dp(DeviceTheme.SPACE_M));
            card.setBackground(theme.roundedStroke(theme.card, DeviceTheme.RADIUS_ROW,
                    theme.cardStroke, 1f));
            LinearLayout.LayoutParams cardParams = matchWrap();
            cardParams.bottomMargin = theme.dp(DeviceTheme.SPACE_S);
            card.setLayoutParams(cardParams);

            LinearLayout headerRow = new LinearLayout(activity);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(headerRow, matchWrap());

            playCircle = new LinearLayout(activity);
            playCircle.setGravity(Gravity.CENTER);
            playCircle.setClickable(true);
            playCircle.setFocusable(true);
            playCircle.setBackground(theme.rounded(theme.fill, 20f));
            AppMotion.attachPressFeedback(playCircle, AppTokens.PRESS_SCALE_BUTTON);
            playCircle.setOnClickListener(v -> {
                if (boundItem != null) {
                    listener.onTogglePlay(boundItem);
                }
            });
            int circleSize = theme.dp(40f);
            headerRow.addView(playCircle, new LinearLayout.LayoutParams(circleSize, circleSize));

            playIcon = new ImageView(activity);
            int iconSize = theme.dp(20f);
            playCircle.addView(playIcon, new LinearLayout.LayoutParams(iconSize, iconSize));

            LinearLayout infoLayout = new LinearLayout(activity);
            infoLayout.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            infoParams.leftMargin = theme.dp(DeviceTheme.SPACE_M);
            infoParams.rightMargin = theme.dp(DeviceTheme.SPACE_S);
            headerRow.addView(infoLayout, infoParams);

            nameText = theme.text(DeviceTheme.TEXT_BODY, theme.text1, DeviceTheme.Weight.MEDIUM);
            nameText.setSingleLine(true);
            infoLayout.addView(nameText, wrapContent());

            metaText = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
            LinearLayout.LayoutParams metaParams = wrapContent();
            metaParams.topMargin = theme.dp(DeviceTheme.SPACE_XS);
            infoLayout.addView(metaText, metaParams);

            outputSlot = new ImageView(activity);
            outputSlot.setColorFilter(theme.brand, PorterDuff.Mode.SRC_IN);
            outputSlot.setPadding(theme.dp(DeviceTheme.SPACE_S), theme.dp(DeviceTheme.SPACE_S),
                    theme.dp(DeviceTheme.SPACE_S), theme.dp(DeviceTheme.SPACE_S));
            outputSlot.setBackground(theme.roundedStroke(theme.brandSoft, 18f, theme.brand, 1f));
            outputSlot.setClickable(true);
            outputSlot.setFocusable(true);
            outputSlot.setVisibility(View.GONE);
            AppMotion.attachPressFeedback(outputSlot, AppTokens.PRESS_SCALE_BUTTON);
            outputSlot.setOnClickListener(v -> {
                if (latestState != null) {
                    showOutputChooser(latestState);
                }
            });
            LinearLayout.LayoutParams slotParams = new LinearLayout.LayoutParams(
                    theme.dp(36f), theme.dp(36f));
            slotParams.setMarginEnd(theme.dp(DeviceTheme.SPACE_S));
            headerRow.addView(outputSlot, slotParams);

            deleteBtn = new ImageView(activity);
            deleteBtn.setImageResource(R.drawable.ic_record_trash);
            deleteBtn.setColorFilter(theme.text3, PorterDuff.Mode.SRC_IN);
            deleteBtn.setPadding(theme.dp(DeviceTheme.SPACE_XS), theme.dp(DeviceTheme.SPACE_XS),
                    theme.dp(DeviceTheme.SPACE_XS), theme.dp(DeviceTheme.SPACE_XS));
            deleteBtn.setClickable(true);
            deleteBtn.setFocusable(true);
            AppMotion.attachPressFeedback(deleteBtn, AppTokens.PRESS_SCALE_BUTTON);
            deleteBtn.setOnClickListener(v -> {
                if (boundItem != null) {
                    showDeleteConfirm(boundItem);
                }
            });
            headerRow.addView(deleteBtn, new LinearLayout.LayoutParams(theme.dp(36f), theme.dp(36f)));

            progressRow = new LinearLayout(activity);
            progressRow.setOrientation(LinearLayout.HORIZONTAL);
            progressRow.setGravity(Gravity.CENTER_VERTICAL);
            progressRow.setVisibility(View.GONE);

            positionText = theme.text(DeviceTheme.TEXT_CAPTION, theme.brand, DeviceTheme.Weight.MEDIUM);
            progressRow.addView(positionText, wrapContent());

            progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            progressBar.setMax(1000);
            progressBar.setProgressTintList(ColorStateList.valueOf(theme.brand));
            progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(theme.cardStroke));
            progressBar.setMinimumHeight(theme.dp(4f));
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                    0, theme.dp(4f), 1f);
            barParams.leftMargin = theme.dp(DeviceTheme.SPACE_S);
            barParams.rightMargin = theme.dp(DeviceTheme.SPACE_S);
            progressRow.addView(progressBar, barParams);

            durationText = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
            progressRow.addView(durationText, wrapContent());

            LinearLayout.LayoutParams progressParams = matchWrap();
            progressParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
            card.addView(progressRow, progressParams);
        }

        private void bind(@NonNull SavedRecordItem item,
                          @NonNull RecordUiState state,
                          boolean animate) {
            boundItem = item;
            latestState = state;
            boolean isPlaying = state.playing(item.filePath());

            if (!item.fileName().contentEquals(nameText.getText())) {
                nameText.setText(item.fileName());
            }
            String meta = String.join(DeviceFormats.META_SEPARATOR,
                    DeviceFormats.duration(item.durationMs()),
                    DeviceFormats.size(item.sizeBytes()),
                    dateFormat.format(new Date(item.lastModifiedTime())));
            if (!meta.contentEquals(metaText.getText())) {
                metaText.setText(meta);
            }

            if (lastPlaying == null || lastPlaying != isPlaying) {
                lastPlaying = isPlaying;
                SurfaceEdgeSpec cardSpec = SurfaceEdgeSpec.rounded(
                        theme.card,
                        isPlaying ? theme.brand : theme.cardStroke,
                        Math.max(1f, theme.base.dpf(isPlaying ? 1.5f : 1f)),
                        theme.base.dpf(DeviceTheme.RADIUS_ROW),
                        theme.base.dpf(isPlaying ? 2f : 0f))
                        .withShadows(ColorUtils.setAlphaComponent(
                                isPlaying ? theme.brand : theme.text1, theme.dark ? 0x30 : 0x12), 0);
                SurfaceEdgeAnimator.apply(card, cardSpec, animate);

                SurfaceEdgeAnimator.apply(playCircle,
                        SurfaceEdgeSpec.rounded(
                                isPlaying ? theme.brandSoft : theme.fill,
                                0,
                                0f,
                                theme.base.dpf(20f),
                                0f),
                        animate);
                playIcon.setImageResource(
                        isPlaying ? R.drawable.ic_record_pause_rect : R.drawable.ic_record_play_arrow);
                playIcon.setColorFilter(isPlaying ? theme.brand : theme.text1, PorterDuff.Mode.SRC_IN);

                AppMotion.animateTextColor(nameText, isPlaying ? theme.brand : theme.text1,
                        animate ? AppTokens.DURATION_EDGE : 0L);
                AppMotion.setVisibilityScaleFade(outputSlot, isPlaying, animate);
                HeightRevealAnimator.setExpanded(progressRow, isPlaying, animate);
            }

            if (isPlaying) {
                PlaybackOutput output = state.playbackOutput().orElse(null);
                outputSlot.setImageResource(outputIconRes(output));
                outputSlot.setContentDescription(activity.getString(
                        R.string.earbuds_record_playback_switch_output, outputLabel(output)));

                String posStr = DeviceFormats.clock(state.playbackPositionMs());
                if (!posStr.contentEquals(positionText.getText())) {
                    positionText.setText(posStr);
                }
                boolean durationKnown = state.playbackDurationMs() > 0L;
                if (progressBar.isIndeterminate() == durationKnown) {
                    progressBar.setIndeterminate(!durationKnown);
                }
                if (durationKnown) {
                    progressBar.setProgress(state.playbackPercent() * 10);
                }
                String durStr = durationKnown
                        ? DeviceFormats.clock(state.playbackDurationMs())
                        : DeviceFormats.UNKNOWN;
                if (!durStr.contentEquals(durationText.getText())) {
                    durationText.setText(durStr);
                }
            }
        }
    }
}
