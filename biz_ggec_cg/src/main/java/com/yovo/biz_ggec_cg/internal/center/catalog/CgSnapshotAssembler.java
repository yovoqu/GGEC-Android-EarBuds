package com.yovo.biz_ggec_cg.internal.center.catalog;

import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgControl.Value;
import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.api.CgDevice.Capability;
import com.yovo.biz_ggec_cg.internal.center.interact.CgCapabilityMap;
import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgDevModels;

import java.util.EnumMap;
import java.util.Map;

/** Accumulates DEV facts into an immutable {@link CgDevice.Snapshot}. */
public final class CgSnapshotAssembler {

    private CgControl.State state = CgControl.State.IDLE;
    private int battery = -1;
    private int charger = -1;
    private CgDevice.Info info = CgDevice.Info.unknown();
    private final Map<Capability, Value> values = new EnumMap<>(Capability.class);

    public synchronized void reset() {
        this.state = CgControl.State.IDLE;
        this.battery = -1;
        this.charger = -1;
        this.info = CgDevice.Info.unknown();
        this.values.clear();
    }

    public synchronized void connection(CgControl.State value) {
        this.state = value;
    }

    public synchronized void applyInfo(CgDevModels.Info model) {
        this.battery = model.battery();
        this.charger = model.charger();
        this.info = new CgDevice.Info(model.firmware(), model.emmcFirmware(), model.ispVersion(),
                model.model(), model.sn(), model.btAddr(), model.btName(), model.time());
        if (model.battery() >= 0) {
            values.put(Capability.BATTERY, new Value.Level(model.battery()));
        }
        if (model.charger() >= 0) {
            values.put(Capability.CHARGER, new Value.Level(model.charger()));
        }
    }

    public synchronized void applyBattery(int level) {
        this.battery = level;
        if (level >= 0) {
            values.put(Capability.BATTERY, new Value.Level(level));
        }
    }

    public synchronized void applyCharger(int stateValue) {
        this.charger = stateValue;
        if (stateValue >= 0) {
            values.put(Capability.CHARGER, new Value.Level(stateValue));
        }
    }

    public synchronized void applyDevRead(int cmd, Object parsed) {
        if (parsed instanceof CgDevModels.IntValue intVal && intVal.value() >= 0) {
            int raw = intVal.value();
            switch (cmd) {
                case 9 -> values.put(Capability.GAME_MODE, new Value.Toggle(raw != 0));
                case 11 -> values.put(Capability.PRIVACY_MODE,
                        new Value.Choice(CgCapabilityMap.optionIdOf(Capability.PRIVACY_MODE, raw)));
                case 13 -> values.put(Capability.WEAR_DETECT, new Value.Toggle(raw != 0));
                case 16 -> values.put(Capability.AUTO_PHOTO, new Value.Toggle(raw != 0));
                default -> { }
            }
        }
    }

    public synchronized void applyWrite(Capability capability, Value value) {
        if (capability != null && value != null) {
            values.put(capability, value);
        }
    }

    public synchronized CgDevice.Snapshot snapshot() {
        return new CgDevice.Snapshot(state, new CgDevice.Battery(battery, charger), info,
                Map.copyOf(values));
    }
}
