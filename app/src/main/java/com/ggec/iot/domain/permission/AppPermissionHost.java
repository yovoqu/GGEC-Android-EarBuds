package com.ggec.iot.domain.permission;

import androidx.annotation.NonNull;

import java.util.function.Consumer;

/**
 * Activity 级统一权限宿主端口：屏蔽运行时权限弹窗与特殊访问设置页（如所有文件访问）的平台差异。
 *
 * <p>页面层（UI）只通过本接口查询和申请权限，不得直接接触 {@code Manifest.permission}、
 * {@code ActivityCompat.requestPermissions}、{@code Environment.isExternalStorageManager}
 * 或 {@code lib_common} 权限 SDK。</p>
 */
public interface AppPermissionHost {

    /** 当前是否已授予指定能力所需全部权限（只查询，不弹窗）。 */
    boolean isGranted(@NonNull AppPermissionCapability capability);

    /**
     * 申请指定能力所需权限并在结果确定后回调 {@code onResult}：
     * <ul>
     *   <li>若已全部授予：立即同步回调 {@link AppPermissionOutcome#grantedNow()}；</li>
     *   <li>若缺失运行时权限：弹出系统授权框，结果经 {@link #onRequestPermissionsResult} 回传并回调；</li>
     *   <li>若缺失特殊访问权限（如 Android 11+ 所有文件访问）：拉起系统设置页，返回前台后自动校验并回调。</li>
     * </ul>
     */
    void request(@NonNull AppPermissionCapability capability,
                 @NonNull Consumer<AppPermissionOutcome> onResult);

    /**
     * 转发 {@code Activity#onRequestPermissionsResult}。
     *
     * @return {@code true} 表示本次回调属于本宿主并已分发。
     */
    boolean onRequestPermissionsResult(int requestCode,
                                       @NonNull String[] permissions,
                                       @NonNull int[] grantResults);

    /** 跳转系统应用详情设置页（权限被永久拒绝时引导手动开启）。 */
    void openAppSettings();
}
