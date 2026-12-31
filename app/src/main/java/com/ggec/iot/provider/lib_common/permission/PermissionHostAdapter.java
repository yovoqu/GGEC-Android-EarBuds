package com.ggec.iot.provider.lib_common.permission;

import android.app.Activity;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.permission.AppPermissionCapability;
import com.ggec.iot.domain.permission.AppPermissionHost;
import com.ggec.iot.domain.permission.AppPermissionOutcome;
import com.yovo.lib_common.system.permission.YoPermission;
import com.yovo.lib_common.system.permission.model.PermissionPolicy;
import com.yovo.lib_common.system.permission.model.PermissionResult;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * {@link AppPermissionHost} 的 {@code lib_common} 适配器：
 * 按能力分配独立请求码，统一桥接运行时权限弹窗与特殊访问设置页回程。
 */
final class PermissionHostAdapter implements AppPermissionHost {

    private static final int REQUEST_CODE_BASE = 0xB100;

    private final Activity host;
    private final Map<Integer, Consumer<AppPermissionOutcome>> pendingCallbacks = new HashMap<>();

    PermissionHostAdapter(@NonNull Activity host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    @Override
    public boolean isGranted(@NonNull AppPermissionCapability capability) {
        return YoPermission.isGranted(host, PermissionPolicyMapper.toPolicy(capability));
    }

    @Override
    public void request(@NonNull AppPermissionCapability capability,
                        @NonNull Consumer<AppPermissionOutcome> onResult) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(onResult, "onResult");
        PermissionPolicy policy = PermissionPolicyMapper.toPolicy(capability);
        if (YoPermission.isGranted(host, policy)) {
            onResult.accept(AppPermissionOutcome.grantedNow());
            return;
        }
        if (PermissionPolicyMapper.hasSpecialAccess(policy)) {
            YoPermission.requestSpecialAccess(host, policy, (allGranted, denied) ->
                    onResult.accept(allGranted
                            ? AppPermissionOutcome.grantedNow()
                            : AppPermissionOutcome.denied(false)));
            return;
        }
        int requestCode = requestCodeFor(capability);
        pendingCallbacks.put(requestCode, onResult);
        boolean grantedImmediately = YoPermission.requestIfNeeded(host, policy, requestCode);
        if (grantedImmediately) {
            pendingCallbacks.remove(requestCode);
            onResult.accept(AppPermissionOutcome.grantedNow());
        }
    }

    @Override
    public boolean onRequestPermissionsResult(int requestCode,
                                              @NonNull String[] permissions,
                                              @NonNull int[] grantResults) {
        PermissionResult result = YoPermission.handleRequestPermissionsResult(
                host, requestCode, permissions, grantResults);
        AppPermissionOutcome outcome = PermissionPolicyMapper.toOutcome(result);
        if (!outcome.handled()) {
            return false;
        }
        Consumer<AppPermissionOutcome> callback = pendingCallbacks.remove(requestCode);
        if (callback != null) {
            callback.accept(outcome);
        }
        return true;
    }

    @Override
    public void openAppSettings() {
        YoPermission.openAppSettings(host);
    }

    private static int requestCodeFor(@NonNull AppPermissionCapability capability) {
        return REQUEST_CODE_BASE + capability.ordinal();
    }
}
