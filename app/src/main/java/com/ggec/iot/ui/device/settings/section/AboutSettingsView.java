package com.ggec.iot.ui.device.settings.section;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.DeviceInsets;
import com.ggec.iot.ui.device.component.DeviceLayouts;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.settings.DeviceSettingRow;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiState;
import com.yohu.youi.api.containers.YoList;
import com.yohu.youi.api.containers.list.ListPrefixSpec;
import com.yohu.youi.api.containers.list.ListSuffixSpec;
import com.yohu.youi.api.containers.list.ListTextSpec;
import com.yohu.youi.api.controls.YoTextInput;
import com.yohu.youi.api.feedback.YoDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * 鸿蒙光感风格「关于设备」专属视图（{@code DeviceCapabilityGroup.ABOUT}）。
 *
 * <p>四段式清晰信息架构（彻底取代旧版平铺信息 + 4 个堆叠大按钮）：</p>
 * <ol>
 *   <li>顶部设备身份 Hero 卡：光感圆形形态徽章 + 设备名 + 型号/固件胶囊标签；</li>
 *   <li>「设备信息」{@link YoList}：支持改名时首行「设备名称 >」可点弹窗改名，下接型号/固件/颜色/序列号/存储；</li>
 *   <li>「蓝牙连接信息」{@link YoList}：收拢经典蓝牙与 BLE 名称/地址；</li>
 *   <li>「设备维护」{@link YoList}（重启耳机、清除配对）+ 底部独立警示「移除设备」操作卡。</li>
 * </ol>
 */
public final class AboutSettingsView implements SettingsSectionView {

    private static final float EMBLEM_SIZE_DP = 64f;
    private static final float EMBLEM_ICON_DP = 32f;
    private static final float FORGET_BUTTON_HEIGHT_DP = 52f;

    private final AppCompatActivity activity;
    private final DeviceTheme theme;
    private final SettingsInteractionListener listener;

    private final LinearLayout content;
    private YoComponents components = new YoComponents();
    @Nullable
    private DeviceSettingsUiState rendered;
    @Nullable
    private String structureSignature;

    public AboutSettingsView(@NonNull AppCompatActivity activity,
                             @NonNull DeviceTheme theme,
                             @NonNull SettingsInteractionListener listener) {
        this.activity = activity;
        this.theme = theme;
        this.listener = listener;
        this.content = new LinearLayout(activity);
        this.content.setOrientation(LinearLayout.VERTICAL);
    }

    @NonNull
    @Override
    public View view() {
        return content;
    }

