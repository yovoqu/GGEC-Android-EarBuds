package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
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
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceGroupLabels;
import com.ggec.iot.ui.device.TogglePresentation;

import java.util.ArrayList;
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
 *
 * <p>「佩戴」「更多」两个版块不再显示标题小字（{@link DeviceHomeUiState.Section#titleRes()} 传 0），
 * 卡片直接接在上一版块之后。</p>
 */
public final class DeviceHomeUiMapper {

    /** 「WiFi 配网」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_WIFI_PROVISION_ENTRY = false;
    /** 「MTU 设置」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_MTU_ENTRY = false;

    /** 版块定义：标题 + 归属分区 + 归属开关能力 id。 */
    private record Spec(@StringRes int titleRes,
                        List<DeviceCapabilityGroup> groups,
                        List<String> toggleIds) {
    }

    private static final List<Spec> SPECS = List.of(
            new Spec(R.string.device_section_connection,
                    List.of(DeviceCapabilityGroup.DUAL_CONNECTION), List.of()),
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
    public static final String PAGE_MTU = "mtu_debug";
    public static final String PAGE_RECORD_DOWNLOAD = "record_download";

    /** 首页不再内联任何快捷开关（游戏模式/佩戴检测均已下沉到二级页）。 */
    private static final List<String> QUICK_TOGGLE_IDS = List.of();

    private final DeviceCapabilityCatalog catalog;

    public DeviceHomeUiMapper(@NonNull DeviceCapabilityCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    @NonNull
    public DeviceHomeUiState map(@NonNull DeviceRoster roster,
                                 @NonNull List<DeviceEntry> entries,
                                 @NonNull Map<String, DeviceHomeUiState.WriteSlot> writes) {
        Objects.requireNonNull(writes, "writes");
        DeviceRecord active = liveActive(roster);
        List<DeviceHomeUiState.Choice> choices = new ArrayList<>(roster.devices().size());
        for (DeviceRecord record : roster.sorted()) {
            choices.add(choice(record, roster.activeId()));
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
        boolean wearSupported = profile.map(p -> p.supports(DeviceCapabilityIds.WEAR_DETECT))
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
                .map(view -> quickToggles(view, active.state(), writes, active.status().ready()))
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
                    // 「RTSP 测试」页面卡（单独一行，铺满屏宽）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_RTSP_PREVIEW,
                            R.string.record_rtsp_test, R.drawable.ic_dev_record,
                            DeviceHomeUiState.CardSize.FULL));
                }
                if (avDebugSupported) {
                    // 「音视频」页面卡（单独一行）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_AV_PROTOCOL_DEBUG,
                            R.string.record_av_debug_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.FULL));
                }
                if (wifiProvisionSupported && SHOW_WIFI_PROVISION_ENTRY) {
                    // 「更多」下的「WiFi 配网」页面卡（当前屏蔽，代码保留）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_WIFI_PROVISION,
                            R.string.record_wifi_provision_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.FULL));
                }
                if (wifiProvisionSupported) {
                    // 「会议录音」页面卡（从设备导入 + 列表 + 播放，依赖 WiFi/同设备）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_RECORDED_AUDIO,
                            R.string.record_audio_list_title, R.drawable.ic_dev_record,
                            DeviceHomeUiState.CardSize.FULL));
                    // 「OTA」页面卡（设备 WiFi 配网 + OTA 控制）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_OTA,
                            R.string.record_ota_title, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.FULL));
                }
                if (wifiProvisionSupported && SHOW_MTU_ENTRY) {
                    // 「MTU 设置」调试页卡（当前屏蔽，代码保留）。
                    cards.add(new DeviceHomeUiState.PageCard(PAGE_MTU,
                            R.string.record_mtu_entry, R.drawable.ic_dev_feature,
                            DeviceHomeUiState.CardSize.FULL));
                }
            } else if (spec.titleRes() == R.string.device_section_wear && wearSupported) {
                // 「佩戴」改为独立「佩戴设置」入口（不再在首页内联开关），单独一行。
                cards.add(new DeviceHomeUiState.PageCard(PAGE_WEAR_SETTINGS,
                        R.string.wear_settings_title, R.drawable.ic_hw_wear,
                        DeviceHomeUiState.CardSize.FULL));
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
                    // 「关于设备」单独一行，其余分组入口保持半列。
                    DeviceHomeUiState.CardSize size = group == DeviceCapabilityGroup.ABOUT
                            ? DeviceHomeUiState.CardSize.FULL
                            : DeviceHomeUiState.CardSize.HALF;
                    cards.add(new DeviceHomeUiState.EntryCard(group,
                            DeviceGroupLabels.title(group), DeviceGroupLabels.icon(group),
                            size));
                }
            }
            // 「佩戴」「更多」不再显示标题小字（0 = 无标题），卡片直接接在上一版块之后。
            boolean untitled = spec.titleRes() == R.string.device_section_wear
                    || spec.titleRes() == R.string.device_section_more;
            sections.add(new DeviceHomeUiState.Section(untitled ? 0 : spec.titleRes(),
                    reflow(cards)));
        }

        BatterySnapshot battery = active.status().ready()
                ? active.facts().battery()
                : BatterySnapshot.unknown();
        DeviceFormFactor formFactor = profile.map(DeviceProfileView::formFactor)
                .orElse(DeviceFormFactor.EARBUDS);
        List<DeviceHomeUiState.BatterySlot> batterySlots = batterySlots(formFactor, battery);
        DeviceHomeUiState.HeroVisual heroVisual = DeviceHeroVisuals.resolve(
                formFactor, active.id().modelId());

        int temperatureStatus = active.status().ready()
                ? active.facts().temperatureStatus()
                : DeviceExtras.UNKNOWN_INT;

        return new DeviceHomeUiState(nameOf(active), subtitle(active), choices, sections,
                battery, batterySlots, heroVisual, temperatureStatus,
                statusText(active), active.status().ready(),
                R.string.device_home_empty_title, R.string.device_home_empty_body);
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
     * 已声明 {@link DeviceHomeUiState.CardSize#FULL} 的卡片保持整列（每张单独一行），不再被压缩成半列。
     */
    @NonNull
    private static List<DeviceHomeUiState.Card> reflow(
            @NonNull List<DeviceHomeUiState.Card> cards) {
        int count = cards.size();
        if (count == 0) {
            return cards;
        }
        boolean hasFull = cards.stream()
                .anyMatch(card -> card.size() == DeviceHomeUiState.CardSize.FULL);
        if (hasFull) {
            // 有显式整列卡：尊重声明，整列卡一行一张，半列卡仍两列排。
            List<DeviceHomeUiState.Card> laid = new ArrayList<>(count);
            for (DeviceHomeUiState.Card card : cards) {
                laid.add(card);
            }
            return laid;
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

    @NonNull
    private static DeviceRecord liveActive(@NonNull DeviceRoster roster) {
        Optional<DeviceId> activeId = roster.activeId();
        if (activeId.isEmpty()) {
            return null;
        }
        DeviceRecord record = roster.find(activeId.get()).orElse(null);
        return record != null && record.live() ? record : null;
    }

    @StringRes
    private static int statusText(@NonNull DeviceRecord record) {
        ConnectionState connection = record.status().connection();
        return switch (connection) {
            case READY -> R.string.device_state_ready;
            case CONNECTING -> R.string.device_state_connecting;
            case DISCONNECTED -> R.string.device_state_disconnected;
            case IDLE -> R.string.device_state_idle;
        };
    }

    @NonNull
    private static String nameOf(@NonNull DeviceRecord record) {
        String classic = record.identity().classicName();
        if (!classic.isEmpty()) {
            return classic;
        }
        String ble = record.identity().bleName();
        return ble.isEmpty() ? record.displayName() : ble;
    }

    @NonNull
    private String subtitle(@NonNull DeviceRecord record) {
        return record.id().displayAddress() + DeviceFormats.META_SEPARATOR
                + modelName(record.id().modelId());
    }

    @NonNull
    private DeviceHomeUiState.Choice choice(@NonNull DeviceRecord record,
                                            @NonNull Optional<DeviceId> activeId) {
        boolean selected = activeId.map(id -> id.equals(record.id())).orElse(false);
        return new DeviceHomeUiState.Choice(
                record.id().key(),
                nameOf(record),
                record.id().displayAddress(),
                modelName(record.id().modelId()),
                selected && record.live());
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
