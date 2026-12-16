package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceGroupLabels;
import com.ggec.iot.ui.device.TogglePresentation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 台账 + 能力入口 → 设备首页。纯映射：不碰 View、Context、存储、时钟。
 *
 * <p>版块结构（对齐 HarmonyOS 智慧生活）：设备连接中心 / 声音 / 交互 / 佩戴 / 更多。
 * 每个版块是一组卡片：开关卡（整列）+ 入口卡（整列或半列）。版块顺序、分组归属、卡片宽度
 * 都只在这里定义，视图只按 {@code sections} 渲染。</p>
 */
public final class DeviceHomeUiMapper {

    /** 版块定义：标题 + 归属分区 + 归属开关能力 id。 */
    private record Spec(@StringRes int titleRes,
                        List<DeviceCapabilityGroup> groups,
                        List<String> toggleIds) {
    }

    private static final List<Spec> SPECS = List.of(
            new Spec(R.string.device_section_sound,
                    List.of(DeviceCapabilityGroup.MUSIC), List.of()),
            new Spec(R.string.device_section_interaction,
                    List.of(DeviceCapabilityGroup.CONTROL),
                    List.of()),
            new Spec(R.string.device_section_wear,
                    List.of(),
                    List.of()),
            new Spec(R.string.device_section_ai,
                    List.of(),
                    List.of()),
            new Spec(R.string.device_section_more,
                    List.of(DeviceCapabilityGroup.FUNCTION, DeviceCapabilityGroup.RECORD,
                            DeviceCapabilityGroup.ABOUT),
                    List.of()));

    /** 独立页 id：首页「页面卡」据此路由到对应 Activity。 */
    public static final String PAGE_FIND_DEVICE = "find_device";
    public static final String PAGE_WEAR_SETTINGS = "wear_settings";
    public static final String PAGE_AI_CHAT = "ai_chat";
    public static final String PAGE_RTSP_PREVIEW = "rtsp_preview";
    public static final String PAGE_AV_PROTOCOL_DEBUG = "av_protocol_debug";
    public static final String PAGE_WIFI_PROVISION = "wifi_provision";
    public static final String PAGE_RECORDED_AUDIO = "recorded_audio";
    public static final String PAGE_OTA = "ota";
    public static final String PAGE_RECORD_DOWNLOAD = "record_download";

    /** 首页不再内联任何快捷开关（游戏模式/佩戴检测均已下沉到二级页）。 */
    private static final List<String> QUICK_TOGGLE_IDS = List.of();

    private final DeviceCapabilityCatalog catalog;

