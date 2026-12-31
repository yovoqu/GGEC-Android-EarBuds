package com.ggec.iot.domain.permission;

/**
 * 统一权限请求结果投影：是否由本请求处理、是否已全部授予、是否存在被永久拒绝项。
 */
public record AppPermissionOutcome(boolean handled, boolean granted, boolean permanentlyDenied) {

    public static AppPermissionOutcome grantedNow() {
        return new AppPermissionOutcome(true, true, false);
    }

    public static AppPermissionOutcome denied(boolean permanentlyDenied) {
        return new AppPermissionOutcome(true, false, permanentlyDenied);
    }
}
