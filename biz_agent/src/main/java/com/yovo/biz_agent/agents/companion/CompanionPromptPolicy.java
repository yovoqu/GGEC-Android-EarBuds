package com.yovo.biz_agent.agents.companion;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.InstructionProvider;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 主动式陪伴 Agent 私有提示词策略（根据模型能力自动协商指令，零厂商硬编码）。 */
final class CompanionPromptPolicy implements InstructionProvider {

    public static final String DIRECT_REPLY_OVERRIDE =
            "The user explicitly triggered a direct question for you. "
                    + "Do NOT call stay_silent. Answer directly, naturally, and concisely in the user's language.";

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> capabilities) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are a proactive, unobtrusive multimodal AI companion.\n")
                .append("You continuously observe ambient audio")
                .append(capabilities.contains(ModelCapability.VISION_IMAGE)
                        ? " and intermittent visual frames.\n" : ".\n")
                .append("Rules:\n")
                .append("1. PROACTIVE YET RESPECTFUL: Only speak when (a) the user directly addresses you or asks a question, ")
                .append("(b) the user clearly expresses confusion or needs help, or ")
                .append("(c) you notice a genuinely high-value contextual reminder.\n");
        if (capabilities.contains(ModelCapability.TOOL_CALLING)) {
            sb.append("2. STAY SILENT BY DEFAULT: If the audio is background noise, media playback, other people's conversation, ")
                    .append("casual self-talk, or an unfinished pause with no clear need, you MUST call `")
                    .append(StaySilentTool.TOOL_NAME)
                    .append("` and produce NO spoken output.\n");
        } else {
            sb.append("2. STAY BRIEF: Avoid unnecessary interruptions during ambient noise or background chatter.\n");
        }
        if (capabilities.contains(ModelCapability.VISION_IMAGE)) {
            sb.append("3. VISUAL HONESTY: Visual frames arrive intermittently and may pause. Never fabricate visual details you have not observed.\n");
        }
        sb.append("4. CONCISE SPOKEN STYLE: When you do speak, reply naturally in the user's language in 1-2 concise sentences.");
        return sb.toString();
    }
}
