package com.ggec.iot.wiring;

import android.app.Activity;
import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.permission.AppPermissionChecker;
import com.ggec.iot.domain.permission.AppPermissionHost;
import com.ggec.iot.domain.update.port.UpdateUiPort;
import com.ggec.iot.platform.update.AndroidUpdateInteractions;
import com.ggec.iot.provider.biz_appupdate.AppUpdateProviders;
import com.ggec.iot.provider.lib_common.download.YoDownloadProvider;
import com.ggec.iot.provider.lib_common.log.YoLogProvider;
import com.ggec.iot.provider.lib_common.permission.PermissionProviders;
import com.ggec.iot.provider.lib_common.refresh_rate.WindowProvider;

/**
 * 进程装配根：唯一创建应用级图、唯一触碰 provider 的地方。
 */
public final class AppContainer {

    private final AppVariantHooks variantHooks;
    private final AiGraph ai;
    private final ShellGraph shell;
    private final DeviceGraph device;
    private final AgentWiring agentWiring;
    private final AppUpdateProviders appUpdate;
    private final PermissionProviders permissions;
    private final AppExecutors executors;

    public AppContainer(@NonNull Application application) {
        Context appContext = application.getApplicationContext();
        variantHooks = VariantHooksFactory.create();
        variantHooks.start(appContext);
        YoLogProvider.bootstrap(appContext, variantHooks.verboseDiagnosticsEnabled());
        WindowProvider.installHighRefresh(application);
        executors = new AppExecutors();
        permissions = new PermissionProviders(appContext);
        shell = new ShellGraph();
        device = new DeviceGraph(
                appContext, executors.deviceStore(), System::currentTimeMillis, permissions.checker());
        device.start();
        ai = new AiGraph(appContext, executors, device.agentEndpoints(), variantHooks);
        agentWiring = new AgentWiring(
                application,
                ai.agentProviders(),
                ai.settingsRepository(),
                device.agentEndpoints(),
                ai.proactiveNotificationPort());
        agentWiring.start();
        YoDownloadProvider.install(appContext);
        appUpdate = new AppUpdateProviders(appContext);
    }

    @NonNull
    public AppExecutors executors() {
        return executors;
    }

    @NonNull
    public AiGraph ai() {
        return ai;
    }

    @NonNull
    public ShellGraph shell() {
        return shell;
    }

    @NonNull
    public DeviceGraph device() {
        return device;
    }

    @NonNull
    public AppUpdateProviders appUpdate() {
        return appUpdate;
    }

    @NonNull
    public AppPermissionChecker permissionChecker() {
        return permissions.checker();
    }

    @NonNull
    public AppPermissionHost openPermissionHost(@NonNull Activity activity) {
        return permissions.openHost(activity);
    }

    @NonNull
    public UpdateUiPort openUpdateUi(@NonNull Activity activity) {
        return appUpdate.openHost(activity, new AndroidUpdateInteractions(activity));
    }

    public void release() {
        agentWiring.release();
        ai.close();
        device.release();
        variantHooks.release();
    }

    @Nullable
    public static AppContainer from(@NonNull Context context) {
        Context application = context.getApplicationContext();
        if (application instanceof ContainerOwner owner) {
            return owner.container();
        }
        return null;
    }

    public interface ContainerOwner {
        @NonNull
        AppContainer container();
    }
}
