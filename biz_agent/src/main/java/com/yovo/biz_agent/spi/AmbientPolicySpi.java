package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * 主动陪伴环境意图仲裁策略 SPI：
 * 宿主层可注入业务专属唤醒词、直接指令模式及 Stage B 语义仲裁提示词，
 * 确保内核 {@code AmbientCoreArbiter} 零品牌词、零硬件词耦合。
 */
public interface AmbientPolicySpi {

    /** 中立默认策略：不包含任何品牌词或特定硬件词，采用通用核心意图评判准则。 */
    AmbientPolicySpi DEFAULT = new AmbientPolicySpi() {
    };

    /** 宿主注入的显式唤醒词列表（小写匹配）。 */
    @NonNull
    default List<String> wakePhrases() {
        return List.of();
    }

    /** 宿主注入的直接指令特征词/模式列表（小写子串匹配）。 */
    @NonNull
    default List<String> directCommandPatterns() {
        return List.of();
    }

    /** 宿主可选追加的紧急安全求助触发词（小写子串匹配）。 */
    @NonNull
    default List<String> urgentSafetyPhrases() {
        return List.of();
    }

    /** Stage B 轻量语义仲裁模型系统提示词指令。 */
    @NonNull
    default String arbiterPromptDirective(@NonNull String personaDisplayName) {
        return "You are a strict silence arbiter for a personal companion assistant named "
                + personaDisplayName + ".\n"
                + "Decide whether an ambient background speech transcript is genuinely directed at "
                + personaDisplayName
                + " or is a critical request for assistance or information that clearly warrants interrupting the user.\n"
                + "DEFAULT TO reply=false. Reject bystander chatter, conversations with other people, media audio, "
                + "loud exclamations, casual self-talk, or ambiguous remarks.\n"
                + "Output ONLY valid JSON: {\"reply\":true|false,\"urgency\":1..10,\"reason\":\"brief\"}.";
    }
}
