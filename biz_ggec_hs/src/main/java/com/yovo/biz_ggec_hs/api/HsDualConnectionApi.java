package com.yovo.biz_ggec_hs.api;

import androidx.annotation.NonNull;

import java.util.Optional;

/**
 * HS 双连接规范子 API：负责双设备连接状态的查询、开关控制与已配对设备管理。
 *
 * <p>与 {@link HsRecordApi} 同级，作为独立能力子域挂载在 {@code YoHsSdk.dualConnection()} 下。
 * 底层协议分包合并与操作后回读均在 biz 内部闭环，调用方只需消费统一快照与本接口。</p>
 */
public interface HsDualConnectionApi {

    /** 当前已聚合的双连接完整状态；未同步或断连时返回 {@link Optional#empty()}。 */
    @NonNull
    Optional<HsControl.Dual> current();

    /** 主动刷新双连接完整状态（开关 + 优先设备 + 已配对设备列表）。 */
    void refresh(@NonNull HsControl.Callback callback);

    /** 开启或关闭双设备连接。 */
    void setEnabled(boolean enabled, @NonNull HsControl.Callback callback);

    /** 连接指定已配对设备；成功后 biz 内部自动回读最新状态。 */
    void connectDevice(@NonNull String address, @NonNull HsControl.Callback callback);

    /** 断开指定已配对设备；成功后 biz 内部自动回读最新状态。 */
    void disconnectDevice(@NonNull String address, @NonNull HsControl.Callback callback);

    /** 将指定已配对设备设为优先连接设备；成功后 biz 内部自动回读最新状态。 */
    void setPriorityDevice(@NonNull String address, @NonNull HsControl.Callback callback);

    /** 忘记/删除指定已配对设备；成功后 biz 内部自动回读最新状态。 */
    void forgetDevice(@NonNull String address, @NonNull HsControl.Callback callback);
}
