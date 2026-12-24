package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceCardRow;
import com.ggec.iot.ui.device.component.DeviceCardView;
import com.ggec.iot.ui.device.component.DeviceInsets;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.ggec.iot.ui.device.component.DeviceSectionHeader;

import java.util.ArrayList;
import java.util.List;

/**
 * 定制组件：首页语义版块渲染器。
 *
 * <ul>
 *   <li>AI 版块：渲染为深碳黑焦点卡（{@link DeviceCardView#spotlight}）；</li>
 *   <li>更多版块：收敛为单张圆角瓷白分组列表卡（{@link DeviceCardView#insetRow} + 1px 暖石分隔线），
 *       消除低频工具分散成多张散框的视觉噪声；</li>
 *   <li>体验设置 / 录音与媒体：渲染为对称 Bento 控制瓷砖。</li>
 * </ul>
 */
final class DeviceHomeSectionView {

    private final Context context;
    private final DeviceTheme theme;
    private final DeviceHomePage.Listener listener;
    private final LinearLayout root;
    private final TextView header;
    private final LinearLayout cardArea;
    private YoComponents cardComponents = new YoComponents();
    @Nullable
    private DeviceHomeUiState.Section lastSection;

    DeviceHomeSectionView(@NonNull Context context, @NonNull DeviceTheme theme,
                          @NonNull DeviceHomePage.Listener listener) {
        this.context = context;
        this.theme = theme;
        this.listener = listener;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);

        header = DeviceSectionHeader.create(context, theme, "");
        LinearLayout.LayoutParams headerParams = DeviceLayouts.matchWrap();
        headerParams.bottomMargin = theme.dp(DeviceTheme.SPACE_S);
        root.addView(header, headerParams);

        cardArea = new LinearLayout(context);
        cardArea.setOrientation(LinearLayout.VERTICAL);
        int side = DeviceInsets.page(theme);
        cardArea.setPadding(side, 0, side, 0);
        root.addView(cardArea, DeviceLayouts.matchWrap());
    }

    @NonNull
    View view() {
        return root;
    }

    void bind(@NonNull DeviceHomeUiState.Section section) {
        bind(section, false);
    }

    void bind(@NonNull DeviceHomeUiState.Section section, boolean animateSelf) {
        if (section.equals(lastSection)) {
            return;
        }
        lastSection = section;

        cardComponents.close();
        cardComponents = new YoComponents();

        boolean show = !section.cards().isEmpty();
        root.setVisibility(show ? View.VISIBLE : View.GONE);
        cardArea.removeAllViews();
        if (!show) {
            return;
        }

        boolean showHeader = section.hasTitle();
        header.setVisibility(showHeader ? View.VISIBLE : View.GONE);
        if (showHeader) {
            header.setText(section.titleRes());
        }

        // 「更多」低频工具版块：收敛为单张圆角瓷白分组列表卡
        if (section.titleRes() == R.string.device_section_more) {
            cardArea.addView(buildGroupedCard(section.cards()), DeviceLayouts.matchWrap());
            return;
        }

        List<DeviceCardRow.Item> items = new ArrayList<>(section.cards().size());
        for (DeviceHomeUiState.Card card : section.cards()) {
            if (card instanceof DeviceHomeUiState.EntryCard entry) {
                View view = DeviceCardView.entry(context, theme,
                        context.getString(entry.titleRes()), entry.iconRes(),
                        () -> listener.onOpenEntry(entry.group()));
                items.add(new DeviceCardRow.Item(view, entry.size() == DeviceHomeUiState.CardSize.HALF));
            } else if (card instanceof DeviceHomeUiState.PageCard page) {
                boolean isAiSpotlight = DeviceHomeUiMapper.PAGE_AI_CHAT.equals(page.pageId());
                View view = isAiSpotlight
                        ? DeviceCardView.spotlight(context, theme,
                                context.getString(page.titleRes()), page.iconRes(),
                                () -> listener.onOpenPage(page.pageId()))
                        : DeviceCardView.entry(context, theme,
                                context.getString(page.titleRes()), page.iconRes(),
                                () -> listener.onOpenPage(page.pageId()));
                items.add(new DeviceCardRow.Item(view, page.size() == DeviceHomeUiState.CardSize.HALF));
            }
        }
        cardArea.addView(DeviceCardRow.build(context, theme, items), DeviceLayouts.matchWrap());
    }

    @NonNull
    private LinearLayout buildGroupedCard(@NonNull List<DeviceHomeUiState.Card> cards) {
        LinearLayout groupCard = new LinearLayout(context);
        groupCard.setOrientation(LinearLayout.VERTICAL);
        groupCard.setBackground(theme.base.dark
                ? theme.roundedStroke(theme.card, 16f, theme.base.stroke, 0.75f)
                : theme.rounded(theme.card, 16f));
        groupCard.setClipToOutline(true);

        for (int i = 0; i < cards.size(); i++) {
            if (i > 0) {
                View divider = new View(context);
                divider.setBackgroundColor(theme.base.divider);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, theme.dp(0.75f)));
                divLp.setMarginStart(theme.dp(62f));
                divLp.setMarginEnd(theme.dp(16f));
                groupCard.addView(divider, divLp);
            }
            DeviceHomeUiState.Card card = cards.get(i);
            View row;
            if (card instanceof DeviceHomeUiState.EntryCard entry) {
                row = DeviceCardView.insetRow(context, theme,
                        context.getString(entry.titleRes()), entry.iconRes(),
                        () -> listener.onOpenEntry(entry.group()));
            } else {
                DeviceHomeUiState.PageCard page = (DeviceHomeUiState.PageCard) card;
                row = DeviceCardView.insetRow(context, theme,
                        context.getString(page.titleRes()), page.iconRes(),
                        () -> listener.onOpenPage(page.pageId()));
            }
            groupCard.addView(row, DeviceLayouts.matchWrap());
        }
        return groupCard;
    }

    void dispose() {
        cardComponents.close();
        cardComponents = new YoComponents();
        cardArea.removeAllViews();
        lastSection = null;
    }
}
