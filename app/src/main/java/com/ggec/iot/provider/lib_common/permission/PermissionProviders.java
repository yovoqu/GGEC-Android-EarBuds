package com.ggec.iot.provider.lib_common.permission;

import android.app.Activity;
import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.permission.AppPermissionChecker;
import com.ggec.iot.domain.permission.AppPermissionHost;
import com.yovo.lib_common.system.permission.YoPermission;

import java.util.Objects;

/**
 * {@code lib_common} 权限域唯一 Provider 装配入口：
 * 进程级只读查询端口（{@link #checker()}）与 Activity 级宿主请求端口（{@link #openHost(Activity)}）
 * 统一从本实例派生，SDK 类型不跨出本包。
 */
public final class PermissionProviders {

    private final AppPermissionChecker checker;

    public PermissionProviders(@NonNull Context context) {
        Context appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        this.checker = capability -> YoPermission.isGranted(
                appContext, PermissionPolicyMapper.toPolicy(capability));
    }

    /** 应用级只读权限查询端口（可安全注入 ViewModel / Domain）。 */
    @NonNull
    public AppPermissionChecker checker() {
        return checker;
    }

    /** 为宿主 Activity 打开统一权限请求接缝。 */
    @NonNull
    public AppPermissionHost openHost(@NonNull Activity host) {
        return new PermissionHostAdapter(host);
    }
}
