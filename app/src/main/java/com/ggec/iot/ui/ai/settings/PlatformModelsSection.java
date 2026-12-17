package com.ggec.iot.ui.ai.settings;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiFormat;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppSectionHeader;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.yohu.youi.api.containers.YoList;
import com.yohu.youi.api.containers.list.ListPrefixSpec;
import com.yohu.youi.api.containers.list.ListSuffixSpec;
import com.yohu.youi.api.containers.list.ListTextSpec;
import com.yohu.youi.api.controls.YoTextInput;

import java.util.List;

/** 平台模型区：搜索、测速动作和模型行。控件只创建一次。 */
final class PlatformModelsSection {

    interface Listener {
        void onRunOrStopSpeed();
        void onFetchModels();
        void onAddManualModel();
        void onSearch(@NonNull String query);
        void onSelectModel(@NonNull String modelId);
        void onModelMenu(@NonNull View anchor, @NonNull String modelId);
    }

    private final Context context;
    private final AiTheme theme;
    private final Listener listener;
    private final LinearLayout view;
    private final TextView title;
    private final TextView action;
    private final TextView summary;
    private final YoTextInput search;
    private final YoList list;
    @Nullable
    private AiPlatformUiState.Models current;
    @Nullable
    private String signature;
    @Nullable
    private String shownQuery;

    PlatformModelsSection(@NonNull Context context, @NonNull AiTheme theme,
                          @NonNull YoComponents components, @NonNull Listener listener) {
        this.context = context;
        this.theme = theme;
        this.listener = listener;
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        title = AppSectionHeader.title(theme.base);
        action = AppSectionHeader.action(theme.base);
        view.addView(AppSectionHeader.withAction(theme.base, context, title, action,
                () -> {
                    if (current != null && current.count() == 0) {
                        listener.onFetchModels();
                    } else {
                        listener.onRunOrStopSpeed();
                    }
                }), matchWrap());
        summary = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        summary.setVisibility(View.GONE);
        LinearLayout.LayoutParams summaryParams = matchWrap();
        summaryParams.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        summaryParams.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        summaryParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        view.addView(summary, summaryParams);
        search = YoTextInput.create(context)
                .setPlaceholder(context.getString(R.string.ai_settings_models_search_hint))
                .setSize(YoTextInput.Size.SMALL)
                .setOnValueChangeListener(value -> listener.onSearch(value.toString()))
                .build();
        components.own(search::destroy);
        LinearLayout.LayoutParams searchParams = matchWrap();
        searchParams.leftMargin = theme.dp(AiTheme.LIST_EDGE);
        searchParams.rightMargin = theme.dp(AiTheme.LIST_EDGE);
        searchParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        view.addView(search.getView(), searchParams);
        list = YoList.create(context).setOnItemClickListener(this::onRow).build();
        components.own(list::destroy);
        view.addView(list.getView(), matchWrap());
    }

    @NonNull
    View view() {
        return view;
    }

