package com.ggec.iot.domain.device.center.strategy;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.RefreshScope;

/**
 * 设备同步与状态管理策略接口。
 *
 * <p>不同机型/系列（HS 双模耳机、WY 经典耳机、Record 录播挂件等）拥有不同的首次拉取顺序、
 * 重试策略、按需刷新策略与主动上报联动策略，均通过本接口解耦并由每台设备的
 * {@code DeviceInfoCenter} 驱动执行。</p>
 */
public interface DeviceSyncStrategy {

    boolean supports(@NonNull String modelId);

    /** 首次连接就绪（READY）时触发：编排首帧设备信息拉取流程。 */
    void onConnected(@NonNull SyncContext context);

    /** 手动刷新或进入特定功能页（如双连接页、录音列表页）时触发。 */
    void onRefresh(@NonNull RefreshScope scope, @NonNull SyncContext context);

    /** 设备主动上报合入快照后的可选联动钩子。 */
    default void onSnapshotUpdated(@NonNull DeviceInfoSnapshot snapshot, @NonNull SyncContext context) {
    }
}
