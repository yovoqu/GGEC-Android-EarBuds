package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceGroupLabels;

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
 * <p>首页功能区收敛为四个独立带标题版块（体验设置 / AI / 录音与媒体 / 更多），双连接设备面板由
 * {@link DeviceHomeDualConnectionView} 以「设备连接中心」独立呈现。每个版块按卡片数量自动完成
 * 1/2 列对称排版（零孤立半列卡），无卡片的版块直接省略。</p>
 */
public final class DeviceHomeUiMapper {

    /** 「WiFi 配网」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_WIFI_PROVISION_ENTRY = false;
    /** 「MTU 设置」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_MTU_ENTRY = false;

    /** 奇数张半列卡时的整列锚位：首位（如首张核心入口）或末位（如底部的「关于设备」）。 */
    private enum OddAnchor {
        FIRST,
        LAST
    }

    /** 版块定义：标题 + 归属分组 + 奇数排版锚位。 */
    private record Spec(@StringRes int titleRes,
                        List<DeviceCapabilityGroup> groups,
                        OddAnchor oddAnchor) {
    }

    private static final List<Spec> SPECS = List.of(
            new Spec(R.string.device_section_experience,
                    List.of(DeviceCapabilityGroup.MUSIC, DeviceCapabilityGroup.CONTROL,
                            DeviceCapabilityGroup.WEAR),
                    OddAnchor.FIRST),
            new Spec(R.string.device_section_ai,
                    List.of(),
                    OddAnchor.FIRST),
            new Spec(R.string.device_section_media,
                    List.of(DeviceCapabilityGroup.RECORD),
                    OddAnchor.FIRST),
            new Spec(R.string.device_section_more,
                    List.of(DeviceCapabilityGroup.FUNCTION, DeviceCapabilityGroup.ABOUT),
                    OddAnchor.LAST));

    /** 独立页 id：首页「页面卡」据此路由到对应 Activity。 */
    public static final String PAGE_FIND_DEVICE = "find_device";
    public static final String PAGE_AI_CHAT = "ai_chat";
    public static final String PAGE_RTSP_PREVIEW = "rtsp_preview";
    public static final String PAGE_AV_PROTOCOL_DEBUG = "av_protocol_debug";
    public static final String PAGE_AV_PARAMS_CONFIG = "av_params_config";
    public static final String PAGE_WIFI_PROVISION = "wifi_provision";
    public static final String PAGE_RECORDED_AUDIO = "recorded_audio";
    public static final String PAGE_OTA = "ota";
    public static final String PAGE_MTU = "mtu_debug";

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
        boolean aiSupported = profile.map(p -> p.supports(DeviceCapabilityIds.AI_CHAT))
                .orElse(false);
        boolean rtspSupported = profile.map(p -> p.supports(DeviceCapabilityIds.RTSP_PREVIEW))
                .orElse(false);
        boolean avDebugSupported = profile.map(p -> p.supports(DeviceCapabilityIds.AV_PROTOCOL_DEBUG))
                .orElse(false);
        boolean wifiProvisionSupported = profile.map(p -> p.supports(DeviceCapabilityIds.WIFI_PROVISION))
                .orElse(false);

