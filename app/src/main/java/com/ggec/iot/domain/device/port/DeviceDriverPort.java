package com.ggec.iot.domain.device.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.ScanResult;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 统一设备驱动端口：每个 Biz 模块（HS / WY / Record）实现一个 {@code DeviceDriverPort}。
 *
 * <p>职责严格收敛为纯粹的协议适配与链路执行：
 * 提供产品能力目录、扫描、建连/断连、显式信息拉取（{@link #fetch}）、设备主动上报快照流、
 * 控制写入与动作执行，以及可选的录音端口。不包含多设备仲裁、状态缓存或持久化逻辑。</p>
 */
public interface DeviceDriverPort {

    /** 驱动唯一标识（如 "hs" / "wy" / "record"），用于在注册表中区分不同驱动。 */
    @NonNull
    String driverId();

    /** 本驱动覆盖的产品与能力目录真源。 */
    @NonNull
    DeviceCapabilityCatalog catalog();

    /** 本驱动的录音能力端口；不支持录音的驱动返回 {@code null}。 */
    @Nullable
    default RecordPort recordPort() {
        return null;
    }

    /** 本驱动的通用 Personal Agent 终端契约（设备无关能力声明、媒体流与触发信号）；不支持返回 {@code null}。 */
    @Nullable
    default AgentEndpointPort agentEndpoint() {
        return null;
    }

    @NonNull
    DeviceSnapshot snapshot();

    @NonNull
    Subscription observe(@NonNull Consumer<DeviceSnapshot> listener);

    /** 发起一次连接；{@code onSettled} 在本次尝试到达终态（就绪或失败）时回调一次。 */
    void connect(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled);

    /** 主动断开当前链路（不伪造业务断连快照，断连态由 DeviceManagementCenter 统一驱动）。 */
    void disconnect();

    /**
     * 显式拉取指定域的设备信息。由上层 {@code DeviceInfoCenter} + {@code DeviceSyncStrategy} 调用。
     */
    void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback);

    void writeWithProgress(@NonNull String capabilityId,
                           @NonNull ControlValue value,
                           @NonNull Runnable onStarted,
                           @NonNull Consumer<DeviceWriteResult> callback);

    void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback);

    void filterModels(@NonNull Set<String> modelIds);

    void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                        @NonNull Consumer<DeviceFailure> onFailed,
                        @NonNull Runnable onFinished,
                        @NonNull Consumer<ScanResult> onRemoved);

    void stopScan();

    boolean isScanning();

    void close();
}
