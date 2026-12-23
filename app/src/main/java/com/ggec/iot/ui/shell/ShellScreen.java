package com.ggec.iot.ui.shell;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.shell.ShellDestination;
import com.ggec.iot.record.ui.AvParamsConfigActivity;
import com.ggec.iot.record.ui.AvProtocolDebugActivity;
import com.ggec.iot.record.ui.RecordDownloadDebugActivity;
import com.ggec.iot.record.ui.RecordedAudioActivity;
import com.ggec.iot.record.ui.OtaActivity;
import com.ggec.iot.record.ui.MtuDebugActivity;
import com.ggec.iot.record.ui.WifiProvisionActivity;
import com.ggec.iot.record.ui.RtspPreviewActivity;
import com.ggec.iot.ui.ai.call.AiVoiceModelSelectActivity;
import com.ggec.iot.ui.ai.chat.AiChatPage;
import com.ggec.iot.ui.ai.chat.AiChatViewModel;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.device.DeviceFailureText;
import com.ggec.iot.ui.device.home.DeviceHomeEvent;
import com.ggec.iot.ui.device.home.DeviceHomePage;
import com.ggec.iot.ui.device.home.DeviceHomeUiMapper;
import com.ggec.iot.ui.device.home.DeviceHomeViewModel;
import com.ggec.iot.ui.device.record.RecordActivity;
import com.ggec.iot.ui.device.find.FindDeviceActivity;
import com.ggec.iot.ui.device.scan.ScanActivity;
import com.ggec.iot.ui.device.settings.DeviceSettingsActivity;
import com.yohu.youi.api.feedback.YoToast;
import com.yohu.youi.api.navigation.YoTabs;

/**
 * 应用外壳视图：设备 / AI 两个页签。
 *
 * <p>只装配与展示，不持有业务状态：设备页签的状态在
 * {@link DeviceHomeViewModel}，AI 页的状态在 {@link AiChatViewModel}。</p>
 */
final class ShellScreen {

    interface Listener {
        void onSelect(@NonNull String key);

        void onAIHistory();

        /** 设备首页底部的「检查更新」被点击，交给宿主接入更新会话。 */
        void onCheckAppUpdate();
    }

    private final AppCompatActivity activity;
    private final ShellViewModel viewModel;
    private final ViewModelProvider.Factory aiFactory;
    private final ViewModelProvider.Factory homeFactory;
    private final Listener listener;
    private final YoComponents components = new YoComponents();
    @Nullable
    private final YoTabs tabs;
    private final View root;

    private AiChatPage aiPage;
    private DeviceHomePage devicePage;
    private DeviceHomeViewModel homeViewModel;

    ShellScreen(@NonNull AppCompatActivity activity,
                @NonNull ShellViewModel viewModel,
                @NonNull ViewModelProvider.Factory aiFactory,
                @NonNull ViewModelProvider.Factory homeFactory,
                @NonNull Listener listener) {
        this.activity = activity;
        this.viewModel = viewModel;
        this.aiFactory = aiFactory;
        this.homeFactory = homeFactory;
        this.listener = listener;
        ShellUiState initial = viewModel.current();
        if (initial.tabs().size() <= 1) {
            this.tabs = null;
            this.root = createPage(initial.tabs().get(0));
        } else {
            this.tabs = createTabs(initial);
            this.root = this.tabs.getView();
            components.own(this.tabs::destroy);
        }
    }

    @NonNull
    View view() {
        return root;
    }

    void render(@NonNull ShellUiState state) {
        if (tabs != null && tabs.getSelectedId() != state.selectedTabId()) {
            tabs.setSelectedId(state.selectedTabId());
        }
    }

    void destroy() {
        components.close();
    }

    @NonNull
    private YoTabs createTabs(@NonNull ShellUiState state) {
        YoTabs.Builder builder = YoTabs.create(activity)
                .setSelectedId(state.selectedTabId())
                .setScrollable(false);
        for (ShellTabUi tab : state.tabs()) {
            CharSequence title = activity.getString(tab.titleRes());
            builder.addTab(tab.tabId(), title, tab.iconRes(), tab.selectedIconRes(),
                    createPage(tab));
        }
        YoTabs created = builder.build();
        created.setOnChangeListener((index, id) ->
                listener.onSelect(viewModel.current().keyForTab(id)));
        created.setOnContentInsetListener(this::applyBottomInset);
        applyBottomInset(created.getContentInsetPx());
        return created;
    }

    private void applyBottomInset(int px) {
        if (aiPage != null) {
            aiPage.setBottomInset(px);
        }
        if (devicePage != null) {
            devicePage.setBottomInset(px);
        }
    }

