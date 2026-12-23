package com.ggec.iot.ui.device.scan;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.R;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppAmbientEmptyView;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.ggec.iot.ui.design.motion.StatusPulseAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;
import com.yohu.youi.api.controls.YoButton;
import com.yohu.youi.api.platform.YoSystemBar;

import java.util.List;

/**
 * 扫描连接页视图：只做骨架装配与渲染。
 *
 * <p>筛选下拉的渲染状态在 {@link ScanFilterController}，列表行绑定在 {@link ScanDeviceAdapter}；
 * 本类负责雷达波纹空态扫描、呼吸状态条、列表交错滑入与失败轻抖反馈。</p>
 */
public final class ScanScreen {

    public interface Listener {
        void onBack();

        void onScan();

        void onSelectFilter(@NonNull String modelId);

        void onConnect(@NonNull ScanItem item);
    }

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final Listener listener;
    private final YoComponents components = new YoComponents();

    private final LinearLayout root;
    private final LinearLayout statusRow;
    private final View statusDot;
    private final TextView status;
    private final RecyclerView recyclerView;
    private final ScanDeviceAdapter adapter;
    private final AppAmbientEmptyView emptyState;
    private final YoButton action;
    private final ScanFilterController filter;

    @StringRes
    private int lastActionTextRes;
    @StringRes
    private int lastEmptyTitleRes;
    @StringRes
    private int lastEmptyBodyRes;
    @Nullable
    private ScanPhase lastPhase;

    public ScanScreen(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        this.activity = activity;
        this.theme = DeviceTheme.of(activity);
        this.listener = listener;

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.page);

        filter = new ScanFilterController(activity, components, listener::onSelectFilter);
        LinearLayout header = buildHeader();
        View headerHairline = ScrollEdgeController.createHairline(theme.base);
        LinearLayout headerBlock = new LinearLayout(activity);
        headerBlock.setOrientation(LinearLayout.VERTICAL);
        headerBlock.setBackgroundColor(theme.page);
        headerBlock.addView(header, matchWrap());
        headerBlock.addView(headerHairline);
        root.addView(headerBlock, matchWrap());

        statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_S));
        statusDot = new View(activity);
        SurfaceEdgeAnimator.apply(statusDot, SurfaceEdgeSpec.oval(theme.brand, 0, 0f, 0f), false);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                theme.dp(DeviceTheme.STATUS_DOT), theme.dp(DeviceTheme.STATUS_DOT));
        dotLp.setMarginEnd(theme.dp(DeviceTheme.SPACE_S));
        statusRow.addView(statusDot, dotLp);

        status = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.text3);
        statusRow.addView(status, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusRow.setVisibility(View.GONE);
        root.addView(statusRow, matchWrap());

        FrameLayout contentContainer = new FrameLayout(activity);
        recyclerView = new RecyclerView(activity);
        recyclerView.setLayoutManager(new LinearLayoutManager(activity));
        recyclerView.setClipToPadding(false);
        recyclerView.setHasFixedSize(true);
        recyclerView.setPadding(0, 0, 0, theme.dp(DeviceTheme.SPACE_S));
        recyclerView.setItemAnimator(new ScanCardAnimator(theme.dp(ScanListMotion.APPEAR_OFFSET_DP)));
        adapter = new ScanDeviceAdapter(activity, theme, components, listener::onConnect);
        recyclerView.setAdapter(adapter);
        recyclerView.setVisibility(View.GONE);
        contentContainer.addView(recyclerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollEdgeController.attach(recyclerView, headerBlock, headerHairline, 2f);

        emptyState = new AppAmbientEmptyView(activity, theme.base);
        emptyState.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0,
                theme.dp(DeviceTheme.PAGE_INSET), 0);
        emptyState.setEmblem(R.drawable.ic_ai_call_bluetooth, theme.brand, theme.brand);
        contentContainer.addView(emptyState, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        root.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        action = YoButton.create(activity).build();
        components.own(action::destroy);
        ScanUiState idle = ScanUiState.idle();
        action.setText(activity.getString(idle.actionTextRes()));
        lastActionTextRes = idle.actionTextRes();
        action.setOnClickListener(v -> listener.onScan());
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(DeviceTheme.PRIMARY_ACTION_HEIGHT));
        actionParams.setMargins(theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_M),
                theme.dp(DeviceTheme.PAGE_INSET), theme.dp(DeviceTheme.SPACE_M));
        root.addView(action.getView(), actionParams);

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = YoSystemBar.systemBarsAndCutout(insets);
            view.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);

        filter.render(idle);
        renderEmptyState(idle.emptyTitleRes(), idle.emptyBodyRes(), false);
    }

    @NonNull
    public View view() {
        return root;
    }

    public void destroy() {
        emptyState.setRadarActive(false);
        StatusPulseAnimator.setPulsing(statusDot, false);
        recyclerView.setAdapter(null);
        components.close();
    }

    public void render(@NonNull ScanUiState state) {
        ScanPhase phase = state.phase();
        boolean scanning = phase.scanning();
        boolean connecting = phase.connecting();
        boolean failed = phase instanceof ScanPhase.Failed;
        boolean justFailed = failed && !(lastPhase instanceof ScanPhase.Failed);

        adapter.setConnecting(connecting);
        action.setEnabled(!connecting);
        filter.render(state);

        int actionRes = state.actionTextRes();
        if (lastActionTextRes != actionRes) {
            lastActionTextRes = actionRes;
            action.setText(activity.getString(actionRes));
        }

        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        List<ScanItem> results = state.results();
        if (results.isEmpty()) {
            StatusPulseAnimator.setPulsing(statusDot, false);
            HeightRevealAnimator.setExpanded(statusRow, false, animate);
            if (!adapter.getCurrentList().isEmpty()) {
                adapter.submitList(List.of());
            }
            AppMotion.crossfadeSwitch(emptyState, recyclerView, animate);
            renderEmptyState(state.emptyTitleRes(), state.emptyBodyRes(), scanning);
            if (justFailed && animate) {
                AppMotion.shakeError(emptyState);
            }
            lastPhase = phase;
            return;
        }

        emptyState.setRadarActive(false);
        String nextStatus = state.statusCount() > 0
                ? activity.getString(state.statusTextRes(), state.statusCount())
                : activity.getString(state.statusTextRes());
        if (!nextStatus.contentEquals(status.getText())) {
            status.setText(nextStatus);
        }
        int dotColor = (scanning || connecting) ? theme.brand : (failed ? theme.alert : theme.hint);
        SurfaceEdgeAnimator.apply(statusDot, SurfaceEdgeSpec.oval(dotColor, 0, 0f, 0f), animate);
        StatusPulseAnimator.setPulsing(statusDot, scanning || connecting);
        HeightRevealAnimator.setExpanded(statusRow, true, animate);

        AppMotion.crossfadeSwitch(recyclerView, emptyState, animate);
        adapter.submitList(results);
        lastPhase = phase;
    }

    private void renderEmptyState(@StringRes int titleRes,
                                  @StringRes int bodyRes,
                                  boolean radarActive) {
        if (titleRes != lastEmptyTitleRes) {
            lastEmptyTitleRes = titleRes;
            emptyState.setTitle(titleRes);
        }
        if (bodyRes != lastEmptyBodyRes) {
            lastEmptyBodyRes = bodyRes;
            emptyState.setFootnote(bodyRes);
        }
        emptyState.setRadarActive(radarActive);
        emptyState.playEntranceOnce();
    }

    private LinearLayout buildHeader() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(DeviceTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(DeviceTheme.PAGE_INSET), 0, theme.dp(DeviceTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.device_back)
                .onClick(v -> listener.onBack());
        row.addView(back, back.createLinearLayoutParams());

        TextView title = theme.text(DeviceTheme.TEXT_HEADLINE, theme.text1, DeviceTheme.Weight.MEDIUM);
        title.setText(R.string.device_scan_title);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(DeviceTheme.SPACE_M));
        row.addView(title, titleParams);

        LinearLayout.LayoutParams filterParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterParams.setMarginStart(theme.dp(DeviceTheme.SPACE_S));
        row.addView(filter.view(), filterParams);
        return row;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