    void bind(@NonNull AiPlatformUiState.Models next) {
        current = next;
        title.setText(AiFormat.sectionTitle(context, R.string.ai_settings_models_section,
                next.count()));
        action.setText(next.count() == 0
                ? context.getString(R.string.ai_settings_models_fetch)
                : next.actionLabel().resolve(context));
        boolean animate = view.isAttachedToWindow() && view.isLaidOut();
        if (next.summary() != null) {
            summary.setText(next.summary().resolve(context));
        }
        HeightRevealAnimator.setExpanded(summary, next.summary() != null, animate);
        if (shownQuery == null || !next.query().equals(shownQuery)) {
            shownQuery = next.query();
            search.setText(next.query());
        }
        HeightRevealAnimator.setExpanded(search.getView(), next.searchable(), animate);
        String nextSignature = signature(next);
        if (nextSignature.equals(signature)) {
            return;
        }
        if (signature != null && animate) {
            ViewGroup target = view.getParent() instanceof ViewGroup parent ? parent : view;
            LayoutBoundsChoreographer.beginHeightTransition(target, summary, search.getView());
        }
        signature = nextSignature;
        list.clear();
        for (AiPlatformUiState.Row row : next.rows()) {
            String facts = row.state() == AiPlatformUiState.RowState.TESTING
                    ? context.getString(R.string.ai_settings_speed_testing)
                    : join(row.facts());
            ListTextSpec text = facts.isEmpty()
                    ? ListTextSpec.of(row.name()) : ListTextSpec.of(row.name(), facts);
            list.addItem(ListPrefixSpec.iconTinted(
                            row.selected() ? R.drawable.ic_ai_check : R.drawable.ic_ai_chat,
                            row.selected() ? theme.brand : theme.text2),
                    text, ListSuffixSpec.custom(moreButton(row.id())));
        }
        if (next.count() == 0) {
            list.addItem(ListPrefixSpec.iconTinted(R.drawable.ic_ai_plus, theme.text2),
                    ListTextSpec.of(context.getString(R.string.ai_settings_models_empty),
                            context.getString(R.string.ai_settings_models_empty_hint)),
                    ListSuffixSpec.arrow());
        } else if (next.rows().isEmpty()) {
            list.addItem(ListTextSpec.of(context.getString(R.string.ai_settings_models_no_match)));
            list.addItem(ListPrefixSpec.iconTinted(R.drawable.ic_ai_plus, theme.text2),
                    ListTextSpec.of(context.getString(R.string.ai_settings_add_model_entry)),
                    ListSuffixSpec.arrow());
        } else {
            list.addItem(ListPrefixSpec.iconTinted(R.drawable.ic_ai_plus, theme.text2),
                    ListTextSpec.of(context.getString(R.string.ai_settings_add_model_entry)),
                    ListSuffixSpec.arrow());
        }
    }

    private void onRow(int position) {
        AiPlatformUiState.Models state = current;
        if (state == null) {
            return;
        }
        if (position >= 0 && position < state.rows().size()) {
            listener.onSelectModel(state.rows().get(position).id());
        } else if (state.count() == 0 || state.rows().isEmpty()
                || position == state.rows().size()) {
            listener.onAddManualModel();
        }
    }

    @NonNull
    private View moreButton(@NonNull String modelId) {
        ImageView button = theme.icon(R.drawable.ic_ai_more, theme.text3);
        int padding = theme.dp(AiTheme.SPACE_M);
        button.setPadding(padding, padding, padding, padding);
        button.setBackground(theme.pressable(AiTheme.TOUCH_TARGET / 2f));
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(anchor -> listener.onModelMenu(anchor, modelId));
        AppMotion.attachPressFeedback(button, AppTokens.PRESS_SCALE_BUTTON);
        return button;
    }

    @NonNull
    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @NonNull
    private String join(@NonNull List<AiText> facts) {
        StringBuilder text = new StringBuilder();
        for (AiText fact : facts) {
            if (text.length() > 0) {
                text.append(AiFormat.SEPARATOR);
            }
            text.append(fact.resolve(context));
        }
        return text.toString();
    }

    @NonNull
    private String signature(@NonNull AiPlatformUiState.Models models) {
        StringBuilder result = new StringBuilder()
                .append(models.count()).append('\u0000')
                .append(models.actionLabel().resolve(context)).append('\u0000')
                .append(models.summary() == null ? "" : models.summary().resolve(context))
                .append('\u0000')
                .append(models.query()).append('\u0000')
                .append(models.searchable()).append('\u0000');
        for (AiPlatformUiState.Row row : models.rows()) {
            result.append(row.id()).append(':').append(row.name()).append(':')
                    .append(row.selected()).append(':').append(row.state()).append(':')
                    .append(join(row.facts())).append('\u0000');
        }
        return result.toString();
    }
}
