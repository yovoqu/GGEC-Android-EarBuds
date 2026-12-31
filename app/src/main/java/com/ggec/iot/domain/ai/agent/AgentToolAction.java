package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * 收敛后的面向用户的具体工具动作枚举：
 * <ul>
 *   <li>将底层协议/内置工具标识统一投影为领域动作语义，避免 UI 层硬编码底层工具名字符串；</li>
 *   <li>未在内置集合中的外部/MCP/子智能体工具回退为 {@link #CUSTOM}，由 UI 结合类别与可读短名展示。</li>
 * </ul>
 */
public enum AgentToolAction {
    TAKE_PHOTO,
    PENDANT_DEVICE_INFO,
    PENDANT_HALL_DETECTION,
    PENDANT_TOUCH_DETECTION,
    HEADSET_BATTERY,
    HEADSET_READ_SWITCHES,
    HEADSET_WRITE_SWITCH,
    HEADSET_DEVICE_INFO,
    MEMORY_RECALL,
    MEMORY_SAVE,
    MEMORY_FORGET,
    MEMORY_UPDATE_CORE,
    SKILL_ACTIVATE,
    SKILL_READ_RESOURCE,
    SKILL_DEACTIVATE,
    READ_ARTIFACT,
    ESCALATE_REASONER,
    STAY_SILENT,
    CUSTOM;

    @NonNull
    public static AgentToolAction fromToolName(@Nullable String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return CUSTOM;
        }
        String normalized = stripNamespace(rawName.trim()).toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "pendant_take_photo", "take_photo" -> TAKE_PHOTO;
            case "pendant_get_device_info" -> PENDANT_DEVICE_INFO;
            case "pendant_set_hall_detection" -> PENDANT_HALL_DETECTION;
            case "pendant_set_touch_detection" -> PENDANT_TOUCH_DETECTION;
            case "hs_get_battery", "get_battery" -> HEADSET_BATTERY;
            case "hs_get_switches" -> HEADSET_READ_SWITCHES;
            case "hs_set_switch" -> HEADSET_WRITE_SWITCH;
            case "hs_get_device_info" -> HEADSET_DEVICE_INFO;
            case "recall_memory" -> MEMORY_RECALL;
            case "save_memory" -> MEMORY_SAVE;
            case "forget_memory" -> MEMORY_FORGET;
            case "update_core_memory", "append_core_memory" -> MEMORY_UPDATE_CORE;
            case "activate_skill" -> SKILL_ACTIVATE;
            case "read_skill_resource" -> SKILL_READ_RESOURCE;
            case "deactivate_skill" -> SKILL_DEACTIVATE;
            case "read_artifact" -> READ_ARTIFACT;
            case "escalate_to_reasoner" -> ESCALATE_REASONER;
            case "stay_silent" -> STAY_SILENT;
            default -> CUSTOM;
        };
    }

    @NonNull
    private static String stripNamespace(@NonNull String name) {
        int sep = name.lastIndexOf("__");
        if (sep >= 0 && sep + 2 < name.length()) {
            return name.substring(sep + 2);
        }
        return name;
    }
}
