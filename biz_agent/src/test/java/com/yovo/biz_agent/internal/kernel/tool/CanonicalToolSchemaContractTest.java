package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.kernel.core.SubAgentToolFactory;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.memory.MemoryTools;
import com.yovo.biz_agent.internal.kernel.skill.SkillActivationTools;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInputSchemaContract;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 全量内置工具入参 Schema 契约门禁测试：
 * <ul>
 *   <li>验证 {@link ToolInputSchemaContract} 对非 Canonical Schema 的精确拦截；</li>
 *   <li>验证 {@link ToolSpec} 构造器强制守护所有自有工具，同时放行第三方 {@link ToolOrigin#EXTERNAL_MCP}；</li>
 *   <li>验证平台全部内置工具 100% 满足 Canonical 契约并可安全编译到 OpenAI / Anthropic / Gemini 方言。</li>
 * </ul>
 */
public final class CanonicalToolSchemaContractTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void rejectsTopLevelCombinatorsEmptyEnumAndUndeclaredRequired() {
        List<String> anyOfViolations = ToolInputSchemaContract.findViolations(
                "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}},\"anyOf\":[{\"required\":[\"a\"]}]}");
        assertFalse(anyOfViolations.isEmpty());
        assertTrue(anyOfViolations.get(0).contains("anyOf"));

        List<String> oneOfViolations = ToolInputSchemaContract.findViolations(
                "{\"oneOf\":[{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}]}");
        assertTrue(oneOfViolations.size() >= 2);

        List<String> emptyEnumViolations = ToolInputSchemaContract.findViolations(
                "{\"type\":\"object\",\"properties\":{\"mode\":{\"type\":\"string\",\"enum\":[]}}}");
        assertFalse(emptyEnumViolations.isEmpty());
        assertTrue(emptyEnumViolations.get(0).contains("enum"));

        List<String> ghostReqViolations = ToolInputSchemaContract.findViolations(
                "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}},\"required\":[\"missing\"]}");
        assertFalse(ghostReqViolations.isEmpty());
        assertTrue(ghostReqViolations.get(0).contains("missing"));
    }

    @Test
    public void toolSpecEnforcesCanonicalSchemaForOwnedToolsButAllowsExternalMcp() {
        String nonCanonicalSchema = "{"
                + "\"type\":\"object\","
                + "\"properties\":{\"a\":{\"type\":\"string\"},\"b\":{\"type\":\"string\"}},"
                + "\"anyOf\":[{\"required\":[\"a\"]},{\"required\":[\"b\"]}]"
                + "}";

        assertThrows(IllegalArgumentException.class, () -> new ToolSpec(
                "bad_builtin",
                "Broken builtin",
                nonCanonicalSchema,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of()));

        // 第三方 MCP Server 原始 schema 允许进入 ToolSpec，由协议网关层按目标方言编译
        ToolSpec mcpSpec = new ToolSpec(
                "mcp_tool",
                "Third-party MCP tool",
                nonCanonicalSchema,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.EXTERNAL_MCP,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of());
        assertEquals("mcp_tool", mcpSpec.name());
    }

    @Test
    public void allBuiltInCoreToolsSatisfyCanonicalContractAndCompileAcrossAllDialects() throws Exception {
        File vaultDir = tempFolder.newFolder("canonical_vault");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                vaultDir, () -> 1_700_000_000_000L, AgentLogger.SILENT);

        try (DefaultMemoryService memory = new DefaultMemoryService(vault, () -> 1_700_000_000_000L, true)) {
            List<ToolExecutor> allBuiltins = new ArrayList<>();
            allBuiltins.addAll(MemoryTools.createAll(memory, () -> 1_700_000_000_000L));
            allBuiltins.addAll(SkillActivationTools.createAll(noOpSkillPort()));
            allBuiltins.add(ReadArtifactToolFactory.create(noOpSpillPort()));
            allBuiltins.add(SubAgentToolFactory.createTool(
                    new SubAgentSpec("planner", "agent.planner", "Delegate deep planning", null, false),
                    noOpSubAgentPort(),
                    null));

            assertTrue("Expected at least 10 core builtin tools", allBuiltins.size() >= 10);

            for (ToolExecutor exec : allBuiltins) {
                ToolSpec spec = exec.spec();
                List<String> violations = ToolInputSchemaContract.findViolations(spec.parametersJsonSchema());
                assertTrue("Tool '" + spec.name() + "' violated canonical schema: " + violations,
                        violations.isEmpty());

                JSONObject raw = new JSONObject(spec.parametersJsonSchema());
                JSONObject openAi = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.OPENAI_FUNCTION, false);
                assertEquals("object", openAi.getString("type"));
                for (String forbidden : ToolInputSchemaContract.FORBIDDEN_TOP_LEVEL_KEYWORDS) {
                    assertFalse("OpenAI schema for " + spec.name() + " must not contain " + forbidden,
                            openAi.has(forbidden));
                }

                JSONObject anthropic = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.ANTHROPIC_TOOL, false);
                assertEquals("object", anthropic.getString("type"));

                JSONObject gemini = YoJsonSchema.compileToolParameters(raw, YoSchemaDialect.GEMINI_SCHEMA, false);
                if (gemini.length() > 0) {
                    assertEquals("OBJECT", gemini.getString("type"));
                    assertFalse("Gemini schema for " + spec.name() + " must strip additionalProperties",
                            gemini.has("additionalProperties"));
                }
            }

            // 验证 forget_memory 在去掉顶层 anyOf 后，空参数仍被运行时校验拒绝
            ToolExecutor forget = allBuiltins.stream()
                    .filter(t -> MemoryTools.TOOL_FORGET.equals(t.spec().name()))
                    .findFirst()
                    .orElseThrow();
            AtomicReference<ToolOutcome> outcomeRef = new AtomicReference<>();
            forget.execute(
                    new ToolInvocationContext("tr1", "sess1", "agent.chat", "c1", "openai:gpt-realtime"),
                    "{}",
                    outcomeRef::set);
            assertTrue(outcomeRef.get() instanceof ToolOutcome.Failure);
            assertEquals("INVALID_ARGUMENTS", ((ToolOutcome.Failure) outcomeRef.get()).errorCode());
        }
    }

    private static SkillPort noOpSkillPort() {
        return new SkillPort() {
            @Override
            public List<SkillManifest> listAvailableForAgent(String agentId, Set<String> availableTools) {
                return List.of();
            }

            @Override
            public String renderLevel1CatalogPrompt(List<SkillManifest> availableSkills) {
                return "";
            }

            @Override
            public ActivatedSkillPayload activate(String sessionId, String skillName) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean deactivate(String sessionId, String skillName) {
                return false;
            }

            @Override
            public SkillResourcePayload readResource(String sessionId, String skillName, String relativePath) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<ActivatedSkillPayload> listActivatedInSession(String sessionId) {
                return List.of();
            }

            @Override
            public void clearSession(String sessionId) {
            }

            @Override
            public void onAvailableToolsChanged(Set<String> availableToolNames) {
            }
        };
    }

    private static ArtifactSpillPort noOpSpillPort() {
        return new ArtifactSpillPort() {
            @Override
            public SpilledArtifact spill(
                    String sessionId, String runId, String label, String mimeType, byte[] bytes) {
                return new SpilledArtifact("artifact://mem/" + sessionId + "/" + label, mimeType, bytes.length, "");
            }

            @Override
            public String readSlice(String uri, int offset, int maxChars) {
                return null;
            }
        };
    }

    private static SubAgentPort noOpSubAgentPort() {
        return (parentRunId, parentScope, spec, taskBrief, sharedExcerpt) ->
                CompletableFuture.completedFuture(new SubAgentPort.SubAgentResult(
                        "child_1",
                        spec.subAgentId(),
                        spec.targetAgentId(),
                        AgentRunState.COMPLETED,
                        "ok",
                        AgentUsage.EMPTY,
                        null,
                        1L));
    }
}