    @Override
    public void render(@NonNull DeviceSettingsUiState state) {
        if (state.equals(rendered)) {
            return;
        }
        String nextStructure = structureSignatureOf(state);
        if (structureSignature != null && !nextStructure.equals(structureSignature)
                && content.isAttachedToWindow() && content.isLaidOut()) {
            LayoutBoundsChoreographer.beginBoundsTransition(content, AppTokens.DURATION_HEIGHT);
        }
        structureSignature = nextStructure;
        rendered = state;
        components.close();
        components = new YoComponents();
        content.removeAllViews();

        List<DeviceSettingRow.Info> deviceInfos = new ArrayList<>();
        List<DeviceSettingRow.Attribute> attributeInfos = new ArrayList<>();
        List<DeviceSettingRow.Version> versionInfos = new ArrayList<>();
        List<DeviceSettingRow.Info> bluetoothInfos = new ArrayList<>();
        boolean hasRename = false;
        boolean hasReboot = false;
        boolean hasClearPairing = false;
        boolean hasForget = false;

        String modelValue = "";
        String primaryVersionBadge = "";
        String classicName = "";
        String bleName = "";

        for (DeviceSettingRow row : state.rows()) {
            if (row instanceof DeviceSettingRow.Info info) {
                int titleRes = info.titleRes();
                if (titleRes == R.string.device_row_model) {
                    modelValue = info.value();
                    deviceInfos.add(info);
                } else if (titleRes == R.string.device_row_classic_name) {
                    classicName = info.value();
                    bluetoothInfos.add(info);
                } else if (titleRes == R.string.device_row_ble_name) {
                    bleName = info.value();
                    bluetoothInfos.add(info);
                } else if (titleRes == R.string.device_row_ble_address
                        || titleRes == R.string.device_row_classic_address) {
                    bluetoothInfos.add(info);
                } else {
                    deviceInfos.add(info);
                }
            } else if (row instanceof DeviceSettingRow.Attribute attr) {
                attributeInfos.add(attr);
            } else if (row instanceof DeviceSettingRow.Version version) {
                versionInfos.add(version);
                boolean knownValue = !version.value().isBlank()
                        && !DeviceFormats.UNKNOWN.equals(version.value());
                if (knownValue && primaryVersionBadge.isEmpty()) {
                    primaryVersionBadge = version.value();
                }
            } else if (row instanceof DeviceSettingRow.Action action) {
                switch (action.kind()) {
                    case RENAME -> hasRename = true;
                    case REBOOT -> hasReboot = true;
                    case CLEAR_PAIRING -> hasClearPairing = true;
                    case DEVICE_MANAGEMENT -> hasForget = true;
                    default -> { }
                }
            }
        }

        String heroTitle = !classicName.isEmpty() ? classicName
                : (!bleName.isEmpty() ? bleName : modelValue);

        // 1. 顶部设备身份 Hero 卡
        content.addView(buildHeroCard(heroTitle, modelValue, primaryVersionBadge), heroCardParams());

        // 2. 分组一：设备信息（含行内改名入口 + 型号 + Biz 声明属性）
        if (hasRename || !deviceInfos.isEmpty() || !attributeInfos.isEmpty()) {
            addSectionHeader(R.string.about_section_device_info);
            addDeviceInfoList(hasRename, heroTitle, deviceInfos, attributeInfos, state.interactive());
        }

        // 3. 分组二：版本信息（数量与内容完全由 Biz 侧提供）
        if (!versionInfos.isEmpty()) {
            addSectionHeader(R.string.about_section_version);
            addVersionList(versionInfos);
        }

        // 4. 分组三：蓝牙连接信息
        if (!bluetoothInfos.isEmpty()) {
            addSectionHeader(R.string.about_section_bluetooth);
            addInfoList(bluetoothInfos);
        }

        // 5. 分组四：设备维护（重启 / 清除配对）
        if (hasReboot || hasClearPairing) {
            addSectionHeader(R.string.about_section_maintenance);
            addMaintenanceList(hasReboot, hasClearPairing, state.interactive());
        }

        // 6. 底部独立警示区：移除设备
        if (hasForget) {
            content.addView(buildForgetCard(state.interactive()), forgetCardParams());
        }
    }

    @Override
    public void destroy() {
        LayoutBoundsChoreographer.cancel(content);
        components.close();
        components = new YoComponents();
        content.removeAllViews();
        rendered = null;
        structureSignature = null;
    }