    @NonNull
    private View createPage(@NonNull ShellTabUi tab) {
        return switch (ShellDestination.fromKey(tab.key())) {
            case AI -> {
                AiChatViewModel chat = new ViewModelProvider(activity, aiFactory)
                        .get(AiChatViewModel.class);
                aiPage = new AiChatPage(activity, chat, () -> {}, listener::onAIHistory);
                components.own(aiPage::destroy);
                yield aiPage.view();
            }
            case DEVICE -> {
                homeViewModel = new ViewModelProvider(activity, homeFactory)
                        .get(DeviceHomeViewModel.class);
                devicePage = new DeviceHomePage(activity, new DeviceTabListener(homeViewModel));
                homeViewModel.uiState().observe(activity, state -> {
                    if (state != null && devicePage != null) {
                        devicePage.render(state);
                    }
                });
                homeViewModel.events().observe(activity, this::onRosterEvent);
                homeViewModel.start();
                components.own(devicePage::destroy);
                yield devicePage.view();
            }
        };
    }

    private void onRosterEvent(@NonNull DeviceHomeEvent event) {
        switch (event) {
            case DeviceHomeEvent.OpenFailed failed ->
                    YoToast.showWarning(activity,
                            activity.getString(DeviceFailureText.message(failed.failure())));
            case DeviceHomeEvent.OpenSucceeded ignored -> {
                // 连接成功后停在设备页：能力入口随台账刷新出现，不替用户跳进某个能力页。
            }
            case DeviceHomeEvent.StoreFailed ignored ->
                    YoToast.showWarning(activity, activity.getString(R.string.device_error_store));
            case DeviceHomeEvent.DeviceMissing ignored ->
                    YoToast.showWarning(activity, activity.getString(R.string.device_error_not_found));
            case DeviceHomeEvent.WriteFailed failed ->
                    YoToast.showWarning(activity,
                            activity.getString(DeviceFailureText.message(failed.failure())));
        }
    }

    private final class DeviceTabListener implements DeviceHomePage.Listener {

        private final DeviceHomeViewModel home;

        private DeviceTabListener(@NonNull DeviceHomeViewModel home) {
            this.home = home;
        }

        @Override
        public void onOpenScan() {
            activity.startActivity(ScanActivity.intent(activity));
        }

        @Override
        public void onSelectDevice(@NonNull String key) {
            home.select(key);
        }

        @Override
        public void onCancelConnect() {
            home.cancelConnect();
        }

        @Override
        public void onDeleteDevice(@NonNull String key) {
            home.forget(key);
        }

        @Override
        public void onOpenEntry(@NonNull DeviceCapabilityGroup group) {
            if (group == DeviceCapabilityGroup.RECORD) {
                activity.startActivity(RecordActivity.intent(activity));
                return;
            }
            activity.startActivity(DeviceSettingsActivity.intent(activity, group));
        }

        @Override
        public void onOpenPage(@NonNull String pageId) {
            if (DeviceHomeUiMapper.PAGE_AI_CHAT.equals(pageId)) {
                activity.startActivity(AiVoiceModelSelectActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_RTSP_PREVIEW.equals(pageId)) {
                activity.startActivity(RtspPreviewActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_AV_PROTOCOL_DEBUG.equals(pageId)) {
                activity.startActivity(AvProtocolDebugActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_AV_PARAMS_CONFIG.equals(pageId)) {
                activity.startActivity(AvParamsConfigActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_WIFI_PROVISION.equals(pageId)) {
                activity.startActivity(WifiProvisionActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_RECORDED_AUDIO.equals(pageId)) {
                activity.startActivity(RecordedAudioActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_OTA.equals(pageId)) {
                activity.startActivity(OtaActivity.intent(activity));
                return;
            }
            if (DeviceHomeUiMapper.PAGE_MTU.equals(pageId)) {
                activity.startActivity(MtuDebugActivity.intent(activity));
                return;
            }
            activity.startActivity(FindDeviceActivity.intent(activity));
        }

        @Override
        public void onQuickToggle(@NonNull String capabilityId, boolean enabled) {
            home.toggle(capabilityId, enabled);
        }

        @Override
        public void onCheckAppUpdate() {
            // 设备首页底部的「检查更新」入口：交回外壳监听，由宿主驱动更新会话。
            listener.onCheckAppUpdate();
        }

        @Override
        public void onRefreshPairedDevices() {
            home.refreshPairedDevices();
        }

        @Override
        public void onConnectPairedDevice(@NonNull String address) {
            home.connectPairedDevice(address);
        }

        @Override
        public void onDisconnectPairedDevice(@NonNull String address) {
            home.disconnectPairedDevice(address);
        }

        @Override
        public void onSetPriorityPairedDevice(@NonNull String address) {
            home.setPriorityPairedDevice(address);
        }

        @Override
        public void onForgetPairedDevice(@NonNull String address) {
            home.forgetPairedDevice(address);
        }

    }
}