        List<DeviceHomeUiState.Section> sections = new ArrayList<>(SPECS.size());
        for (Spec spec : SPECS) {
            List<DeviceHomeUiState.Card> cards = buildSectionCards(
                    spec, entryByGroup, findEarSupported, aiSupported,
                    rtspSupported, avDebugSupported, wifiProvisionSupported);
            if (!cards.isEmpty()) {
                sections.add(new DeviceHomeUiState.Section(
                        spec.titleRes(), reflow(cards, spec.oddAnchor())));
            }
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

    @NonNull
    private static List<DeviceHomeUiState.Card> buildSectionCards(
            @NonNull Spec spec,
            @NonNull Map<DeviceCapabilityGroup, DeviceEntry> entryByGroup,
            boolean findEarSupported,
            boolean aiSupported,
            boolean rtspSupported,
            boolean avDebugSupported,
            boolean wifiProvisionSupported) {
        List<DeviceHomeUiState.Card> cards = new ArrayList<>();
        if (spec.titleRes() == R.string.device_section_ai) {
            if (aiSupported) {
                cards.add(halfPage(PAGE_AI_CHAT, R.string.device_entry_ai_chat, R.drawable.ic_ai_chat));
            }
            return cards;
        }
        if (spec.titleRes() == R.string.device_section_media) {
            addEntryIfPresent(cards, entryByGroup, DeviceCapabilityGroup.RECORD);
            if (wifiProvisionSupported) {
                cards.add(halfPage(PAGE_RECORDED_AUDIO,
                        R.string.record_audio_list_title, R.drawable.ic_dev_record));
            }
            if (avDebugSupported) {
                cards.add(halfPage(PAGE_AV_PROTOCOL_DEBUG,
                        R.string.record_av_debug_title, R.drawable.ic_dev_feature));
                // 「码率配置」页面卡（AI 音视频流参数 CmdAVParams 11）。
                cards.add(halfPage(PAGE_AV_PARAMS_CONFIG,
                        R.string.record_av_params_title, R.drawable.ic_dev_feature));
            }
            if (rtspSupported) {
                // 「Live 模式」页面卡（原「RTSP 测试」）。
                cards.add(halfPage(PAGE_RTSP_PREVIEW,
                        R.string.record_rtsp_test, R.drawable.ic_dev_record));
            }
            return cards;
        }
        if (spec.titleRes() == R.string.device_section_more) {
            if (findEarSupported) {
                cards.add(halfPage(PAGE_FIND_DEVICE,
                        R.string.find_device_title, R.drawable.ic_hw_find));
            }
            addEntryIfPresent(cards, entryByGroup, DeviceCapabilityGroup.FUNCTION);
            if (wifiProvisionSupported) {
                cards.add(halfPage(PAGE_OTA,
                        R.string.record_ota_title, R.drawable.ic_dev_feature));
            }
            if (wifiProvisionSupported && SHOW_WIFI_PROVISION_ENTRY) {
                cards.add(halfPage(PAGE_WIFI_PROVISION,
                        R.string.record_wifi_provision_title, R.drawable.ic_dev_feature));
            }
            if (wifiProvisionSupported && SHOW_MTU_ENTRY) {
                cards.add(halfPage(PAGE_MTU,
                        R.string.record_mtu_entry, R.drawable.ic_dev_feature));
            }
            addEntryIfPresent(cards, entryByGroup, DeviceCapabilityGroup.ABOUT);
            return cards;
        }
        for (DeviceCapabilityGroup group : spec.groups()) {
            addEntryIfPresent(cards, entryByGroup, group);
        }
        return cards;
    }

    private static void addEntryIfPresent(
            @NonNull List<DeviceHomeUiState.Card> cards,
            @NonNull Map<DeviceCapabilityGroup, DeviceEntry> entryByGroup,
            @NonNull DeviceCapabilityGroup group) {
        DeviceEntry entry = entryByGroup.get(group);
        if (entry != null) {
            cards.add(new DeviceHomeUiState.EntryCard(group,
                    DeviceGroupLabels.title(group), DeviceGroupLabels.icon(group),
                    DeviceHomeUiState.CardSize.HALF));
        }
    }

    @NonNull
    private static DeviceHomeUiState.PageCard halfPage(
            @NonNull String pageId,
            @StringRes int titleRes,
            int iconRes) {
        return new DeviceHomeUiState.PageCard(pageId, titleRes, iconRes,
                DeviceHomeUiState.CardSize.HALF);
    }

    /**
     * 版块卡片对称排布（零孤立半列卡）：
     * <ul>
     *   <li>逐段扫描连续的 {@link DeviceHomeUiState.CardSize#HALF} 卡片序列；</li>
     *   <li>偶数张：全部保持半列（两列成对对齐）；</li>
     *   <li>奇数张：按 {@link OddAnchor} 将首张（{@code FIRST}）或末张（{@code LAST}）升为整列，
     *       其余两两配对。</li>
     * </ul>
     */
    @NonNull
    private static List<DeviceHomeUiState.Card> reflow(
            @NonNull List<DeviceHomeUiState.Card> cards,
            @NonNull OddAnchor oddAnchor) {
        int count = cards.size();
        if (count == 0) {
            return cards;
        }
        List<DeviceHomeUiState.Card> laid = new ArrayList<>(count);
        int index = 0;
        while (index < count) {
            DeviceHomeUiState.Card current = cards.get(index);
            if (current.size() == DeviceHomeUiState.CardSize.FULL) {
                laid.add(current);
                index++;
                continue;
            }
            int runEnd = index;
            while (runEnd < count && cards.get(runEnd).size() == DeviceHomeUiState.CardSize.HALF) {
                runEnd++;
            }
            int runLen = runEnd - index;
            if (runLen % 2 == 1) {
                int fullOffset = oddAnchor == OddAnchor.FIRST ? index : runEnd - 1;
                for (int cursor = index; cursor < runEnd; cursor++) {
                    DeviceHomeUiState.CardSize size = cursor == fullOffset
                            ? DeviceHomeUiState.CardSize.FULL
                            : DeviceHomeUiState.CardSize.HALF;
                    laid.add(withSize(cards.get(cursor), size));
                }
            } else {
                for (int cursor = index; cursor < runEnd; cursor++) {
                    laid.add(cards.get(cursor));
                }
            }
            index = runEnd;
        }
        return List.copyOf(laid);
    }

    @NonNull
    private static DeviceHomeUiState.Card withSize(@NonNull DeviceHomeUiState.Card card,
                                                   @NonNull DeviceHomeUiState.CardSize size) {
        if (card instanceof DeviceHomeUiState.EntryCard entry) {
            return new DeviceHomeUiState.EntryCard(entry.group(), entry.titleRes(),
                    entry.iconRes(), size);
        }
        if (card instanceof DeviceHomeUiState.PageCard page) {
            return new DeviceHomeUiState.PageCard(page.pageId(), page.titleRes(),
                    page.iconRes(), size);
        }
        throw new IllegalStateException("未知卡片类型: " + card);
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