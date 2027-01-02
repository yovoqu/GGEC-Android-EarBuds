package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolTraceSummarizer;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 实时通道提示词、工具清单、模式指令与重连摘要装配器（包内高内聚协作者）。
 */
final class RealtimeContextBuilder {

    private static final int DEFAULT_CONTEXT_WINDOW_TOKENS = 32_000;
    private static final int DEFAULT_RESERVED_OUTPUT_TOKENS = 1_024;

    private final ContextPort contextPort;
    private final ToolPort toolPort;
    private final HostPersonaOverride hostPersona;
    @Nullable
    private final Supplier<String> userCustomInstructionsSupplier;

    RealtimeContextBuilder(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull HostPersonaOverride hostPersona) {
        this(contextPort, toolPort, hostPersona, null);
    }

    RealtimeContextBuilder(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull HostPersonaOverride hostPersona,
            @Nullable Supplier<String> userCustomInstructionsSupplier) {
        this.contextPort = Objects.requireNonNull(contextPort, "contextPort");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.userCustomInstructionsSupplier = userCustomInstructionsSupplier;
    }

    @NonNull
    AssembledPrompt assemblePrompt(
            @NonNull RealtimeSessionState state,
            @NonNull AgentSpec spec,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<ToolSpec> visibleTools) {
        return assemblePromptInternal(state, spec, null, endpoint, visibleTools);
    }

    @NonNull
    AssembledPrompt assemblePrompt(
            @NonNull RealtimeSessionState state,
            @NonNull AgentPlugin plugin,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<ToolSpec> visibleTools) {
        return assemblePromptInternal(state, plugin.spec(), plugin, endpoint, visibleTools);
    }

    @NonNull
    private AssembledPrompt assemblePromptInternal(
            @NonNull RealtimeSessionState state,
            @NonNull AgentSpec spec,
            @Nullable AgentPlugin plugin,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<ToolSpec> visibleTools) {
        int ctxWindow = endpoint.descriptor().contextWindow() != null
                ? endpoint.descriptor().contextWindow() : DEFAULT_CONTEXT_WINDOW_TOKENS;
        int reservedOut = endpoint.descriptor().maxOutputTokens() != null
                ? Math.min(4_096, endpoint.descriptor().maxOutputTokens()) : DEFAULT_RESERVED_OUTPUT_TOKENS;
        List<AgentMessage> messages = state.snapshotSessionMessages();
        String latestUserText = state.lastTurnUserText != null && !state.lastTurnUserText.isBlank()
                ? state.lastTurnUserText
                : findLatestUserText(messages);
        ContextPort.ChannelType channelType = state.mode == RealtimeSessionMode.AMBIENT_COMPANION
                ? ContextPort.ChannelType.AMBIENT_COMPANION
                : ContextPort.ChannelType.VOICE_REALTIME;
        String customInstructions = userCustomInstructionsSupplier != null
                ? userCustomInstructionsSupplier.get()
                : null;
        String extraStaticDirective = plugin != null
                ? buildStaticModeDirective(state, plugin, endpoint.descriptor().capabilities())
                : null;
        AssembledPrompt assembled = contextPort.assemble(new ContextPort.AssemblyRequest(
                spec,
                hostPersona,
                state.sessionId != null ? state.sessionId : "",
                messages,
                visibleTools,
                endpoint,
                latestUserText,
                null,
                customInstructions,
                null,
                channelType,
                ctxWindow,
                reservedOut,
                extraStaticDirective));
        state.lastEstimatedInputTokens = assembled.budgetReport().estimatedTotalTokens();
        return assembled;
    }

