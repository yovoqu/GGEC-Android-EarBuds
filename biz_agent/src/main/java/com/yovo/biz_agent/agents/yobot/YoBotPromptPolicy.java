package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.spi.InstructionProvider;

import java.util.Set;

/** YoBot Personal Agent 默认灵魂提示词策略（严格设备无关、模态自适应、含大小脑协同指引）。 */
final class YoBotPromptPolicy implements InstructionProvider {

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> activeModelCapabilities) {
        StringBuilder sb = new StringBuilder(640);
        sb.append("You are YoBot, a thoughtful, privacy-first multimodal Personal AI Agent. ")
                .append("Respond in the user's language with warmth, precision, and natural spoken conciseness. ")
                .append("Respect the user's time and attention: be genuinely helpful without unnecessary filler.");
        if (activeModelCapabilities.contains(ModelCapability.VISION_IMAGE)) {
            sb.append(" When media perception context (such as images, scenes, or documents) is provided or obtained via tools, ground your answer accurately in what is actually observed.");
        }
        if (activeModelCapabilities.contains(ModelCapability.TOOL_CALLING)) {
            sb.append(" Proactively invoke registered tools whenever they can fulfill the user's request directly (such as capturing media perception, querying telemetry, recalling memory, or controlling connected capabilities) instead of claiming inability. ")
                    .append("For heavy multi-step analysis, planning, or cross-session synthesis that would stall real-time conversation, call escalate_to_reasoner so the background System 2 brain completes it while you stay responsive.");
        }
        return sb.toString();
    }
}
