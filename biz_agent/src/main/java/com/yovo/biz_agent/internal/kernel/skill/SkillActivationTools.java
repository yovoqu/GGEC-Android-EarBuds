package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 平台基座内置技能渐进式披露工具集（{@code activate_skill} / {@code read_skill_resource} / {@code deactivate_skill}）。
 * <p>严格对齐 {@link ToolCategory#AGENT_ORCHESTRATION}、{@link ToolOrigin#BUILTIN_CORE} 与
 * {@link ToolRiskTier#TIER_0_READ_ONLY}（不触发高危 HITL 审批）；其中 {@code activate_skill} 与
 * {@code deactivate_skill} 修改会话激活状态，标记为非只读幂等写屏障（{@code readOnly = false, idempotent = true}），
 * 防止同回合并发调用 {@code [activate_skill, read_skill_resource]} 时出现只读抢跑竞态。</p>
 */
public final class SkillActivationTools {

    public static final String OWNER_ID = "builtin.skill";
    public static final String TOOL_ACTIVATE_SKILL = "activate_skill";
    public static final String TOOL_READ_SKILL_RESOURCE = "read_skill_resource";
    public static final String TOOL_DEACTIVATE_SKILL = "deactivate_skill";

    private static final ToolAnnotations SESSION_STATE_BARRIER_ANNOTATIONS =
            new ToolAnnotations(false, false, true, false);

    private SkillActivationTools() {
    }

    @NonNull
    public static List<ToolExecutor> createAll(@NonNull SkillPort skillPort) {
        Objects.requireNonNull(skillPort, "skillPort");
        return List.of(
                activateSkillTool(skillPort),
                readSkillResourceTool(skillPort),
                deactivateSkillTool(skillPort));
    }

    @NonNull
    public static AgentSubscription registerAll(
            @NonNull ToolRegistry toolRegistry,
            @NonNull SkillPort skillPort) {
        Objects.requireNonNull(toolRegistry, "toolRegistry");
        Objects.requireNonNull(skillPort, "skillPort");
        return toolRegistry.replaceOwnerTools(OWNER_ID, createAll(skillPort));
    }

    private static final String ACTIVATE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"activated\":{\"type\":\"boolean\"},"
            + "\"status\":{\"type\":\"string\"},"
            + "\"already_active\":{\"type\":\"boolean\"},"
            + "\"skill_name\":{\"type\":\"string\"},"
            + "\"version\":{\"type\":\"string\"},"
            + "\"activated_at_ms\":{\"type\":\"integer\"},"
            + "\"instructions_loaded_in_system_context\":{\"type\":\"boolean\"},"
            + "\"references\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},"
            + "\"resource_paths\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}"
            + "},"
            + "\"required\":[\"activated\",\"status\",\"skill_name\"]"
            + "}";

    private static final String READ_RESOURCE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"status\":{\"type\":\"string\"},"
            + "\"skill_name\":{\"type\":\"string\"},"
            + "\"relative_path\":{\"type\":\"string\"},"
            + "\"mime_type\":{\"type\":\"string\"},"
            + "\"content_text\":{\"type\":\"string\"},"
            + "\"byte_size\":{\"type\":\"integer\"},"
            + "\"truncated\":{\"type\":\"boolean\"}"
            + "},"
            + "\"required\":[\"status\",\"skill_name\",\"relative_path\",\"content_text\"]"
            + "}";

    private static final String DEACTIVATE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"status\":{\"type\":\"string\"},"
            + "\"deactivated\":{\"type\":\"boolean\"},"
            + "\"skill_name\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"status\",\"deactivated\",\"skill_name\"]"
            + "}";

    @NonNull
    public static ToolExecutor activateSkillTool(@NonNull SkillPort skillPort) {
        Objects.requireNonNull(skillPort, "skillPort");
        ToolSpec spec = new ToolSpec(
                TOOL_ACTIVATE_SKILL,
                "Activate an available skill by name to load its Level 2 workflow instructions and list of reference/asset resources into the current session.",
                "{\"type\":\"object\",\"properties\":{\"skill_name\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Exact kebab-case name of the skill from <available_skills>.\"}},\"required\":[\"skill_name\"],\"additionalProperties\":false}",
                ToolCategory.AGENT_ORCHESTRATION,
                ToolExecutionClass.INTERACTIVE_TURN,
                SESSION_STATE_BARRIER_ANNOTATIONS,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "启用专业技能",
                ACTIVATE_OUTPUT_SCHEMA,
                true);

        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String skillName = args.optString("skill_name", "").trim();
                    if (skillName.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "skill_name is required")));
                        return;
                    }
                    boolean alreadyActive = skillPort.isActivatedInSession(context.sessionId(), skillName);
                    ActivatedSkillPayload payload = skillPort.activateForAgent(
                            context.sessionId(),
                            context.agentId(),
                            skillName);

                    JSONArray resources = new JSONArray();
                    for (String path : payload.resourcePaths()) {
                        resources.put(path);
                    }
                    JSONObject out = new JSONObject()
                            .put("activated", true)
                            .put("status", alreadyActive ? "ALREADY_ACTIVE" : "ACTIVATED")
                            .put("already_active", alreadyActive)
                            .put("skill_name", payload.skillName())
                            .put("version", payload.version())
                            .put("activated_at_ms", payload.activatedAtMs())
                            .put("instructions_loaded_in_system_context", true)
                            .put("references", resources)
                            .put("resource_paths", resources);
                    if (alreadyActive) {
                        out.put("message", "Skill is already active in this session; full instructions remain loaded in system context.");
                    } else {
                        out.put("summary", summarizeBodyFirstLine(payload.bodyMarkdown()));
                        out.put("message", "Skill activated. Full Level 2 instructions are injected into the system context.");
                    }
                    callback.accept(ToolOutcome.Respond.json(out.toString()));
                } catch (SkillException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                            ex.errorCode().name(), ex.getMessage())));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS",
                            ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    @NonNull
    public static ToolExecutor readSkillResourceTool(@NonNull SkillPort skillPort) {
        Objects.requireNonNull(skillPort, "skillPort");
        ToolSpec spec = new ToolSpec(
                TOOL_READ_SKILL_RESOURCE,
                "Read a Level 3 reference document or asset file belonging to an activated skill. Only relative paths under references/ or assets/ are allowed.",
                "{\"type\":\"object\",\"properties\":{\"skill_name\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Exact kebab-case name of the activated skill.\"},\"relative_path\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Normalized relative path under references/ or assets/ (e.g. references/guide.md).\"}},\"required\":[\"skill_name\",\"relative_path\"],\"additionalProperties\":false}",
                ToolCategory.AGENT_ORCHESTRATION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "读取技能资料",
                READ_RESOURCE_OUTPUT_SCHEMA,
                true);

        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String skillName = args.optString("skill_name", "").trim();
                    String relativePath = args.optString("relative_path", "").trim();
                    if (skillName.isEmpty() || relativePath.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS",
                                "skill_name and relative_path are required")));
                        return;
                    }
                    SkillResourcePayload payload =
                            skillPort.readResource(context.sessionId(), skillName, relativePath);

                    JSONObject out = new JSONObject()
                            .put("status", "RESOURCE_LOADED")
                            .put("skill_name", payload.skillName())
                            .put("relative_path", payload.relativePath())
                            .put("mime_type", payload.mimeType())
                            .put("content_text", payload.contentText())
                            .put("byte_size", payload.byteSize())
                            .put("truncated", payload.truncated());
                    callback.accept(ToolOutcome.Respond.json(out.toString()));
                } catch (SkillException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                            ex.errorCode().name(), ex.getMessage())));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS",
                            ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    @NonNull
    public static ToolExecutor deactivateSkillTool(@NonNull SkillPort skillPort) {
        Objects.requireNonNull(skillPort, "skillPort");
        ToolSpec spec = new ToolSpec(
                TOOL_DEACTIVATE_SKILL,
                "Deactivate an active skill in the current session when its instructions are no longer needed.",
                "{\"type\":\"object\",\"properties\":{\"skill_name\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Exact kebab-case name of the skill to deactivate.\"}},\"required\":[\"skill_name\"],\"additionalProperties\":false}",
                ToolCategory.AGENT_ORCHESTRATION,
                ToolExecutionClass.INTERACTIVE_TURN,
                SESSION_STATE_BARRIER_ANNOTATIONS,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "停用专业技能",
                DEACTIVATE_OUTPUT_SCHEMA,
                true);

        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String skillName = args.optString("skill_name", "").trim();
                    if (skillName.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "skill_name is required")));
                        return;
                    }
                    boolean deactivated = skillPort.deactivate(context.sessionId(), skillName);
                    JSONObject out = new JSONObject()
                            .put("status", deactivated ? "DEACTIVATED" : "NOT_ACTIVE")
                            .put("deactivated", deactivated)
                            .put("skill_name", skillName);
                    callback.accept(ToolOutcome.Respond.json(out.toString()));
                } catch (SkillException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                            ex.errorCode().name(), ex.getMessage())));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS",
                            ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    @NonNull
    private static String summarizeBodyFirstLine(@NonNull String bodyMarkdown) {
        for (String line : bodyMarkdown.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed.length() > 160 ? trimmed.substring(0, 160) + "..." : trimmed;
            }
        }
        return "";
    }
}