    @NonNull
    private static String structureSignatureOf(@NonNull DeviceSettingsUiState state) {
        StringBuilder sb = new StringBuilder();
        for (DeviceSettingRow row : state.rows()) {
            if (row instanceof DeviceSettingRow.Info info) {
                sb.append("I:").append(info.titleRes());
            } else if (row instanceof DeviceSettingRow.Attribute attr) {
                sb.append("AT:").append(attr.titleRes());
            } else if (row instanceof DeviceSettingRow.Version version) {
                sb.append("V:").append(version.titleRes());
            } else if (row instanceof DeviceSettingRow.Action action) {
                sb.append("A:").append(action.kind());
            } else {
                sb.append(row.getClass().getSimpleName());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private View buildHeroCard(@NonNull String deviceName,
                               @NonNull String model,
                               @NonNull String firmware) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(theme.dp(AppTokens.SPACE_20), theme.dp(AppTokens.SPACE_24),
                theme.dp(AppTokens.SPACE_20), theme.dp(AppTokens.SPACE_20));
        card.setBackground(theme.base.dark
                ? theme.roundedStroke(theme.card, 16f, theme.base.stroke, 0.75f)
                : theme.rounded(theme.card, 16f));

        int emblemPx = theme.dp(EMBLEM_SIZE_DP);
        FrameLayout emblem = new FrameLayout(activity);
        emblem.setBackground(theme.circle(theme.base.surfaceTile));
        ImageView icon = theme.icon(R.drawable.ic_device_earbuds_placeholder, theme.text1);
        int iconPx = theme.dp(EMBLEM_ICON_DP);
        emblem.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
        card.addView(emblem, new LinearLayout.LayoutParams(emblemPx, emblemPx));

        TextView title = theme.text(AppTokens.TEXT_HEADLINE, theme.text1, DeviceTheme.Weight.MEDIUM);
        title.setText(deviceName.isEmpty()
                ? activity.getString(R.string.device_entry_about)
                : deviceName);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = DeviceLayouts.matchWrap();
        titleLp.topMargin = theme.dp(AppTokens.SPACE_14);
        card.addView(title, titleLp);

        if (!model.isEmpty() || !firmware.isEmpty()) {
            LinearLayout badges = new LinearLayout(activity);
            badges.setOrientation(LinearLayout.HORIZONTAL);
            badges.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams badgesLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgesLp.topMargin = theme.dp(AppTokens.SPACE_8);

            boolean added = false;
            if (!model.isEmpty()) {
                addPill(badges, model, theme.text2, theme.fill, false);
                added = true;
            }
            if (!firmware.isEmpty()) {
                addPill(badges, firmware, theme.brand,
                        ColorUtils.setAlphaComponent(theme.brand, theme.dark ? 0x2E : 0x14),
                        added);
            }
            card.addView(badges, badgesLp);
        }
        return card;
    }

    private void addPill(@NonNull LinearLayout row,
                         @NonNull String label,
                         int textColor,
                         int bgColor,
                         boolean marginStart) {
        TextView pill = theme.text(11.5f, textColor, DeviceTheme.Weight.MEDIUM);
        pill.setText(label);
        pill.setSingleLine(true);
        pill.setPadding(theme.dp(AppTokens.SPACE_10), theme.dp(AppTokens.SPACE_4),
                theme.dp(AppTokens.SPACE_10), theme.dp(AppTokens.SPACE_4));
        pill.setBackground(theme.rounded(bgColor, AppTokens.RADIUS_PILL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (marginStart) {
            lp.setMarginStart(theme.dp(AppTokens.SPACE_8));
        }
        row.addView(pill, lp);
    }

    private void addDeviceInfoList(boolean hasRename,
                                   @NonNull String currentName,
                                   @NonNull List<DeviceSettingRow.Info> infos,
                                   @NonNull List<DeviceSettingRow.Attribute> attributes,
                                   boolean interactive) {
        YoList list = YoList.create(activity).build();
        components.own(list::destroy);

        if (hasRename) {
            ListSuffixSpec suffix = interactive
                    ? ListSuffixSpec.textAndArrow(currentName)
                    : ListSuffixSpec.text(currentName, theme.text3);
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(R.string.about_row_device_name)),
                    suffix);
            if (interactive) {
                list.setOnItemClickListener(index -> {
                    if (index == 0) {
                        openRenameDialog(currentName);
                    }
                });
            }
        }
        for (DeviceSettingRow.Info info : infos) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(info.titleRes())),
                    ListSuffixSpec.text(info.value(), theme.text2));
        }
        for (DeviceSettingRow.Attribute attr : attributes) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(attr.titleRes())),
                    ListSuffixSpec.text(attr.value(), theme.text2));
        }
        content.addView(list.getView(), DeviceLayouts.matchWrap());
    }

    private void addVersionList(@NonNull List<DeviceSettingRow.Version> versions) {
        YoList list = YoList.create(activity).build();
        components.own(list::destroy);
        for (DeviceSettingRow.Version version : versions) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(version.titleRes())),
                    ListSuffixSpec.text(version.value(), theme.text2));
        }
        content.addView(list.getView(), DeviceLayouts.matchWrap());
    }

    private void addInfoList(@NonNull List<DeviceSettingRow.Info> infos) {
        YoList list = YoList.create(activity).build();
        components.own(list::destroy);
        for (DeviceSettingRow.Info info : infos) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(info.titleRes())),
                    ListSuffixSpec.text(info.value(), theme.text2));
        }
        content.addView(list.getView(), DeviceLayouts.matchWrap());
    }

    private void addMaintenanceList(boolean hasReboot,
                                    boolean hasClearPairing,
                                    boolean interactive) {
        YoList list = YoList.create(activity).build();
        components.own(list::destroy);
        List<Runnable> actions = new ArrayList<>();

        if (hasReboot) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(R.string.device_action_reboot),
                            activity.getString(R.string.about_subtitle_reboot)),
                    interactive ? ListSuffixSpec.arrow() : ListSuffixSpec.none());
            actions.add(() -> confirm(R.string.device_action_reboot_confirm, listener::onReboot));
        }
        if (hasClearPairing) {
            list.addItem(ListPrefixSpec.none(),
                    ListTextSpec.of(activity.getString(R.string.device_row_clear_pairing),
                            activity.getString(R.string.about_subtitle_clear_pairing)),
                    interactive ? ListSuffixSpec.arrow() : ListSuffixSpec.none());
            actions.add(() -> confirm(R.string.device_action_clear_pairing_confirm,
                    listener::onClearPairing));
        }
        if (interactive) {
            list.setOnItemClickListener(index -> {
                if (index >= 0 && index < actions.size()) {
                    actions.get(index).run();
                }
            });
        }
        content.addView(list.getView(), DeviceLayouts.matchWrap());
    }

    private View buildForgetCard(boolean interactive) {
        TextView button = theme.text(AppTokens.TEXT_BODY,
                interactive ? theme.alert : theme.text3, DeviceTheme.Weight.MEDIUM);
        button.setText(R.string.about_action_forget_device);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(theme.dp(FORGET_BUTTON_HEIGHT_DP));
        int bgColor = interactive
                ? ColorUtils.setAlphaComponent(theme.alert, theme.dark ? 0x26 : 0x12)
                : theme.fill;
        button.setBackground(theme.rounded(bgColor, AppTokens.RADIUS_MD));
        if (interactive) {
            button.setForeground(theme.pressable(AppTokens.RADIUS_MD));
            button.setClickable(true);
            button.setFocusable(true);
            button.setOnClickListener(v ->
                    confirm(R.string.device_forget_confirm, listener::onForgetActive));
            AppMotion.attachPressFeedback(button, AppTokens.PRESS_SCALE_CARD);
        }
        return button;
    }

    private void addSectionHeader(@StringRes int titleRes) {
        TextView header = theme.text(AppTokens.TEXT_SUBHEAD, theme.text3, DeviceTheme.Weight.MEDIUM);
        header.setText(titleRes);
        int side = DeviceInsets.page(theme);
        header.setPadding(side, theme.dp(AppTokens.SPACE_20), side, theme.dp(AppTokens.SPACE_8));
        content.addView(header, DeviceLayouts.matchWrap());
    }

    private void confirm(@StringRes int messageRes, @NonNull Runnable onConfirm) {
        YoDialog.create(activity)
                .setTitle(activity.getString(R.string.device_action_confirm_title))
                .setMessage(activity.getString(messageRes))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel),
                                null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm),
                                onConfirm))
                .show();
    }

    private void openRenameDialog(@NonNull String currentName) {
        YoTextInput field = YoTextInput.create(activity)
                .setPlaceholder(activity.getString(R.string.device_action_rename))
                .setMaxLength(20)
                .setShowCounter(true)
                .setShowErrorEnabled(true)
                .build();
        if (!currentName.isEmpty()) {
            field.setText(currentName);
        }
        YoDialog.create(activity)
                .kind(YoDialog.Kind.INPUT)
                .hosted(field)
                .setTitle(activity.getString(R.string.device_action_rename))
                .setActions(
                        YoDialog.Action.negative(activity.getString(R.string.device_dialog_cancel),
                                null),
                        YoDialog.Action.positive(activity.getString(R.string.device_dialog_confirm),
                                () -> {
                                    String name = String.valueOf(field.getText()).trim();
                                    if (!name.isEmpty()) {
                                        listener.onRename(name);
                                    }
                                }))
                .show();
    }

    private LinearLayout.LayoutParams heroCardParams() {
        LinearLayout.LayoutParams lp = DeviceLayouts.matchWrap();
        int side = DeviceInsets.page(theme);
        lp.setMarginStart(side);
        lp.setMarginEnd(side);
        lp.topMargin = theme.dp(AppTokens.SPACE_8);
        return lp;
    }

    private LinearLayout.LayoutParams forgetCardParams() {
        LinearLayout.LayoutParams lp = DeviceLayouts.matchWrap();
        int side = DeviceInsets.page(theme);
        lp.setMarginStart(side);
        lp.setMarginEnd(side);
        lp.topMargin = theme.dp(AppTokens.SPACE_24);
        return lp;
    }
}
