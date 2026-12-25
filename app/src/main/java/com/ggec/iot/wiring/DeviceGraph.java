package com.ggec.iot.wiring;

import android.app.Activity;
import android.content.Context;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.viewmodel.CreationExtras;

import com.ggec.iot.data.device.roster.DeviceRosterRepositoryImpl;
import com.ggec.iot.data.store.FileDocumentStore;
import com.ggec.iot.domain.device.center.DeviceDriverRegistry;
import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.center.DeviceScanner;
import com.ggec.iot.domain.device.center.strategy.DeviceSyncStrategyRegistry;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.DeviceRosterRepository;
import com.ggec.iot.domain.device.port.ScanPermissionPort;
import com.ggec.iot.domain.device.port.ScanPermissionRequest;
import com.ggec.iot.domain.device.usecase.CloseDevice;
import com.ggec.iot.domain.device.usecase.ForgetDevice;
import com.ggec.iot.domain.device.usecase.ListDeviceEntries;
import com.ggec.iot.domain.device.usecase.ObserveActiveDevice;
import com.ggec.iot.domain.device.usecase.ObserveDeviceInfo;
import com.ggec.iot.domain.device.usecase.ObserveDeviceRoster;
import com.ggec.iot.domain.device.usecase.OpenDevice;
import com.ggec.iot.domain.device.usecase.RenameDevice;
import com.ggec.iot.domain.device.usecase.RunDeviceAction;
import com.ggec.iot.domain.device.usecase.ScanDevices;
import com.ggec.iot.domain.device.usecase.SyncDeviceInfo;
import com.ggec.iot.domain.device.usecase.WriteDeviceControl;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.ggec.iot.platform.device.AndroidPcmPlayback;
import com.ggec.iot.provider.biz_ggec_hs.device.HsDeviceProviders;
import com.ggec.iot.provider.biz_ggec_record.device.RecordDeviceProviders;
import com.ggec.iot.provider.biz_ggec_wy.device.WyDeviceProviders;
import com.ggec.iot.provider.lib_common.permission.BluetoothScanPermission;
import com.ggec.iot.provider.lib_common.permission.BluetoothScanPermissionRequest;
import com.ggec.iot.ui.device.find.FindDeviceViewModel;
import com.ggec.iot.ui.device.home.DeviceHomeUiMapper;
import com.ggec.iot.ui.device.home.DeviceHomeViewModel;
import com.ggec.iot.ui.device.record.RecordViewModel;
import com.ggec.iot.ui.device.scan.ScanViewModel;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiMapper;
import com.ggec.iot.ui.device.settings.DeviceSettingsViewModel;
import com.ggec.iot.ui.device.settings.SettingsSectionFactory;

import java.io.File;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/**
 * 纯粹的设备功能装配根：
 * Provider（HS / WY / Record 单实例） → {@link DeviceDriverRegistry} / {@link DeviceScanner}
 * → {@link DeviceManagementCenter}（每台设备一个 {@code DeviceInfoCenter} + 设备策略）
 * → UseCases → ViewModel Factories。
 */
public final class DeviceGraph {

    private final Context appContext;
    private final WyDeviceProviders wyProviders;
    private final HsDeviceProviders hsProviders;
    private final RecordDeviceProviders recordProviders;
    private final DeviceDriverRegistry driverRegistry;
    private final DeviceManagementCenter center;
    private final DeviceScanner scanner;

    private final ObserveDeviceRoster observeRoster;
    private final ObserveActiveDevice observeActive;
    private final ObserveDeviceInfo observeDeviceInfo;
    private final OpenDevice openDevice;
    private final CloseDevice closeDevice;
    private final ForgetDevice forgetDevice;
    private final RenameDevice renameDevice;
    private final SyncDeviceInfo syncDeviceInfo;
    private final WriteDeviceControl writeControl;
    private final RunDeviceAction runAction;
    private final ScanDevices scanDevices;
    private final ListDeviceEntries listEntries;
    private final ScanPermissionPort scanPermission;

    private final DeviceHomeUiMapper homeMapper;
    private final DeviceSettingsUiMapper settingsMapper =
            new DeviceSettingsUiMapper(new SettingsSectionFactory());

