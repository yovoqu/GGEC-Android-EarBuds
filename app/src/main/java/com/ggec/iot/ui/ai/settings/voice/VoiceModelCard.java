package com.ggec.iot.ui.ai.settings.voice;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.settings.AiSettingsUiState;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppLayouts;
import com.ggec.iot.ui.design.AppSectionHeader;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.yohu.youi.api.containers.YoList;
import com.yohu.youi.api.containers.list.ListTextSpec;
import com.yohu.youi.api.feedback.YoLoadingProgress;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 语音模型卡：展示当前服务商的实时语音模型列表或空状态。
 *
 * <p>模型按同系列分组，优先展示每组最新模型，同系列旧版本默认折叠并支持展开/收回；
 * 若当前已选中的模型属于旧版本，则自动展开对应分组以便用户一眼定位。</p>
 */
final class VoiceModelCard {

    interface Listener {
        void onFetch();
        void onSelectModel(@NonNull String modelId);
    }

    private static final float ICON_CONTAINER_SIZE_DP = 36f;
    private static final float EMPTY_ICON_SIZE_DP = 24f;
    private static final float CHEVRON_SIZE_DP = 14f;

    private final Context context;
    private final AiTheme theme;
    private final Listener listener;
    private final LinearLayout view;
    private final TextView title;
    private final TextView action;
    private final LinearLayout emptyCard;
    private final ImageView emptyIcon;
    private final YoLoadingProgress loadingProgress;
    private final TextView emptyTitle;
    private final TextView emptyHint;
    private final LinearLayout groupsContainer;

    private final List<GroupHolder> groupHolders = new ArrayList<>();
    private final Set<String> expandedFamilies = new HashSet<>();
    private final Set<String> manuallyToggledFamilies = new HashSet<>();

    private boolean updatingSelection;
    @Nullable
    private AiSettingsUiState.Voice current;
    @Nullable
    private String lastProviderId;
    @Nullable
    private String signature;

    VoiceModelCard(@NonNull Context context, @NonNull AiTheme theme,
                   @NonNull YoComponents components,
                   @NonNull Listener listener) {
        this.context = context;
        this.theme = theme;
        this.listener = listener;
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);

        title = AppSectionHeader.title(theme.base);
        action = AppSectionHeader.action(theme.base);
        view.addView(AppSectionHeader.withAction(theme.base, context, title, action, () -> {
            AiSettingsUiState.Voice voice = current;
            if (voice != null && !voice.fetching()) {
                listener.onFetch();
            }
        }), AppLayouts.matchWrap());

        // 专属空状态卡片：自适应高、居中排版、带轻度点击水波纹
        emptyCard = new LinearLayout(context);
        emptyCard.setOrientation(LinearLayout.VERTICAL);
        emptyCard.setGravity(Gravity.CENTER);
        emptyCard.setPadding(theme.dp(16f), theme.dp(24f), theme.dp(16f), theme.dp(24f));
        emptyCard.setBackground(theme.pressable(
                theme.roundedStroke(theme.cardElevated, 20f, theme.cardStroke, 1f), 20f));
        emptyCard.setClipToOutline(true);
        emptyCard.setClickable(true);
        emptyCard.setFocusable(true);
        emptyCard.setOnClickListener(v -> {
            AiSettingsUiState.Voice voice = current;
            if (voice != null && !voice.fetching()) {
                listener.onFetch();
            }
        });
        AppMotion.attachPressFeedback(emptyCard, AppTokens.PRESS_SCALE_CARD);

        FrameLayout iconContainer = new FrameLayout(context);
        emptyIcon = theme.icon(R.drawable.ic_ai_refresh, theme.text3);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(
                theme.dp(EMPTY_ICON_SIZE_DP), theme.dp(EMPTY_ICON_SIZE_DP), Gravity.CENTER);
        iconContainer.addView(emptyIcon, iconParams);

        loadingProgress = YoLoadingProgress.create(context)
                .setSize(YoLoadingProgress.Size.SMALL)
                .build();
        components.own(loadingProgress::destroy);
        FrameLayout.LayoutParams loadingParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        iconContainer.addView(loadingProgress.getView(), loadingParams);

        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(
                theme.dp(ICON_CONTAINER_SIZE_DP), theme.dp(ICON_CONTAINER_SIZE_DP));
        emptyCard.addView(iconContainer, containerParams);

