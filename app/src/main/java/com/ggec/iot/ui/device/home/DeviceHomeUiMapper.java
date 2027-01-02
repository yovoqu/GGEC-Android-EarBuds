package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceEntry;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.PairedDeviceView;
import com.ggec.iot.domain.device.model.SyncPhase;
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
 * 台账 + 能力入口 + 连接尝试状态 → 设备首页。纯映射：不碰 View、Context、存储、时钟。
 *
 * <p>严格按 {@link DeviceHomePhase} 区分六种页面状态：
 * {@code EmptyNoDevices} / {@code DisconnectedWithRoster} / {@code Connecting} /
 * {@code Syncing} / {@code Ready} / {@code ConnectFailed}。
 * 非在线态严禁展示历史实时电量或能力值（一律 {@link BatterySnapshot#unknown()} 与空版块）。</p>
 */
public final class DeviceHomeUiMapper {

    /** 「WiFi 配网」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_WIFI_PROVISION_ENTRY = false;
    /** 「MTU 设置」首页入口：暂时屏蔽（代码保留，改回 true 即恢复）。 */
    private static final boolean SHOW_MTU_ENTRY = false;

    /** 最近一次连接失败上下文（由 ViewModel 持有，仅在未连接态生效）。 */
    public record FailedAttempt(@NonNull String targetKey, @NonNull DeviceFailure failure) {
        public FailedAttempt {
            Objects.requireNonNull(targetKey, "targetKey");
            Objects.requireNonNull(failure, "failure");
        }
    }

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
        return map(roster, entries, null);
    }

    @NonNull
    public DeviceHomeUiState map(@NonNull DeviceRosterView roster,
                                 @NonNull List<DeviceEntry> entries,
                                 @Nullable FailedAttempt failedAttempt) {
        Objects.requireNonNull(roster, "roster");
        Objects.requireNonNull(entries, "entries");

        List<DeviceInfoSnapshot> sorted = new ArrayList<>(roster.devices());
        sorted.sort(Comparator.comparingLong(DeviceInfoSnapshot::lastSeenMillis).reversed());
        List<DeviceHomeUiState.Choice> choices = new ArrayList<>(sorted.size());
        for (DeviceInfoSnapshot device : sorted) {
            choices.add(choice(device, roster.activeId()));
        }

        // 1. 在线活跃设备（Syncing / Ready）
        DeviceInfoSnapshot liveActive = roster.active().filter(DeviceInfoSnapshot::isLive).orElse(null);
        if (liveActive != null) {
            return mapOnline(liveActive, choices, entries);
        }

        // 2. 正在连接 / 回连中的设备（点击弹窗回连或切换设备时立即进入本态，绝不掉回空态）
        DeviceInfoSnapshot connectingActive = findConnecting(roster, sorted);
        if (connectingActive != null) {
            return mapConnecting(connectingActive, choices);
        }

        // 3. 台账为空：首次无设备空态
        if (sorted.isEmpty()) {
            return new DeviceHomeUiState(
                    new DeviceHomePhase.EmptyNoDevices(),
                    "", "", choices, List.of(), Optional.empty(),
                    BatterySnapshot.unknown(), List.of(),
                    DeviceHeroVisuals.resolve(DeviceFormFactor.EARBUDS, null),
                    DeviceFacts.UNKNOWN_INT,
                    R.string.device_state_idle, false,
                    R.string.device_home_empty_title,
                    R.string.device_home_empty_body);
        }

        // 4. 台账非空但无活跃会话：ConnectFailed 或 DisconnectedWithRoster
        if (failedAttempt != null) {
            DeviceInfoSnapshot failedTarget = findByKey(sorted, failedAttempt.targetKey());
            if (failedTarget != null) {
                return mapOfflineFocus(
                        failedTarget,
                        new DeviceHomePhase.ConnectFailed(failedTarget.id().key(), failedAttempt.failure()),
                        choices);
            }
        }
        DeviceInfoSnapshot focus = roster.active().orElse(sorted.get(0));
        return mapOfflineFocus(
                focus,
                new DeviceHomePhase.DisconnectedWithRoster(focus.id().key()),
                choices);
    }

    @NonNull
    private DeviceHomeUiState mapOnline(@NonNull DeviceInfoSnapshot active,
                                        @NonNull List<DeviceHomeUiState.Choice> choices,
                                        @NonNull List<DeviceEntry> entries) {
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

        BatterySnapshot battery = active.facts().battery();
        DeviceFormFactor formFactor = profile.map(DeviceProfileView::formFactor)
                .orElse(DeviceFormFactor.EARBUDS);
        List<DeviceHomeUiState.BatterySlot> batterySlots = batterySlots(formFactor, battery);
        DeviceHomeUiState.HeroVisual heroVisual = DeviceHeroVisuals.resolve(
                formFactor, active.id().modelId());
        int temperatureStatus = active.facts().temperatureStatus();
        Optional<DeviceHomeUiState.DualConnectionPanel> dualPanel = buildDualPanel(
                profile, true, active.dualConnection());

        boolean syncing = active.syncPhase() == SyncPhase.SYNCING;
        DeviceHomePhase phase = syncing
                ? new DeviceHomePhase.Syncing(active.id().key())
                : new DeviceHomePhase.Ready(active.id().key());
        int statusRes = syncing ? R.string.device_state_syncing : R.string.device_state_ready;

        return new DeviceHomeUiState(
                phase,
                active.displayName(),
                subtitle(active),
                choices,
                sections,
                dualPanel,
                battery,
                batterySlots,
                heroVisual,
                temperatureStatus,
                statusRes,
                true,
                R.string.device_home_empty_title,
                R.string.device_home_empty_body);
    }

    @NonNull
    private DeviceHomeUiState mapConnecting(@NonNull DeviceInfoSnapshot target,
                                            @NonNull List<DeviceHomeUiState.Choice> choices) {
        Optional<DeviceProfileView> profile = catalog.model(target.id().modelId());
        DeviceFormFactor formFactor = profile.map(DeviceProfileView::formFactor)
                .orElse(DeviceFormFactor.EARBUDS);
        DeviceHomeUiState.HeroVisual heroVisual = DeviceHeroVisuals.resolve(
                formFactor, target.id().modelId());
        List<DeviceHomeUiState.BatterySlot> batterySlots = batterySlots(
                formFactor, BatterySnapshot.unknown());

        return new DeviceHomeUiState(
                new DeviceHomePhase.Connecting(target.id().key()),
                target.displayName(),
                subtitle(target),
                choices,
                List.of(),
                Optional.empty(),
                BatterySnapshot.unknown(),
                batterySlots,
                heroVisual,
                DeviceFacts.UNKNOWN_INT,
                R.string.device_connect_in_progress,
                false,
                R.string.device_home_empty_title,
                R.string.device_home_disconnected_body);
    }

    @NonNull
    private DeviceHomeUiState mapOfflineFocus(@NonNull DeviceInfoSnapshot focus,
                                              @NonNull DeviceHomePhase phase,
                                              @NonNull List<DeviceHomeUiState.Choice> choices) {
        Optional<DeviceProfileView> profile = catalog.model(focus.id().modelId());
        DeviceFormFactor formFactor = profile.map(DeviceProfileView::formFactor)
                .orElse(DeviceFormFactor.EARBUDS);
        DeviceHomeUiState.HeroVisual heroVisual = DeviceHeroVisuals.resolve(
                formFactor, focus.id().modelId());
        List<DeviceHomeUiState.BatterySlot> batterySlots = batterySlots(
                formFactor, BatterySnapshot.unknown());

        return new DeviceHomeUiState(
                phase,
                focus.displayName(),
                subtitle(focus),
                choices,
                List.of(),
                Optional.empty(),
                BatterySnapshot.unknown(),
                batterySlots,
                heroVisual,
                DeviceFacts.UNKNOWN_INT,
                R.string.device_state_idle,
                false,
                R.string.device_home_empty_title,
                R.string.device_home_disconnected_body);
    }

    @Nullable
    private static DeviceInfoSnapshot findConnecting(@NonNull DeviceRosterView roster,
                                                     @NonNull List<DeviceInfoSnapshot> sorted) {
        DeviceInfoSnapshot active = roster.active().filter(DeviceInfoSnapshot::isConnecting).orElse(null);
        if (active != null) {
            return active;
        }
        for (DeviceInfoSnapshot device : sorted) {
            if (device.isConnecting()) {
                return device;
            }
        }
        return null;
    }

    @Nullable
    private static DeviceInfoSnapshot findByKey(@NonNull List<DeviceInfoSnapshot> devices,
                                                @NonNull String key) {
        for (DeviceInfoSnapshot device : devices) {
            if (device.id().key().equals(key)) {
                return device;
            }
        }
        return null;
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
                cards.add(halfPage(PAGE_AI_CHAT, R.string.device_entry_ai_chat, R.drawable.ic_lucide_ai));
            }
            return cards;
        }
        if (spec.titleRes() == R.string.device_section_media) {
            addEntryIfPresent(cards, entryByGroup, DeviceCapabilityGroup.RECORD);
            if (wifiProvisionSupported) {
                cards.add(halfPage(PAGE_RECORDED_AUDIO,
                        R.string.record_audio_list_title, R.drawable.ic_lucide_record));
            }
            if (avDebugSupported) {
                cards.add(halfPage(PAGE_AV_PROTOCOL_DEBUG,
                        R.string.record_av_debug_title, R.drawable.ic_lucide_settings));
                cards.add(halfPage(PAGE_AV_PARAMS_CONFIG,
                        R.string.record_av_params_title, R.drawable.ic_lucide_sound));
            }
            if (rtspSupported) {
                cards.add(halfPage(PAGE_RTSP_PREVIEW,
                        R.string.record_rtsp_test, R.drawable.ic_lucide_record));
            }
            return cards;
        }
        if (spec.titleRes() == R.string.device_section_more) {
            if (findEarSupported) {
                cards.add(halfPage(PAGE_FIND_DEVICE,
                        R.string.find_device_title, R.drawable.ic_lucide_find));
            }
            addEntryIfPresent(cards, entryByGroup, DeviceCapabilityGroup.FUNCTION);
            if (wifiProvisionSupported) {
                cards.add(halfPage(PAGE_OTA,
                        R.string.record_ota_title, R.drawable.ic_lucide_settings));
            }
            if (wifiProvisionSupported && SHOW_WIFI_PROVISION_ENTRY) {
                cards.add(halfPage(PAGE_WIFI_PROVISION,
                        R.string.record_wifi_provision_title, R.drawable.ic_lucide_settings));
            }
            if (wifiProvisionSupported && SHOW_MTU_ENTRY) {
                cards.add(halfPage(PAGE_MTU,
                        R.string.record_mtu_entry, R.drawable.ic_lucide_settings));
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
                selected && device.isLive(),
                selected && device.isConnecting());
    }

    @NonNull
    private String modelName(@NonNull String modelId) {
        for (DeviceProfileView profile : catalog.models()) {
            if (profile.modelId().equals(modelId)) {
                return profile.displayName().isBlank() ? modelId : profile.displayName();
            }
        }
        return modelId;
    }
}