    public DeviceGraph(@NonNull Context appContext,
                       @NonNull Executor storeExecutor,
                       @NonNull LongSupplier clock) {
        Context app = appContext.getApplicationContext();
        this.appContext = app;
        this.wyProviders = WyDeviceProviders.open(app);
        this.hsProviders = HsDeviceProviders.open(app);
        this.recordProviders = RecordDeviceProviders.open(app);

        this.driverRegistry = new DeviceDriverRegistry(List.of(
                wyProviders.driver(),
                hsProviders.driver(),
                recordProviders.driver()));
        DeviceRosterRepository rosterRepo = new DeviceRosterRepositoryImpl(
                new FileDocumentStore(new File(app.getFilesDir(), "devices")),
                "roster.json",
                Objects.requireNonNull(storeExecutor, "storeExecutor"));
        this.center = new DeviceManagementCenter(
                rosterRepo,
                driverRegistry,
                DeviceSyncStrategyRegistry.createDefault(),
                Objects.requireNonNull(clock, "clock"));
        this.scanner = new DeviceScanner(driverRegistry);

        this.observeRoster = new ObserveDeviceRoster(center);
        this.observeActive = new ObserveActiveDevice(center);
        this.observeDeviceInfo = new ObserveDeviceInfo(center);
        this.openDevice = new OpenDevice(center);
        this.closeDevice = new CloseDevice(center);
        this.forgetDevice = new ForgetDevice(center);
        this.renameDevice = new RenameDevice(center);
        this.syncDeviceInfo = new SyncDeviceInfo(center);
        this.writeControl = new WriteDeviceControl(center);
        this.runAction = new RunDeviceAction(center);
        this.scanDevices = new ScanDevices(scanner);
        this.listEntries = new ListDeviceEntries(driverRegistry);
        this.scanPermission = new BluetoothScanPermission(app);
        this.homeMapper = new DeviceHomeUiMapper(driverRegistry);
    }

    public void start() {
        // DeviceManagementCenter 已在构造期完成台账加载与驱动订阅；保留生命周期钩子。
    }

    @NonNull
    public ViewModelProvider.Factory homeFactory() {
        return new Factory<>(DeviceHomeViewModel.class,
                () -> new DeviceHomeViewModel(
                        observeRoster,
                        listEntries,
                        openDevice,
                        closeDevice,
                        syncDeviceInfo,
                        forgetDevice,
                        runAction,
                        writeControl,
                        homeMapper));
    }

    @NonNull
    public ViewModelProvider.Factory scanFactory() {
        return new Factory<>(ScanViewModel.class,
                () -> new ScanViewModel(scanDevices, openDevice, driverRegistry, scanPermission));
    }

    @NonNull
    public RecordControlPort recordControlPort() {
        return recordProviders.recordControlPort();
    }

    @NonNull
    public RecordScanPort recordScanPort() {
        return recordProviders.recordScanPort();
    }

    /** 所有已注册的设备无关 Personal Agent 终端（含多模态穿戴与 AIClip HS02/WY01 AI 耳机）。 */
    @NonNull
    public List<AgentEndpointPort> agentEndpoints() {
        List<AgentEndpointPort> endpoints = new java.util.ArrayList<>();
        for (com.ggec.iot.domain.device.port.DeviceDriverPort driver : List.of(
                wyProviders.driver(),
                hsProviders.driver(),
                recordProviders.driver())) {
            AgentEndpointPort endpoint = driver.agentEndpoint();
            if (endpoint != null) {
                endpoints.add(endpoint);
            }
        }
        return List.copyOf(endpoints);
    }

    @NonNull
    public ViewModelProvider.Factory recordFactory() {
        return new Factory<>(RecordViewModel.class,
                () -> new RecordViewModel(
                        center,
                        observeActive,
                        new AndroidPcmPlayback(appContext),
                        new MainThreadTicker(),
                        SystemClock::elapsedRealtime,
                        driverRegistry));
    }

    @NonNull
    public ViewModelProvider.Factory settingsFactory(@NonNull DeviceCapabilityGroup group) {
        return new Factory<>(DeviceSettingsViewModel.class,
                () -> new DeviceSettingsViewModel(
                        group,
                        driverRegistry,
                        observeActive,
                        writeControl,
                        runAction,
                        forgetDevice,
                        settingsMapper));
    }

    @NonNull
    public ViewModelProvider.Factory findFactory() {
        return new Factory<>(FindDeviceViewModel.class,
                () -> new FindDeviceViewModel(observeActive, runAction));
    }

    @NonNull
    public ScanPermissionRequest scanPermissionRequest(@NonNull Activity host) {
        return new BluetoothScanPermissionRequest(host);
    }

    public void release() {
        scanner.stopScan();
        center.close();
        wyProviders.close();
        hsProviders.close();
        recordProviders.close();
    }

    @NonNull
    ObserveDeviceInfo observeDeviceInfo() {
        return observeDeviceInfo;
    }

    @NonNull
    RenameDevice renameDevice() {
        return renameDevice;
    }

    private interface Builder<T extends ViewModel> {
        T create();
    }

    private static final class Factory<T extends ViewModel> implements ViewModelProvider.Factory {

        private final Class<T> type;
        private final Builder<T> builder;

        private Factory(Class<T> type, Builder<T> builder) {
            this.type = type;
            this.builder = builder;
        }

        @NonNull
        @Override
        public <M extends ViewModel> M create(@NonNull Class<M> modelClass,
                                              @NonNull CreationExtras extras) {
            if (!type.equals(modelClass)) {
                throw new IllegalArgumentException("Unknown model: " + modelClass.getName());
            }
            return modelClass.cast(builder.create());
        }
    }
}
