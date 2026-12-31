package com.ggec.iot.domain.permission;

import androidx.annotation.NonNull;

/**
 * 应用级只读权限查询端口（可安全注入 ViewModel / Domain，不持有 Activity）。
 */
public interface AppPermissionChecker {

    /** 当前是否已授予指定业务能力所需的全部权限。 */
    boolean isGranted(@NonNull AppPermissionCapability capability);
}