    public DeviceHomeUiMapper(@NonNull DeviceCapabilityCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    @NonNull
    public DeviceHomeUiState map(@NonNull DeviceRosterView roster,
                                 @NonNull List<DeviceEntry> entries) {
        Objects.requireNonNull(roster, "roster");
        Objects.requireNonNull(entries, "entries");
        DeviceInfoSnapshot active = liveActive(roster);
        List<DeviceInfoSnapshot> sorted = new ArrayList<>(roster.devices());
        sorted.sort(Comparator.comparingLong(DeviceInfoSnapshot::lastSeenMillis).reversed());
        List<DeviceHomeUiState.Choice> choices = new ArrayList<>(sorted.size());
        for (DeviceInfoSnapshot device : sorted) {
            choices.add(choice(device, roster.activeId()));
        }
        if (active == null) {
            boolean known = !choices.isEmpty();
            return new DeviceHomeUiState("", "", choices, List.of(),
                    BatterySnapshot.unknown(), List.of(),
                    DeviceHeroVisuals.resolve(DeviceFormFactor.EARBUDS, null),
                    DeviceExtras.UNKNOWN_INT,
                    R.string.device_state_idle, false,
                    R.string.device_home_empty_title,
                    known ? R.string.device_home_disconnected_body
                            : R.string.device_home_empty_body);
        }

        Map<DeviceCapabilityGroup, DeviceEntry> entryByGroup = new LinkedHashMap<>();
        for (DeviceEntry entry : entries) {
            entryByGroup.put(entry.group(), entry);
        }
        Optional<DeviceProfileView> profile = catalog.model(active.id().modelId());
        boolean findEarSupported = profile.map(p -> p.supports(DeviceCapabilityIds.FIND_EAR))
                .orElse(false);
        boolean wearSupported = profile.map(p -> p.supports(DeviceCapabilityIds.WEAR_DETECT)
                        || p.supports(DeviceCapabilityIds.HALL_DETECTION))
                .orElse(false);
        boolean aiSupported = profile.map(p -> p.supports(DeviceCapabilityIds.AI_CHAT))
                .orElse(false);
        boolean rtspSupported = profile.map(p -> p.supports(DeviceCapabilityIds.RTSP_PREVIEW))
                .orElse(false);
        boolean avDebugSupported = profile.map(p -> p.supports(DeviceCapabilityIds.AV_PROTOCOL_DEBUG))
                .orElse(false);
        boolean wifiProvisionSupported = profile.map(p -> p.supports(DeviceCapabilityIds.WIFI_PROVISION))
                .orElse(false);
        Map<String, DeviceHomeUiState.ToggleCard> toggleById = new LinkedHashMap<>();
        for (DeviceHomeUiState.ToggleCard toggle : profile
                .map(view -> quickToggles(view, active.state(), Map.of(), active.isLive()))
                .orElseGet(List::of)) {
            toggleById.put(toggle.capabilityId(), toggle);
        }

        List<DeviceHomeUiState.Section> sections = new ArrayList<>(SPECS.size());
        for (Spec spec : SPECS) {
            List<DeviceHomeUiState.Card> cards = new ArrayList<>();
            if (spec.titleRes() == R.string.device_section_more) {
                if (findEarSupported) {
                    // 「更多」下的「查找设备」页面卡：仅当机型目录声明 FIND_EAR 时展示。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_FIND_DEVICE,
                            R.string.find_device_title, R.drawable.ic_hw_find,
                            DeviceHomeUiState.CardSize.HALF));
                }
                if (rtspSupported) {
                    // 「更多」下的「RTSP 测试」页面卡：仅当机型目录声明 RTSP_PREVIEW 时展示。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_RTSP_PREVIEW,
                            R.string.record_rtsp_test, R.drawable.ic_dev_record,
                            DeviceHomeUiState.CardSize.HALF));
                }
                if (avDebugSupported) {
                    // 「更多」下的「AV 协议调试」页面卡。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_AV_PROTOCOL_DEBUG,
                            R.string.record_av_debug_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.HALF));
                }
                if (wifiProvisionSupported) {
                    // 「更多」下的「WiFi 配网」页面卡。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_WIFI_PROVISION,
                            R.string.record_wifi_provision_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.HALF));
                    // 「更多」下的「已下载录音」页面卡（从设备导入 + 列表 + 播放，依赖 WiFi/同设备）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_RECORDED_AUDIO,
                            R.string.record_audio_list_title, R.drawable.ic_dev_record,
                            DeviceHomeUiState.CardSize.HALF));
                    // 「更多」下的「OTA」页面卡（设备 WiFi 配网 + OTA 控制）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_OTA,
                            R.string.record_ota_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.HALF));
                }
            } else if (spec.titleRes() == R.string.device_section_wear && wearSupported) {
                // 「佩戴」改为独立「佩戴设置」入口（不再在首页内联开关）。
                cards.add(new DeviceHomeUiState.PageCard(PAGE_WEAR_SETTINGS,
                        R.string.wear_settings_title, R.drawable.ic_hw_wear,
                        DeviceHomeUiState.CardSize.HALF));
            } else if (spec.titleRes() == R.string.device_section_ai && aiSupported) {
                // 「AI」版块下的「AI 对话」入口（HS02 / WY01 支持）。
                cards.add(new DeviceHomeUiState.PageCard(PAGE_AI_CHAT,
                        R.string.device_entry_ai_chat, R.drawable.ic_ai_chat,
                        DeviceHomeUiState.CardSize.HALF));
            }
            for (String id : spec.toggleIds()) {
                DeviceHomeUiState.ToggleCard toggle = toggleById.get(id);
                if (toggle != null) {
                    cards.add(toggle);
                }
            }
            for (DeviceCapabilityGroup group : spec.groups()) {
                DeviceEntry entry = entryByGroup.get(group);
                if (entry != null) {
                    cards.add(new DeviceHomeUiState.EntryCard(group,
                            DeviceGroupLabels.title(group), DeviceGroupLabels.icon(group),
                            DeviceHomeUiState.CardSize.HALF));
                }
            }
            sections.add(new DeviceHomeUiState.Section(spec.titleRes(), reflow(cards)));
        }

        BatterySnapshot battery = active.isLive()
                ? active.facts().battery()
                : BatterySnapshot.unknown();
        DeviceFormFactor formFactor = profile.map(DeviceProfileView::formFactor)
                .orElse(DeviceFormFactor.EARBUDS);
        List<DeviceHomeUiState.BatterySlot> batterySlots = batterySlots(formFactor, battery);
        DeviceHomeUiState.HeroVisual heroVisual = DeviceHeroVisuals.resolve(
                formFactor, active.id().modelId());

        int temperatureStatus = active.isLive()
                ? active.facts().temperatureStatus()
                : DeviceExtras.UNKNOWN_INT;

        Optional<DeviceHomeUiState.DualConnectionPanel> dualPanel = buildDualPanel(
                profile, active.isLive(), active.dualConnection());

        return new DeviceHomeUiState(active.displayName(), subtitle(active), choices, sections,
                dualPanel, battery, batterySlots, heroVisual, temperatureStatus,
                statusText(active), active.isLive(),
                R.string.device_home_empty_title, R.string.device_home_empty_body);
    }

    @NonNull
    private static Optional<DeviceHomeUiState.DualConnectionPanel> buildDualPanel(
            @NonNull Optional<DeviceProfileView> profile,
            boolean ready,
            @NonNull Optional<DualConnectionView> dualConnection) {
        boolean supported = profile.map(p -> p.supports(DeviceCapabilityIds.DUAL_CONNECTION_DEVICES))
                .orElse(false);
        if (!supported) {
            return Optional.empty();
        }
        if (dualConnection.isEmpty()) {
            return Optional.of(new DeviceHomeUiState.DualConnectionPanel(
                    false, true, "", List.of(), ready));
        }
        DualConnectionView dual = dualConnection.get();
        List<PairedDeviceView> sorted = DeviceHomeDualConnectionView.sortDevices(dual.devices());
        return Optional.of(new DeviceHomeUiState.DualConnectionPanel(
                true, dual.dualEnabled(), dual.priorityAddress(), sorted, ready));
    }

    @NonNull
    private static List<DeviceHomeUiState.BatterySlot> batterySlots(
            @NonNull DeviceFormFactor formFactor, @NonNull BatterySnapshot battery) {
        return switch (formFactor) {
            case PENDANT -> {
                int level = battery.hasDevice() ? battery.deviceLevel() : battery.caseLevel();
                boolean charging = battery.hasDevice()
                        ? battery.deviceCharging() : battery.caseCharging();
                yield List.of(new DeviceHomeUiState.BatterySlot(
                        R.string.device_battery_device, level, charging));
            }
            case EARBUDS -> {
                if (battery.hasDevice() && !battery.hasLeft()
                        && !battery.hasRight() && !battery.hasCase()) {
                    yield List.of(new DeviceHomeUiState.BatterySlot(
                            R.string.device_battery_device,
                            battery.deviceLevel(), battery.deviceCharging()));
                }
                yield List.of(
                        new DeviceHomeUiState.BatterySlot(
                                R.string.device_battery_left, battery.left(), false),
                        new DeviceHomeUiState.BatterySlot(
                                R.string.device_battery_right, battery.right(), false),
                        new DeviceHomeUiState.BatterySlot(
                                R.string.device_battery_case,
                                battery.caseLevel(), battery.caseCharging()));
            }
        };
    }

    /**
     * 版块卡片排布（单双数策略）：
     * <ul>
     *   <li>偶数张：全部两列排（一行两张）；</li>
     *   <li>奇数张：最上方单独一张整列卡，其余两列排。</li>
     * </ul>
     * 尺寸只在这里统一决定，构造期给的大小一律被覆盖。
     */
    @NonNull
    private static List<DeviceHomeUiState.Card> reflow(
            @NonNull List<DeviceHomeUiState.Card> cards) {
        int count = cards.size();
        if (count == 0) {
            return cards;
        }
        boolean odd = count % 2 == 1;
        List<DeviceHomeUiState.Card> laid = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            DeviceHomeUiState.CardSize size = odd && index == 0
                    ? DeviceHomeUiState.CardSize.FULL
                    : DeviceHomeUiState.CardSize.HALF;
            laid.add(withSize(cards.get(index), size));
        }
        return laid;
    }

    @NonNull
    private static DeviceHomeUiState.Card withSize(@NonNull DeviceHomeUiState.Card card,
                                                   @NonNull DeviceHomeUiState.CardSize size) {
        if (card instanceof DeviceHomeUiState.EntryCard entry) {
            return new DeviceHomeUiState.EntryCard(entry.group(), entry.titleRes(),
                    entry.iconRes(), size);
        }
        if (card instanceof DeviceHomeUiState.ToggleCard toggle) {
            return new DeviceHomeUiState.ToggleCard(toggle.capabilityId(), toggle.title(),
                    toggle.iconRes(), toggle.checked(), toggle.enabled(), toggle.pending(), size);
        }
        if (card instanceof DeviceHomeUiState.PageCard page) {
            return new DeviceHomeUiState.PageCard(page.pageId(), page.titleRes(),
                    page.iconRes(), size);
        }
        throw new IllegalStateException("未知卡片类型: " + card);
    }

    @NonNull
    private static List<DeviceHomeUiState.ToggleCard> quickToggles(
            @NonNull DeviceProfileView profile, @NonNull DeviceState state,
            @NonNull Map<String, DeviceHomeUiState.WriteSlot> writes, boolean interactive) {
        List<DeviceHomeUiState.ToggleCard> out = new ArrayList<>();
        for (String id : QUICK_TOGGLE_IDS) {
            if (!profile.supports(id)) {
                continue;
            }
            DeviceCapabilityView capability = profile.capability(id);
            if (capability.kind() != DeviceCapabilityKind.TOGGLE) {
                continue;
            }
            // 与设置页同一套呈现裁定：reported=设备上报值，pending=写入槽里的本次目标值，
            // interactive=连接就绪。位置优先用户目标（SENDING/PROCESSING/CONFIRMED），
            // in-flight 时 enabled=false（禁用重复点击）。
            Optional<Boolean> reported = toggle(state, id);
            DeviceHomeUiState.WriteSlot slot =
                    writes.getOrDefault(id, DeviceHomeUiState.WriteSlot.idle());
            TogglePresentation presentation = TogglePresentation.of(
                    slot.state(), reported, slot.toggleValue(), interactive);
            out.add(new DeviceHomeUiState.ToggleCard(id, capability.title(),
                    DeviceGroupLabels.toggleIcon(id), presentation.position(),
                    presentation.enabled(), presentation.writeState().inFlight(),
                    DeviceHomeUiState.CardSize.FULL));
        }
        return out;
    }

    @NonNull
    private static Optional<Boolean> toggle(@NonNull DeviceState state, @NonNull String id) {
        return state.value(id).flatMap(value -> value instanceof ControlValue.Toggle toggle
                ? Optional.of(toggle.enabled()) : Optional.empty());
    }

    @Nullable
    private static DeviceInfoSnapshot liveActive(@NonNull DeviceRosterView roster) {
        return roster.active().filter(DeviceInfoSnapshot::isLive).orElse(null);
    }

    @StringRes
    private static int statusText(@NonNull DeviceInfoSnapshot device) {
        ConnectionState connection = device.connection();
        return switch (connection) {
            case READY -> R.string.device_state_ready;
            case CONNECTING -> R.string.device_state_connecting;
            case DISCONNECTED -> R.string.device_state_disconnected;
            case IDLE -> R.string.device_state_idle;
        };
    }

    @NonNull
    private String subtitle(@NonNull DeviceInfoSnapshot device) {
        return device.id().displayAddress() + DeviceFormats.META_SEPARATOR
                + modelName(device.id().modelId());
    }

    @NonNull
    private DeviceHomeUiState.Choice choice(@NonNull DeviceInfoSnapshot device,
                                            @Nullable DeviceId activeId) {
        boolean selected = device.id().equals(activeId);
        return new DeviceHomeUiState.Choice(
                device.id().key(),
                device.displayName(),
                device.id().displayAddress(),
                modelName(device.id().modelId()),
                selected && device.isLive());
    }

    @NonNull
    private String modelName(@NonNull String modelId) {
        for (DeviceProfileView profile : catalog.models()) {
            if (profile.modelId().equals(modelId)) {
                return profile.displayName();
            }
        }
        return modelId;
    }
}
