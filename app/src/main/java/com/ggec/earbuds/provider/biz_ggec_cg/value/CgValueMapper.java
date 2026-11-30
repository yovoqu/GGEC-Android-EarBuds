package com.ggec.earbuds.provider.biz_ggec_cg.value;

import com.ggec.earbuds.domain.device.model.CapabilityOption;
import com.ggec.earbuds.domain.device.model.ControlRange;
import com.ggec.earbuds.domain.device.model.ControlValue;
import com.ggec.earbuds.domain.device.model.DeviceCapabilityGroup;
import com.ggec.earbuds.domain.device.model.DeviceCapabilityKind;
import com.ggec.earbuds.domain.device.model.DeviceCapabilityView;
import com.ggec.earbuds.domain.device.model.DeviceFailure;
import com.ggec.earbuds.domain.device.model.DeviceState;
import com.ggec.earbuds.domain.device.model.DeviceWriteResult;
import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgDevice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** CG01 biz contract -> APP domain vocabulary. Single mapping point, exhaustive switches. */
public final class CgValueMapper {

    private CgValueMapper() {
    }

    public static Optional<CgDevice.Capability> capabilityOf(String capabilityId) {
        if (capabilityId == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(CgDevice.Capability.valueOf(capabilityId));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    // ---- descriptor ----

    public static DeviceCapabilityView toCapabilityView(CgDevice.Feature descriptor) {
        return new DeviceCapabilityView(
                descriptor.capability().name(),
                descriptor.title(),
                toGroup(descriptor.group()),
                toKind(descriptor.kind()),
                toOptions(descriptor.options()),
                toRange(descriptor.range()));
    }

    public static DeviceCapabilityGroup toGroup(CgDevice.Group group) {
        return switch (group) {
            case DEVICE -> DeviceCapabilityGroup.FUNCTION;
            case CAMERA -> DeviceCapabilityGroup.FUNCTION;
            case RECORD -> DeviceCapabilityGroup.RECORD;
            case AI -> DeviceCapabilityGroup.AI;
            case NETWORK -> DeviceCapabilityGroup.FUNCTION;
            case ABOUT -> DeviceCapabilityGroup.ABOUT;
        };
    }

    public static DeviceCapabilityKind toKind(CgDevice.Form kind) {
        return switch (kind) {
            case TOGGLE -> DeviceCapabilityKind.TOGGLE;
            case LEVEL -> DeviceCapabilityKind.LEVEL;
            case CHOICE -> DeviceCapabilityKind.CHOICE;
            case ACTION -> DeviceCapabilityKind.ACTION;
            case GATE -> DeviceCapabilityKind.GATE;
        };
    }

    public static List<CapabilityOption> toOptions(List<CgDevice.Option> options) {
        List<CapabilityOption> mapped = new ArrayList<>(options.size());
        for (CgDevice.Option option : options) {
            mapped.add(new CapabilityOption(option.optionId(), option.title()));
        }
        return List.copyOf(mapped);
    }

    public static Optional<ControlRange> toRange(Optional<CgDevice.Range> range) {
        return range.map(r -> new ControlRange(r.min(), r.max(), r.step(), r.neutral()));
    }

    // ---- values ----

    /** Snapshot values -> DeviceState. */
    public static DeviceState toDeviceState(Map<CgDevice.Capability, CgControl.Value> values) {
        Map<String, ControlValue> mapped = new LinkedHashMap<>();
        for (Map.Entry<CgDevice.Capability, CgControl.Value> entry : values.entrySet()) {
            ControlValue converted = toControlValue(entry.getValue());
            if (converted != null) {
                mapped.put(entry.getKey().name(), converted);
            }
        }
        return new DeviceState(mapped);
    }

    public static ControlValue toControlValue(CgControl.Value value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case CgControl.Value.Toggle toggle -> new ControlValue.Toggle(toggle.enabled());
            case CgControl.Value.Level level -> new ControlValue.Level(level.value());
            case CgControl.Value.Choice choice -> new ControlValue.Choice(choice.optionId());
            case CgControl.Value.Text ignored -> null;
        };
    }

    /** APP control value -> biz control value (no protocol indices in provider). */
    public static CgControl.Value toCgControlValue(ControlValue value) {
        return switch (value) {
            case ControlValue.Toggle toggle -> new CgControl.Value.Toggle(toggle.enabled());
            case ControlValue.Level level -> new CgControl.Value.Level(level.value());
            case ControlValue.Choice choice -> new CgControl.Value.Choice(choice.optionId());
            case ControlValue.Curve curve -> new CgControl.Value.Level(0);
        };
    }

    // ---- failure / result ----

    public static DeviceFailure toFailure(CgControl.Failure failure) {
        if (failure == null) {
            return DeviceFailure.DEVICE_ERROR;
        }
        return switch (failure) {
            case NOT_READY -> DeviceFailure.NOT_READY;
            case CONNECT_FAILED -> DeviceFailure.DEVICE_ERROR;
            case DEVICE_NOT_FOUND -> DeviceFailure.DEVICE_NOT_FOUND;
            case PROTOCOL_ERROR -> DeviceFailure.DEVICE_ERROR;
            case TIMEOUT -> DeviceFailure.TIMEOUT;
            case IO -> DeviceFailure.INTERNAL_ERROR;
            case UNSUPPORTED -> DeviceFailure.UNSUPPORTED_CAPABILITY;
            case INVALID_ARGUMENT -> DeviceFailure.INTERNAL_ERROR;
            case INTERNAL -> DeviceFailure.INTERNAL_ERROR;
        };
    }

    public static DeviceWriteResult toWriteResult(CgControl.ResultCode code, String message) {
        return switch (code) {
            case SUCCESS -> new DeviceWriteResult.Ok();
            case FAILED -> new DeviceWriteResult.Failed(DeviceFailure.DEVICE_ERROR);
            case TIMEOUT -> new DeviceWriteResult.Failed(DeviceFailure.TIMEOUT);
            case UNSUPPORTED -> new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY);
        };
    }
}
