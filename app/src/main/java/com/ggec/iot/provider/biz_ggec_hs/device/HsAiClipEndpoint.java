package com.ggec.iot.provider.biz_ggec_hs.device;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.port.AudioEarbudsAgentEndpoint;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;

import java.util.function.Supplier;

/**
 * AIClip AI 耳机（HS02 / biz_ggec_hs）终端适配器，共用 {@link AudioEarbudsAgentEndpoint} 契约实现。
 */
public final class HsAiClipEndpoint extends AudioEarbudsAgentEndpoint {

    public static final String ENDPOINT_ID = "endpoint.aiclip_hs";

    public HsAiClipEndpoint(@NonNull Supplier<ConnectionState> connectionStateSupplier) {
        this(connectionStateSupplier, null);
    }

    public HsAiClipEndpoint(
            @NonNull Supplier<ConnectionState> connectionStateSupplier,
            @Nullable DomainDeviceSkill deviceSkill) {
        super(ENDPOINT_ID, connectionStateSupplier, deviceSkill);
    }
}