    @NonNull
    List<ToolSpec> collectToolSpecs(
            @NonNull RealtimeSessionState state,
            @NonNull AgentPlugin plugin,
            @NonNull ResolvedModelEndpoint endpoint) {
        Set<ModelCapability> activeCaps = endpoint.descriptor().capabilities();
        if (!activeCaps.contains(ModelCapability.TOOL_CALLING)) {
            return List.of();
        }
        AgentSpec spec = plugin.spec();
        List<ToolSpec> visible = toolPort.listVisibleTools(
                spec.toolPolicy(), spec.privateTools(), activeCaps);
        List<ToolSpec> filtered = new ArrayList<>(visible.size());
        for (ToolSpec toolSpec : visible) {
            if (plugin.realtimeBehavior().shouldExposeTool(state.mode, toolSpec)) {
                filtered.add(toolSpec);
            }
        }
        return filtered;
    }

    @NonNull
    List<ToolSpec> collectDelegatableToolSpecs(@NonNull AgentPlugin plugin) {
        AgentSpec spec = plugin.spec();
        return toolPort.listVisibleTools(
                spec.toolPolicy(),
                spec.privateTools(),
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING));
    }

    @Nullable
    String buildStaticModeDirective(
            @NonNull RealtimeSessionState state,
            @NonNull AgentPlugin plugin,
            @NonNull Set<ModelCapability> capabilities) {
        StringBuilder sb = new StringBuilder();
        String directive = plugin.realtimeBehavior().modeInstructionDirective(state.mode, capabilities);
        if (directive != null && !directive.isBlank()) {
            sb.append(directive.trim());
        }
        if (!capabilities.contains(ModelCapability.TOOL_CALLING)
                && capabilities.contains(ModelCapability.CLIENT_DELEGATION)) {
            String delegationGuide = buildDelegatableCapabilitiesDirective(plugin);
            if (!delegationGuide.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(delegationGuide);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    @NonNull
    String appendModeDirective(
            @NonNull RealtimeSessionState state,
            @NonNull String basePrompt,
            @NonNull AgentPlugin plugin,
            @NonNull Set<ModelCapability> capabilities) {
        String staticDirective = buildStaticModeDirective(state, plugin, capabilities);
        if (staticDirective == null || staticDirective.isBlank()) {
            return basePrompt;
        }
        // Production ContextAssembler already places extraStaticDirective inside Zone A;
        // only fall back to appending when a minimal test ContextPort ignored extraStaticDirective.
        if (basePrompt.contains(staticDirective)) {
            return basePrompt;
        }
        return basePrompt + "\n\n" + staticDirective;
    }

    @NonNull
    String buildDelegatableCapabilitiesDirective(@NonNull AgentPlugin plugin) {
        List<ToolSpec> tools = collectDelegatableToolSpecs(plugin);
        StringBuilder sb = new StringBuilder(
                "Backend Agent Delegation: You are the real-time full-duplex voice interface backed by an "
                        + "asynchronous Agent Harness via client delegation. Whenever a user request requires "
                        + "controlling devices, reading live telemetry, inspecting camera images, querying or saving "
                        + "memories, activating skills, running workflows, or executing external actions, delegate "
                        + "to the client backend instead of guessing or claiming you cannot perform them.");
        if (!tools.isEmpty()) {
            sb.append("\nDelegatable backend capabilities:");
            int shown = 0;
            for (ToolSpec spec : tools) {
                if (shown >= 16) {
                    sb.append("\n- ... and ").append(tools.size() - shown).append(" more backend tools");
                    break;
                }
                sb.append("\n- ").append(spec.name());
                if (!spec.description().isBlank()) {
                    String desc = spec.description().trim();
                    if (desc.length() > 72) {
                        desc = desc.substring(0, 72).trim() + "...";
                    }
                    sb.append(": ").append(desc);
                }
                shown++;
            }
        }
        return sb.toString();
    }

    @NonNull
    RealtimeBehaviorHook.TurnDetectionPreference resolveTurnDetectionPreference(
            @NonNull RealtimeSessionState state,
            @NonNull AgentPlugin plugin,
            @NonNull Set<ModelCapability> capabilities) {
        if (state.isAutoCloseSingleTurn()
                || state.mode == RealtimeSessionMode.SINGLE_TURN_QA
                || state.mode == RealtimeSessionMode.TOUCH_TO_TALK) {
            return RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT;
        }
        return plugin.realtimeBehavior().turnDetectionPreference(state.mode, state.turnPolicy, capabilities);
    }

    @NonNull
    String resolveDisplayName(@NonNull AgentPlugin plugin) {
        return hostPersona.hasDisplayName()
                ? hostPersona.displayName().trim()
                : plugin.spec().descriptor().displayName();
    }

    @NonNull
    static String buildCompactReplaySummary(@NonNull List<AgentMessage> turns) {
        StringBuilder sb = new StringBuilder(
                "Silent background context from earlier in this conversation (do NOT read aloud):\n");
        int start = Math.max(0, turns.size() - 8);
        boolean any = false;
        for (int i = start; i < turns.size(); i++) {
            AgentMessage m = turns.get(i);
            if (m.role() == AgentMessage.Role.TOOL) {
                for (ContentPart part : m.parts()) {
                    if (part instanceof ContentPart.ToolTrace trace) {
                        String displayName = !trace.displayName().isBlank()
                                ? trace.displayName().trim()
                                : trace.toolName();
                        String summary = resolveToolTraceReplaySummary(trace);
                        if (!summary.isEmpty()) {
                            if (summary.length() > 140) {
                                summary = summary.substring(0, 140).trim() + "...";
                            }
                            sb.append("[Tool ").append(displayName).append(": ")
                                    .append(summary).append("]\n");
                            any = true;
                        }
                    }
                }
                continue;
            }
            if (m.role() != AgentMessage.Role.USER && m.role() != AgentMessage.Role.ASSISTANT) {
                continue;
            }
            String txt = m.plainText().trim();
            if (txt.isEmpty()) {
                continue;
            }
            if (txt.length() > 140) {
                txt = txt.substring(0, 140).trim() + "...";
            }
            sb.append(m.role() == AgentMessage.Role.USER ? "User: " : "Assistant: ")
                    .append(txt).append('\n');
            any = true;
        }
        return any ? sb.toString().trim() : "";
    }

    @NonNull
    private static String resolveToolTraceReplaySummary(@NonNull ContentPart.ToolTrace trace) {
        if (trace.payload().summary() != null && !trace.payload().summary().isBlank()) {
            return trace.payload().summary().trim();
        }
        if (trace.failure() != null) {
            if (trace.failure().message() != null && !trace.failure().message().isBlank()) {
                return trace.failure().message().trim();
            }
            if (trace.failure().code() != null && !trace.failure().code().isBlank()) {
                return trace.failure().code().trim();
            }
        }
        String summarized = ToolTraceSummarizer.summarizeResult(
                trace.payload().resultJson(),
                trace.status() == ToolTraceStatus.FAILED || trace.status() == ToolTraceStatus.CANCELLED);
        if (summarized != null && !summarized.isBlank()) {
            return summarized.trim();
        }
        return trace.status().name();
    }

    @NonNull
    static String buildDelegationFallbackGoal(
            @NonNull RealtimeSessionState state,
            @Nullable String target,
            @Nullable String payloadJson) {
        if (state.liveUserText != null && !state.liveUserText.isBlank()) {
            return state.liveUserText.trim();
        }
        if (state.lastTurnUserText != null && !state.lastTurnUserText.isBlank()) {
            return state.lastTurnUserText.trim();
        }
        if (target != null && !target.isBlank() && !"client".equalsIgnoreCase(target)) {
            return target;
        }
        return payloadJson != null && !payloadJson.isBlank() ? payloadJson : "Fulfill live delegation";
    }

    @Nullable
    private static String findLatestUserText(@NonNull List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            AgentMessage msg = messages.get(i);
            if (msg.role() == AgentMessage.Role.USER) {
                String txt = msg.plainText().trim();
                if (!txt.isEmpty()) {
                    return txt;
                }
            }
        }
        return null;
    }
}
