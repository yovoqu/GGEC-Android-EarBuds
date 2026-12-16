package com.ggec.iot.ui.device.home;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.ui.device.WriteState;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 设备首页界面状态（不可变）。
 *
 * <p>正文按 HarmonyOS 智慧生活的大标题版块组织：设备连接中心 / 声音 / 交互 / 佩戴 / 更多。
 * 每个版块是一组 {@link Card}：入口卡（带右箭头，可整列/半列）或开关卡（右侧原生开关）。
 * 版块顺序与内容由 {@link DeviceHomeUiMapper} 决定，视图只按 {@code sections} 渲染。</p>
 */
public record DeviceHomeUiState(@NonNull String title,
                                @NonNull String subtitle,
                                @NonNull List<Choice> devices,
                                @NonNull List<Section> sections,
                                @NonNull Optional<DualConnectionPanel> dualConnection,
                                @NonNull BatterySnapshot battery,
                                @NonNull List<BatterySlot> batterySlots,
                                @NonNull HeroVisual heroVisual,
                                int temperatureStatus,
                                @StringRes int statusTextRes,
                                boolean statusOnline,
                                @StringRes int emptyTitleRes,
                                @StringRes int emptyBodyRes) {

    public DeviceHomeUiState(@NonNull String title,
                             @NonNull String subtitle,
                             @NonNull List<Choice> devices,
                             @NonNull List<Section> sections,
                             @NonNull BatterySnapshot battery,
                             @NonNull List<BatterySlot> batterySlots,
                             @NonNull HeroVisual heroVisual,
                             int temperatureStatus,
                             @StringRes int statusTextRes,
                             boolean statusOnline,
                             @StringRes int emptyTitleRes,
                             @StringRes int emptyBodyRes) {
        this(title, subtitle, devices, sections, Optional.empty(), battery, batterySlots,
                heroVisual, temperatureStatus, statusTextRes, statusOnline,
                emptyTitleRes, emptyBodyRes);
    }

    public DeviceHomeUiState(@NonNull String title,
                             @NonNull String subtitle,
                             @NonNull List<Choice> devices,
                             @NonNull List<Section> sections,
                             @NonNull BatterySnapshot battery,
                             @StringRes int statusTextRes,
                             boolean statusOnline,
                             @StringRes int emptyTitleRes,
                             @StringRes int emptyBodyRes) {
        this(title, subtitle, devices, sections, Optional.empty(), battery, List.of(),
                DeviceHeroVisuals.resolve(null, null), DeviceExtras.UNKNOWN_INT,
                statusTextRes, statusOnline, emptyTitleRes, emptyBodyRes);
    }

    public DeviceHomeUiState(@NonNull String title,
                             @NonNull String subtitle,
                             @NonNull List<Choice> devices,
                             @NonNull List<Section> sections,
                             @NonNull BatterySnapshot battery,
                             @NonNull List<BatterySlot> batterySlots,
                             @NonNull HeroVisual heroVisual,
                             @StringRes int statusTextRes,
                             boolean statusOnline,
                             @StringRes int emptyTitleRes,
                             @StringRes int emptyBodyRes) {
        this(title, subtitle, devices, sections, Optional.empty(), battery, batterySlots,
                heroVisual, DeviceExtras.UNKNOWN_INT,
                statusTextRes, statusOnline, emptyTitleRes, emptyBodyRes);
    }

    public DeviceHomeUiState {
        title = title == null ? "" : title;
        subtitle = subtitle == null ? "" : subtitle;
        devices = devices == null ? List.of() : List.copyOf(devices);
        sections = sections == null ? List.of() : List.copyOf(sections);
        dualConnection = dualConnection == null ? Optional.empty() : dualConnection;
        battery = battery == null ? BatterySnapshot.unknown() : battery;
        batterySlots = batterySlots == null ? List.of() : List.copyOf(batterySlots);
        heroVisual = heroVisual == null ? DeviceHeroVisuals.resolve(null, null) : heroVisual;
    }

    /** 首页「设备连接中心」横向双连接设备面板状态。 */
    public record DualConnectionPanel(boolean loaded,
                                      boolean dualEnabled,
                                      @NonNull String priorityAddress,
                                      @NonNull List<PairedDeviceView> devices,
                                      boolean interactive) {
        public DualConnectionPanel {
            priorityAddress = priorityAddress == null ? "" : priorityAddress;
            devices = devices == null ? List.of() : List.copyOf(devices);
        }
    }

    /** 概览区单个电量槽位（如左耳 / 右耳 / 充电盒 / 整机电量）。 */
    public record BatterySlot(@StringRes int labelRes, int level, boolean charging) {
    }

    /** 概览区设备卡片主视觉（与具体视图解耦）。 */
    public record HeroVisual(@DrawableRes int imageRes,
                             @StringRes int descRes,
                             @StringRes int formLabelRes) {
    }

    public boolean hasContent() {
        for (Section section : sections) {
            if (!section.cards().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** 下拉里的一台设备。 */
    public record Choice(@NonNull String key,
                         @NonNull String name,
                         @NonNull String address,
                         @NonNull String modelName,
                         boolean connected) {

        public Choice {
            key = key == null ? "" : key;
            name = name == null ? "" : name;
            address = address == null ? "" : address;
            modelName = modelName == null ? "" : modelName;
        }
    }

    /** 一个大标题版块：标题 + 卡片序列。 */
    public record Section(@StringRes int titleRes, @NonNull List<Card> cards) {

        public Section {
            cards = cards == null ? List.of() : List.copyOf(cards);
        }
    }

    /** 卡片宽度：整列（一行一列）/ 半列（一行两列）。 */
    public enum CardSize {
        FULL,
        HALF
    }

    /** 卡片（sealed）：入口卡、开关卡，或跳转独立页的页面卡（查找设备 / 佩戴设置）。 */
    public sealed interface Card permits EntryCard, ToggleCard, PageCard {
        @NonNull
        CardSize size();
    }

    /** 入口卡：整行可点，尾槽为「彩色图标 + 右箭头」。 */
    public record EntryCard(@NonNull DeviceCapabilityGroup group,
                            @StringRes int titleRes,
                            @DrawableRes int iconRes,
                            @NonNull CardSize size) implements Card {
    }

    /** 页面卡：整行可点，打开独立功能页。{@code pageId} 由宿主路由到具体 Activity。 */
    public record PageCard(@NonNull String pageId,
                           @StringRes int titleRes,
                           @DrawableRes int iconRes,
                           @NonNull CardSize size) implements Card {

        public PageCard {
            pageId = pageId == null ? "" : pageId;
        }
    }

    /** 开关卡：尾槽为原生开关。 */
    public record ToggleCard(@NonNull String capabilityId,
                             @NonNull String title,
                             @DrawableRes int iconRes,
                             boolean checked,
                             boolean enabled,
                             boolean pending,
                             @NonNull CardSize size) implements Card {

        public ToggleCard {
            capabilityId = capabilityId == null ? "" : capabilityId;
            title = title == null ? "" : title;
        }
    }

    /** 一次写入槽：带本次值，失败即丢弃（呈现回退到设备上报值）；状态复用顶层 {@link WriteState}。 */
    public record WriteSlot(@NonNull WriteState state, @NonNull Optional<Boolean> toggleValue) {

        public WriteSlot {
            Objects.requireNonNull(state, "state");
            toggleValue = toggleValue == null ? Optional.empty() : toggleValue;
        }

        /** 从未写过：空闲、无值。 */
        @NonNull
        public static WriteSlot idle() {
            return new WriteSlot(WriteState.IDLE, Optional.empty());
        }
    }
}
