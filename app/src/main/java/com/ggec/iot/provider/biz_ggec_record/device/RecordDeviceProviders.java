package com.ggec.iot.provider.biz_ggec_record.device;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.ggec.iot.provider.biz_ggec_record.RecordPortAdapter;
import com.ggec.iot.provider.biz_ggec_record.record.RecordAvRecordPort;
import com.ggec.iot.provider.lib_device_skill.DeviceSkillDomainAdapter;
import com.yovo.biz_ggec_record.YoRecordSdk;
import com.yovo.biz_ggec_record.api.RecordRuntime;

import java.util.Objects;

/**
 * 进程内唯一的 {@link YoRecordSdk} 实例持有者。
 * 统一对外提供 {@link DeviceDriverPort} 以及供 {@code record/ui/*} 复用的
 * {@link RecordControlPort} / {@link RecordScanPort}，彻底消除双 SDK 实例。
 */
public final class RecordDeviceProviders {

    private final RecordRuntime runtime;
    private final RecordAgentEndpoint agentEndpoint;
    private final RecordDeviceDriver driver;
    private final RecordPortAdapter portAdapter;

    private RecordDeviceProviders(@NonNull RecordRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        RecordCapabilityCatalogAdapter catalog = new RecordCapabilityCatalogAdapter();
        RecordAvRecordPort record = new RecordAvRecordPort();
        this.agentEndpoint = new RecordAgentEndpoint(
                runtime, DeviceSkillDomainAdapter.adapt(runtime.deviceSkill()));
        this.driver = new RecordDeviceDriver(runtime, catalog, record, agentEndpoint);
        this.portAdapter = new RecordPortAdapter(runtime);
    }

    @NonNull
    public static RecordDeviceProviders open(@NonNull Context context) {
        return new RecordDeviceProviders(YoRecordSdk.open(context));
    }

    @NonNull
    public DeviceDriverPort driver() {
        return driver;
    }

    @NonNull
    public RecordControlPort recordControlPort() {
        return portAdapter;
    }

    @NonNull
    public RecordScanPort recordScanPort() {
        return portAdapter;
    }

    public void close() {
        agentEndpoint.close();
        driver.close();
        runtime.close();
    }
}