        emptyTitle = theme.text(AiTheme.TEXT_BODY, theme.text2, AiTheme.Weight.MEDIUM);
        emptyTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = theme.dp(AiTheme.SPACE_M);
        emptyCard.addView(emptyTitle, titleParams);

        emptyHint = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        emptyHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = theme.dp(AiTheme.SPACE_XS);
        emptyCard.addView(emptyHint, hintParams);

        LinearLayout.LayoutParams emptyCardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        emptyCardParams.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        emptyCardParams.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        view.addView(emptyCard, emptyCardParams);

        // 分组模型容器：每个系列一个单选 YoList + 可折叠旧版本切换条
        groupsContainer = new LinearLayout(context);
        groupsContainer.setOrientation(LinearLayout.VERTICAL);
        groupsContainer.setVisibility(View.GONE);
        view.addView(groupsContainer, AppLayouts.matchWrap());

        components.own(this::destroyGroups);
    }

    @NonNull
    View view() {
        return view;
    }

    void setVisible(boolean visible) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void bind(@NonNull AiSettingsUiState.Voice voice) {
        current = voice;
        if (!voice.modelId().equals(lastProviderId)) {
            lastProviderId = voice.modelId();
            expandedFamilies.clear();
            manuallyToggledFamilies.clear();
        }

        action.setEnabled(!voice.fetching());
        if (voice.fetching()) {
            title.setText(R.string.ai_settings_voice_model_section);
            action.setText(R.string.ai_settings_voice_models_loading);
        } else {
            title.setText(context.getString(R.string.ai_settings_voice_model_section_count,
                    voice.models().size()));
            action.setText(voice.models().isEmpty()
                    ? R.string.ai_settings_voice_fetch
                    : R.string.ai_settings_voice_fetch_retry);
        }

        List<AiSettingsUiState.VoiceModelGroup> groups = voice.modelGroups();
        boolean empty = groups.isEmpty();
        boolean fetching = voice.fetching();
        boolean animate = view.isAttachedToWindow() && view.isLaidOut();

        if (empty) {
            if (animate && emptyCard.getVisibility() != View.VISIBLE) {
                LayoutBoundsChoreographer.beginHeightTransition(view);
            }
            groupsContainer.setVisibility(View.GONE);
            emptyCard.setVisibility(View.VISIBLE);

            AppMotion.setVisibilityScaleFade(emptyIcon, !fetching, animate);
            AppMotion.setVisibilityScaleFade(loadingProgress.getView(), fetching, animate);
            emptyTitle.setText(fetching
                    ? R.string.ai_settings_voice_models_fetching_title
                    : R.string.ai_settings_voice_models_empty_title);
            emptyHint.setText(fetching
                    ? R.string.ai_settings_voice_models_fetching_hint
                    : R.string.ai_settings_voice_models_empty_hint);
            emptyCard.setClickable(!fetching);
            emptyCard.setEnabled(!fetching);

            signature = null;
            destroyGroups();
        } else {
            // 若当前已选模型落在旧版本里，且用户未手动折叠过该系列，则自动展开
            String selectedId = voice.realtimeModelId();
            if (!selectedId.isEmpty()) {
                for (AiSettingsUiState.VoiceModelGroup group : groups) {
                    if (group.isOlderModel(selectedId)
                            && !manuallyToggledFamilies.contains(group.familyKey())) {
                        expandedFamilies.add(group.familyKey());
                    }
                }
            }

            String groupsSig = groupsSignature(groups);
            boolean listChanged = !groupsSig.equals(signature);
            if (animate && (groupsContainer.getVisibility() != View.VISIBLE || listChanged)) {
                LayoutBoundsChoreographer.beginHeightTransition(view);
            }
            emptyCard.setVisibility(View.GONE);
            groupsContainer.setVisibility(View.VISIBLE);

            if (listChanged) {
                signature = groupsSig;
                rebuildGroups(groups);
            }
            applySelection(voice);
        }
    }

    private void rebuildGroups(@NonNull List<AiSettingsUiState.VoiceModelGroup> groups) {
        destroyGroups();
        for (int i = 0; i < groups.size(); i++) {
            AiSettingsUiState.VoiceModelGroup group = groups.get(i);
            GroupHolder holder = createGroupHolder(group, i > 0);
            groupHolders.add(holder);
            groupsContainer.addView(holder.container, AppLayouts.matchWrap());
            populateGroupItems(holder, false);
        }
    }

    @NonNull
    private GroupHolder createGroupHolder(@NonNull AiSettingsUiState.VoiceModelGroup group, boolean addTopGap) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        if (addTopGap) {
            container.setPadding(0, theme.dp(AiTheme.SPACE_S), 0, 0);
        }

        YoList list = YoList.create(context)
                .setSelectable(true)
                .setSelectionIndicator(YoList.SelectionIndicator.RADIO)
                .build();
        container.addView(list.getView(), AppLayouts.matchWrap());

        TextView toggleLabel = null;
        ImageView toggleChevron = null;
        if (!group.older().isEmpty()) {
            LinearLayout toggleRow = new LinearLayout(context);
            toggleRow.setOrientation(LinearLayout.HORIZONTAL);
            toggleRow.setGravity(Gravity.CENTER_VERTICAL);
            toggleRow.setPadding(theme.dp(12f), theme.dp(6f), theme.dp(12f), theme.dp(6f));
            toggleRow.setBackground(theme.pressable(
                    theme.rounded(theme.base.surfaceTile, AppTokens.RADIUS_PILL),
                    AppTokens.RADIUS_PILL));
            toggleRow.setClickable(true);
            toggleRow.setFocusable(true);
            AppMotion.attachPressFeedback(toggleRow, AppTokens.PRESS_SCALE_PILL);

            toggleLabel = theme.text(AppTokens.TEXT_CAPTION, theme.text3, AiTheme.Weight.MEDIUM);
            toggleRow.addView(toggleLabel, AppLayouts.wrapWrap());

            toggleChevron = theme.icon(R.drawable.ic_ai_chevron_down, theme.text3);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(
                    theme.dp(CHEVRON_SIZE_DP), theme.dp(CHEVRON_SIZE_DP));
            chevLp.setMarginStart(theme.dp(4f));
            toggleRow.addView(toggleChevron, chevLp);

            LinearLayout.LayoutParams toggleLp = AppLayouts.wrapWrap();
            toggleLp.gravity = Gravity.END;
            toggleLp.topMargin = theme.dp(4f);
            toggleLp.setMarginEnd(theme.dp(AiTheme.LIST_EDGE + 4f));
            container.addView(toggleRow, toggleLp);

            GroupHolder holder = new GroupHolder(group, container, list, toggleLabel, toggleChevron);
            toggleRow.setOnClickListener(v -> onToggleGroup(holder));
            wireGroupSelection(holder);
            return holder;
        }

        GroupHolder holder = new GroupHolder(group, container, list, null, null);
        wireGroupSelection(holder);
        return holder;
    }

    private void wireGroupSelection(@NonNull GroupHolder holder) {
        holder.list.setOnSelectionChangeListener((oldId, newId) -> {
            if (updatingSelection) {
                return;
            }
            int index = holder.list.indexOfId(newId);
            if (index >= 0 && index < holder.visibleIds.size()) {
                listener.onSelectModel(holder.visibleIds.get(index));
            }
        });
    }

    private void onToggleGroup(@NonNull GroupHolder holder) {
        String key = holder.group.familyKey();
        manuallyToggledFamilies.add(key);
        if (expandedFamilies.contains(key)) {
            expandedFamilies.remove(key);
        } else {
            expandedFamilies.add(key);
        }
        boolean animate = view.isAttachedToWindow() && view.isLaidOut();
        if (animate) {
            LayoutBoundsChoreographer.beginHeightTransition(view);
        }
        populateGroupItems(holder, animate);
        if (current != null) {
            applySelection(current);
        }
    }

    private void populateGroupItems(@NonNull GroupHolder holder, boolean animate) {
        boolean expanded = expandedFamilies.contains(holder.group.familyKey());
        holder.visibleIds.clear();
        updatingSelection = true;
        try {
            holder.list.clear();
            holder.list.setSelectable(true);
            holder.list.setSelectionIndicator(YoList.SelectionIndicator.RADIO);
            AiSettingsUiState.VoiceModelOption latest = holder.group.latest();
            holder.visibleIds.add(latest.id());
            String latestSubtitle = formatModelSubtitle(latest, !holder.group.older().isEmpty());
            if (latestSubtitle.isEmpty()) {
                holder.list.addItem(ListTextSpec.of(latest.id()));
            } else {
                holder.list.addItem(ListTextSpec.of(latest.id(), latestSubtitle));
            }
            if (expanded) {
                for (AiSettingsUiState.VoiceModelOption older : holder.group.older()) {
                    holder.visibleIds.add(older.id());
                    String olderSubtitle = formatModelSubtitle(older, false);
                    if (olderSubtitle.isEmpty()) {
                        holder.list.addItem(ListTextSpec.of(older.id()));
                    } else {
                        holder.list.addItem(ListTextSpec.of(older.id(), olderSubtitle));
                    }
                }
            }
        } finally {
            updatingSelection = false;
        }

        if (holder.toggleLabel != null && holder.toggleChevron != null) {
            holder.toggleLabel.setText(expanded
                    ? context.getString(R.string.ai_settings_voice_models_collapse)
                    : context.getString(R.string.ai_settings_voice_models_expand,
                            holder.group.older().size()));
            float targetRotation = expanded ? 180f : 0f;
            if (animate) {
                holder.toggleChevron.animate().cancel();
                holder.toggleChevron.animate()
                        .rotation(targetRotation)
                        .setDuration(AppTokens.DURATION_NORMAL)
                        .setInterpolator(AppMotionSpecs.Curves.STANDARD)
                        .start();
            } else {
                holder.toggleChevron.setRotation(targetRotation);
            }
        }
    }

    private void applySelection(@NonNull AiSettingsUiState.Voice voice) {
        String selectedModelId = voice.realtimeModelId();
        updatingSelection = true;
        try {
            for (GroupHolder holder : groupHolders) {
                int selectedIndex = selectedModelId.isEmpty()
                        ? -1
                        : holder.visibleIds.indexOf(selectedModelId);
                if (selectedIndex >= 0 && selectedIndex < holder.list.getItemCount()) {
                    long stableId = holder.list.getStableIdAt(selectedIndex);
                    if (holder.list.getSelectedStableId() != stableId) {
                        holder.list.setSelectedStableId(stableId);
                    }
                } else {
                    holder.list.clearSelection();
                }
            }
        } finally {
            updatingSelection = false;
        }
    }

    private void destroyGroups() {
        for (GroupHolder holder : groupHolders) {
            holder.list.destroy();
        }
        groupHolders.clear();
        groupsContainer.removeAllViews();
    }

    @NonNull
    private String formatModelSubtitle(
            @NonNull AiSettingsUiState.VoiceModelOption option,
            boolean includeLatestBadge) {
        List<String> parts = new ArrayList<>(5);
        if (includeLatestBadge) {
            parts.add(context.getString(R.string.ai_settings_voice_model_latest));
        }
        for (Integer tagRes : option.featureTagRes()) {
            if (tagRes != null && tagRes != 0) {
                parts.add(context.getString(tagRes));
            }
        }
        return String.join(" · ", parts);
    }

    @NonNull
    private static String groupsSignature(@NonNull List<AiSettingsUiState.VoiceModelGroup> groups) {
        StringBuilder result = new StringBuilder();
        for (AiSettingsUiState.VoiceModelGroup group : groups) {
            result.append(group.familyKey()).append('|')
                    .append(group.latest().id()).append(':')
                    .append(group.latest().featureTagRes());
            for (AiSettingsUiState.VoiceModelOption older : group.older()) {
                result.append(',').append(older.id()).append(':').append(older.featureTagRes());
            }
            result.append('\u0000');
        }
        return result.toString();
    }

    private static final class GroupHolder {
        final AiSettingsUiState.VoiceModelGroup group;
        final LinearLayout container;
        final YoList list;
        @Nullable
        final TextView toggleLabel;
        @Nullable
        final ImageView toggleChevron;
        final List<String> visibleIds = new ArrayList<>();

        GroupHolder(@NonNull AiSettingsUiState.VoiceModelGroup group,
                    @NonNull LinearLayout container,
                    @NonNull YoList list,
                    @Nullable TextView toggleLabel,
                    @Nullable ImageView toggleChevron) {
            this.group = group;
            this.container = container;
            this.list = list;
            this.toggleLabel = toggleLabel;
            this.toggleChevron = toggleChevron;
        }
    }
}
