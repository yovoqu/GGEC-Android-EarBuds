package com.ggec.iot.provider.lib_common.permission;

import android.os.Build;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.permission.AppPermissionCapability;
import com.ggec.iot.domain.permission.AppPermissionOutcome;
import com.yovo.lib_common.system.permission.model.Permission;
import com.yovo.lib_common.system.permission.model.PermissionPolicy;
import com.yovo.lib_common.system.permission.model.PermissionResult;

import java.util.List;
import java.util.Objects;

/**
 * 权限域类型翻译器：在应用领域能力 {@link AppPermissionCapability} 与
 * {@code lib_common} 权限策略 {@link PermissionPolicy} / 结果 {@link PermissionResult} 之间做纯映射。
 */
final class PermissionPolicyMapper {

    private PermissionPolicyMapper() {
    }

    @NonNull
    static PermissionPolicy toPolicy(@NonNull AppPermissionCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return switch (capability) {
            case BLE_DEVICE_SCAN -> PermissionPolicy.BLE_SCAN_WITH_LOCATION;
            case WIFI_SCAN -> PermissionPolicy.WIFI_SCAN;
            case MICROPHONE -> PermissionPolicy.MICROPHONE;
            case FILE_STORAGE -> PermissionPolicy.STORAGE_WRITE;
        };
    }

    static boolean hasSpecialAccess(@NonNull PermissionPolicy policy) {
        List<Permission> required = policy.requiredFor(Build.VERSION.SDK_INT);
        for (Permission permission : required) {
            if (permission.isSpecialAccess()) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    static AppPermissionOutcome toOutcome(@NonNull PermissionResult result) {
        return new AppPermissionOutcome(
                result.handled(), result.allGranted(), result.hasPermanentlyDenied());
    }
}
