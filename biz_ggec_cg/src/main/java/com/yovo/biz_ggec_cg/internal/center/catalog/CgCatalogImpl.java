package com.yovo.biz_ggec_cg.internal.center.catalog;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.api.CgDevice.Capability;
import com.yovo.biz_ggec_cg.api.CgDevice.Feature;
import com.yovo.biz_ggec_cg.api.CgDevice.Form;
import com.yovo.biz_ggec_cg.api.CgDevice.Group;
import com.yovo.biz_ggec_cg.api.CgDevice.Option;
import com.yovo.biz_ggec_cg.api.CgDevice.Range;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * CG01 capability catalog: the single source of truth for projects, models, capabilities and how
 * each capability is presented. Slice 1 covers the DEV (device configuration) group.
 */
public final class CgCatalogImpl {

    public static final String PROJECT_CG = "CG";
    public static final String PROJECT_CG_NAME = "CG 系列";
    public static final String MODEL_CG01 = "CG01";
    public static final String MODEL_CG01_NAME = "CG01";

    private final Map<String, CgDevice.Product> products = new LinkedHashMap<>();
    private final Map<Capability, Feature> features = new LinkedHashMap<>();

    public CgCatalogImpl() {
        Set<Capability> cg01 = EnumSet.of(
                Capability.CONNECTION, Capability.DEVICE_INFO, Capability.BATTERY, Capability.CHARGER,
                Capability.TIME, Capability.BACKLIGHT, Capability.LANGUAGE, Capability.EQ_MODE,
                Capability.GAME_MODE, Capability.PROMPT_VOLUME, Capability.STANDBY_TIME,
                Capability.PRIVACY_MODE, Capability.STORAGE, Capability.WEAR_DETECT,
                Capability.BLUETOOTH_NAME, Capability.INDICATOR_LIGHT, Capability.AUTO_PHOTO,
                Capability.FACTORY_RESET);
        products.put(MODEL_CG01, new CgDevice.Product(
                MODEL_CG01, MODEL_CG01_NAME, PROJECT_CG, CgDevice.Type.GLASSES, cg01));

        gate(Capability.CONNECTION, "连接", Group.DEVICE);
        gate(Capability.DEVICE_INFO, "设备信息", Group.ABOUT);
        gate(Capability.BATTERY, "电量", Group.ABOUT);
        gate(Capability.CHARGER, "充电状态", Group.ABOUT);
        action(Capability.TIME, "设备时间", Group.DEVICE);
        level(Capability.BACKLIGHT, "屏幕亮度", Group.DEVICE, 0, 255, 1);
        choice(Capability.LANGUAGE, "系统语言", Group.DEVICE,
                new Option("ZH", "中文"), new Option("EN", "English"));
        choice(Capability.EQ_MODE, "EQ 模式", Group.DEVICE,
                new Option("DEFAULT", "默认"), new Option("BASS_BOOST", "低音增强"),
                new Option("TREBLE_BOOST", "高音增强"), new Option("VOCAL_BOOST", "人声增强"));
        toggle(Capability.GAME_MODE, "游戏模式", Group.DEVICE);
        level(Capability.PROMPT_VOLUME, "提示音量", Group.DEVICE, 0, 255, 1);
        level(Capability.STANDBY_TIME, "待机时间", Group.DEVICE, 0, 255, 1);
        choice(Capability.PRIVACY_MODE, "隐私模式", Group.DEVICE,
                new Option("STANDARD", "标准"), new Option("PRIVACY", "隐私"), new Option("OUTDOOR", "户外"));
        gate(Capability.STORAGE, "录音存储空间", Group.DEVICE);
        toggle(Capability.WEAR_DETECT, "佩戴检测", Group.DEVICE);
        action(Capability.BLUETOOTH_NAME, "蓝牙名称", Group.DEVICE);
        choice(Capability.INDICATOR_LIGHT, "指示灯", Group.DEVICE,
                new Option("AUTO", "自动"), new Option("LOW", "低"),
                new Option("MID", "中"), new Option("HIGH", "高"));
        toggle(Capability.AUTO_PHOTO, "自动拍照", Group.DEVICE);
        action(Capability.FACTORY_RESET, "恢复出厂设置", Group.DEVICE);
    }

    @NonNull
    public List<CgDevice.Project> projects() {
        return List.of(new CgDevice.Project(PROJECT_CG, PROJECT_CG_NAME));
    }

    @NonNull
    public List<CgDevice.Product> models() {
        return List.copyOf(products.values());
    }

    @NonNull
    public CgDevice.Product product(@NonNull String modelId) {
        CgDevice.Product p = products.get(modelId.toUpperCase());
        if (p == null) {
            return new CgDevice.Product(modelId, modelId, PROJECT_CG, CgDevice.Type.GLASSES, Set.of());
        }
        return p;
    }

    public boolean supports(@NonNull String modelId, @NonNull Capability capability) {
        return product(modelId).capabilities().contains(capability);
    }

    @NonNull
    public Feature feature(@NonNull String modelId, @NonNull Capability capability) {
        Feature f = features.get(capability);
        if (f != null) {
            return f;
        }
        return new Feature(capability, capability.name(), Group.DEVICE, Form.GATE, List.of(), Optional.empty());
    }

    private void gate(Capability capability, String title, Group group) {
        features.put(capability, new Feature(capability, title, group, Form.GATE, List.of(), Optional.empty()));
    }

    private void action(Capability capability, String title, Group group) {
        features.put(capability, new Feature(capability, title, group, Form.ACTION, List.of(), Optional.empty()));
    }

    private void toggle(Capability capability, String title, Group group) {
        features.put(capability, new Feature(capability, title, group, Form.TOGGLE, List.of(), Optional.empty()));
    }

    private void choice(Capability capability, String title, Group group, Option... options) {
        features.put(capability, new Feature(capability, title, group, Form.CHOICE,
                List.of(options), Optional.empty()));
    }

    private void level(Capability capability, String title, Group group, int min, int max, int step) {
        features.put(capability, new Feature(capability, title, group, Form.LEVEL, List.of(),
                Optional.of(Range.of(min, max, step))));
    }

    @NonNull
    public List<Option> allOptions(Capability capability) {
        Feature f = features.get(capability);
        return f == null ? new ArrayList<>() : new ArrayList<>(f.options());
    }
}
