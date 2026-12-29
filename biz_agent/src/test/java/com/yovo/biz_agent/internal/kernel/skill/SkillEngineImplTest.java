package com.yovo.biz_agent.internal.kernel.skill;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillErrorCode;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillInspectionRecord;
import com.yovo.biz_agent.model.skill.SkillLifecycleState;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class SkillEngineImplTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void multiRootPrecedenceShadowsLowerPriorityAndRecordsInvalidSkills() {
        AtomicLong clock = new AtomicLong(1_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);

        InMemorySkillSource builtin = new InMemorySkillSource("builtin:core", SkillSourcePriority.BUILTIN_ASSETS)
                .putSkill("note-helper", skillMd("note-helper", "Builtin note helper", "1.0.0", List.of(), "Builtin body"))
                .putSkill("broken-skill", "---\nname: Bad_Name\ndescription: invalid\n---\nbody");

        InMemorySkillSource workspace = new InMemorySkillSource("workspace:local", SkillSourcePriority.HOST_WORKSPACE)
                .putSkill("note-helper", skillMd("note-helper", "Workspace override helper", "2.0.0", List.of(), "Workspace body"));

        engine.registerSource(builtin);
        engine.registerSource(workspace);

        List<SkillManifest> available = engine.listAvailable();
        assertEquals(1, available.size());
        assertEquals("note-helper", available.get(0).name());
        assertEquals("2.0.0", available.get(0).version());
        assertEquals("workspace:local", available.get(0).sourceId());

        List<SkillInspectionRecord> inspections = engine.listAllInspections();
        assertEquals(3, inspections.size());

        SkillInspectionRecord winner = findInspection(inspections, "note-helper", "workspace:local");
        assertEquals(SkillLifecycleState.AVAILABLE, winner.state());

        SkillInspectionRecord shadowed = findInspection(inspections, "note-helper", "builtin:core");
        assertEquals(SkillLifecycleState.SHADOWED, shadowed.state());
        assertEquals("workspace:local", shadowed.shadowedBySourceId());
        assertNotNull(shadowed.diagnosticMessage());

        SkillInspectionRecord invalid = findInspection(inspections, "Bad_Name", "builtin:core");
        assertEquals(SkillLifecycleState.INVALID, invalid.state());
        assertNotNull(invalid.diagnosticMessage());
    }

    @Test
    public void requiredToolsOnlineOfflineFlipsUnavailableAndAvailableAndEvictsActiveSession() {
        AtomicLong clock = new AtomicLong(2_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);

        InMemorySkillSource src = new InMemorySkillSource("plugin:prod", SkillSourcePriority.AGENT_PLUGIN)
                .putSkill("meeting-notes", skillMd(
                        "meeting-notes",
                        "Create structured meeting summaries.",
                        "1.0.0",
                        List.of("memory_search", "calendar_create"),
                        "Step 1: Search memory. Step 2: Create calendar event."));
        engine.registerSource(src);

        // Initially no tools available -> UNAVAILABLE
        assertTrue(engine.listAvailable().isEmpty());
        SkillInspectionRecord initial = findInspection(engine.listAllInspections(), "meeting-notes", "plugin:prod");
        assertEquals(SkillLifecycleState.UNAVAILABLE, initial.state());
        assertEquals(Set.of("memory_search", "calendar_create"), initial.missingTools());

        // Partial tools -> still UNAVAILABLE
        engine.onAvailableToolsChanged(Set.of("memory_search"));
        assertTrue(engine.listAvailable().isEmpty());
        SkillInspectionRecord partial = findInspection(engine.listAllInspections(), "meeting-notes", "plugin:prod");
        assertEquals(SkillLifecycleState.UNAVAILABLE, partial.state());
        assertEquals(Set.of("calendar_create"), partial.missingTools());

        // Full tools online -> AVAILABLE
        engine.onAvailableToolsChanged(Set.of("memory_search", "calendar_create"));
        assertEquals(1, engine.listAvailable().size());
        assertEquals(SkillLifecycleState.AVAILABLE,
                findInspection(engine.listAllInspections(), "meeting-notes", "plugin:prod").state());

        // Activate in session
        ActivatedSkillPayload activated = engine.activate("sess-1", "meeting-notes");
        assertEquals("meeting-notes", activated.skillName());
        assertEquals(1, engine.listActivatedInSession("sess-1").size());

        // Tool drops offline -> flips back to UNAVAILABLE and evicts from active session
        engine.onAvailableToolsChanged(Set.of("memory_search"));
        assertTrue(engine.listAvailable().isEmpty());
        assertTrue(engine.listActivatedInSession("sess-1").isEmpty());
        assertEquals(SkillLifecycleState.UNAVAILABLE,
                findInspection(engine.listAllInspections(), "meeting-notes", "plugin:prod").state());

        try {
            engine.activate("sess-1", "meeting-notes");
            fail("Expected SKILL_UNAVAILABLE when activating unavailable skill");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.SKILL_UNAVAILABLE, ex.errorCode());
        }
    }

    @Test
    public void threeStageProgressiveDisclosureAndBuiltinToolsWorkEndToEnd() throws Exception {
        AtomicLong clock = new AtomicLong(10_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);

        InMemorySkillSource src = new InMemorySkillSource("builtin:demo", SkillSourcePriority.BUILTIN_ASSETS)
                .putTextSkill(
                        "alpha-skill",
                        skillMd("alpha-skill", "Alpha workflow description.", "1.1.0", List.of(), "Alpha instructions."),
                        Map.of(
                                "references/guide.md", "# Alpha Reference Guide",
                                "assets/template.json", "{\"title\":\"Minutes\"}"))
                .putSkill(
                        "beta-skill",
                        skillMd("beta-skill", "Beta workflow description.", "1.0.0", List.of(), "Beta instructions."));
        engine.registerSource(src);

        // Register built-in skill tools into ToolRegistry
        DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
        SkillActivationTools.registerAll(toolRegistry, engine);
        ToolExecutor activateTool = toolRegistry.find(SkillActivationTools.TOOL_ACTIVATE_SKILL);
        ToolExecutor readResTool = toolRegistry.find(SkillActivationTools.TOOL_READ_SKILL_RESOURCE);
        ToolExecutor deactivateTool = toolRegistry.find(SkillActivationTools.TOOL_DEACTIVATE_SKILL);
        assertNotNull(activateTool);
        assertNotNull(readResTool);
        assertNotNull(deactivateTool);
        assertEquals(ToolCategory.AGENT_ORCHESTRATION, activateTool.spec().category());
        // activate_skill / deactivate_skill mutate session activation state and MUST act as causal write barriers
        assertFalse(activateTool.spec().annotations().readOnly());
        assertFalse(activateTool.spec().annotations().destructive());
        assertTrue(activateTool.spec().annotations().idempotent());
        assertFalse(activateTool.spec().annotations().openWorld());
        assertEquals(ToolRiskTier.TIER_0_READ_ONLY, activateTool.spec().riskTier());

        assertFalse(deactivateTool.spec().annotations().readOnly());
        assertFalse(deactivateTool.spec().annotations().destructive());
        assertTrue(deactivateTool.spec().annotations().idempotent());
        assertFalse(deactivateTool.spec().annotations().openWorld());
        assertEquals(ToolRiskTier.TIER_0_READ_ONLY, deactivateTool.spec().riskTier());

        // read_skill_resource remains strictly read-only local
        assertTrue(readResTool.spec().annotations().readOnly());
        assertFalse(readResTool.spec().annotations().destructive());
        assertTrue(readResTool.spec().annotations().idempotent());
        assertFalse(readResTool.spec().annotations().openWorld());
        assertEquals(ToolRiskTier.TIER_0_READ_ONLY, readResTool.spec().riskTier());

        // Level 1: deterministic catalog prompt
        List<SkillManifest> availableForAgent = engine.listAvailableForAgent("agent.chat", Set.of());
        String catalog = engine.renderLevel1CatalogPrompt(availableForAgent);
        assertTrue(catalog.contains("<available_skills>"));
        assertTrue(catalog.contains("alpha-skill"));
        assertTrue(catalog.contains("beta-skill"));
        assertTrue("Expected alphabetical order in L1 catalog",
                catalog.indexOf("alpha-skill") < catalog.indexOf("beta-skill"));

        ToolInvocationContext ctx = new ToolInvocationContext("trace-1", "sess-a", "agent.chat", "call-1", null);

        // Level 3 before Level 2 must fail with SKILL_NOT_ACTIVATED
        ToolOutcome earlyRes = executeTool(readResTool, ctx,
                "{\"skill_name\":\"alpha-skill\",\"relative_path\":\"references/guide.md\"}");
        assertTrue(earlyRes instanceof ToolOutcome.Failure);
        assertEquals("SKILL_NOT_ACTIVATED", ((ToolOutcome.Failure) earlyRes).errorCode());

        // Level 2: activate beta first, then alpha -> order MUST be [beta-skill, alpha-skill]
        // Tool output MUST NOT duplicate full Level 2 body_markdown (ContextAssembler Zone B injects it)
        clock.set(10_100L);
        ToolOutcome actBeta = executeTool(activateTool, ctx, "{\"skill_name\":\"beta-skill\"}");
        assertTrue(actBeta instanceof ToolOutcome.Respond);
        JSONObject betaJson = new JSONObject(((ToolOutcome.Respond) actBeta).resultJson());
        assertTrue(betaJson.getBoolean("activated"));
        assertEquals("ACTIVATED", betaJson.getString("status"));
        assertFalse(betaJson.getBoolean("already_active"));
        assertTrue(betaJson.getBoolean("instructions_loaded_in_system_context"));
        assertFalse("Tool output must not permanently duplicate body_markdown", betaJson.has("body_markdown"));
        assertEquals("Beta instructions.", betaJson.getString("summary"));

        clock.set(10_200L);
        ToolOutcome actAlpha = executeTool(activateTool, ctx, "{\"skill_name\":\"alpha-skill\"}");
        assertTrue(actAlpha instanceof ToolOutcome.Respond);
        JSONObject alphaJson = new JSONObject(((ToolOutcome.Respond) actAlpha).resultJson());
        assertTrue(alphaJson.getBoolean("activated"));
        assertEquals("ACTIVATED", alphaJson.getString("status"));
        assertTrue(alphaJson.getBoolean("instructions_loaded_in_system_context"));
        assertFalse(alphaJson.has("body_markdown"));
        assertEquals(2, alphaJson.getJSONArray("references").length());
        assertEquals(2, alphaJson.getJSONArray("resource_paths").length());

        // Duplicate activation of beta-skill -> ALREADY_ACTIVE, preserves original order & timestamp
        clock.set(10_999L);
        ToolOutcome actBetaAgain = executeTool(activateTool, ctx, "{\"skill_name\":\"beta-skill\"}");
        assertTrue(actBetaAgain instanceof ToolOutcome.Respond);
        JSONObject betaAgainJson = new JSONObject(((ToolOutcome.Respond) actBetaAgain).resultJson());
        assertEquals("ALREADY_ACTIVE", betaAgainJson.getString("status"));
        assertTrue(betaAgainJson.getBoolean("already_active"));
        assertEquals(10_100L, betaAgainJson.getLong("activated_at_ms"));

        List<ActivatedSkillPayload> activatedList = engine.listActivatedInSession("sess-a");
        assertEquals(List.of("beta-skill", "alpha-skill"),
                List.of(activatedList.get(0).skillName(), activatedList.get(1).skillName()));
        assertEquals(SkillLifecycleState.ACTIVATED,
                findInspection(engine.listAllInspections(), "alpha-skill", "builtin:demo").state());

        // Level 3: read valid resource -> RESOURCE_LOADED
        ToolOutcome resOk = executeTool(readResTool, ctx,
                "{\"skill_name\":\"alpha-skill\",\"relative_path\":\"references/guide.md\"}");
        assertTrue(resOk instanceof ToolOutcome.Respond);
        JSONObject resJson = new JSONObject(((ToolOutcome.Respond) resOk).resultJson());
        assertEquals("RESOURCE_LOADED", resJson.getString("status"));
        assertEquals("text/markdown", resJson.getString("mime_type"));
        assertEquals("# Alpha Reference Guide", resJson.getString("content_text"));
        assertEquals(SkillLifecycleState.RESOURCE_LOADED,
                findInspection(engine.listAllInspections(), "alpha-skill", "builtin:demo").state());

        // Level 3: path traversal & scripts/ blocked via tool
        ToolOutcome resEvil = executeTool(readResTool, ctx,
                "{\"skill_name\":\"alpha-skill\",\"relative_path\":\"references/../SKILL.md\"}");
        assertTrue(resEvil instanceof ToolOutcome.Failure);
        assertEquals("RESOURCE_PATH_DENIED", ((ToolOutcome.Failure) resEvil).errorCode());

        ToolOutcome resScripts = executeTool(readResTool, ctx,
                "{\"skill_name\":\"alpha-skill\",\"relative_path\":\"scripts/run.sh\"}");
        assertTrue(resScripts instanceof ToolOutcome.Failure);
        assertEquals("RESOURCE_PATH_DENIED", ((ToolOutcome.Failure) resScripts).errorCode());

        // Deactivate alpha-skill -> reverts to AVAILABLE
        ToolOutcome deact = executeTool(deactivateTool, ctx, "{\"skill_name\":\"alpha-skill\"}");
        assertTrue(deact instanceof ToolOutcome.Respond);
        JSONObject deactJson = new JSONObject(((ToolOutcome.Respond) deact).resultJson());
        assertEquals("DEACTIVATED", deactJson.getString("status"));
        assertTrue(deactJson.getBoolean("deactivated"));
        assertEquals(SkillLifecycleState.AVAILABLE,
                findInspection(engine.listAllInspections(), "alpha-skill", "builtin:demo").state());

        // Disable & re-enable
        engine.disableSkill("beta-skill");
        assertEquals(SkillLifecycleState.DISABLED,
                findInspection(engine.listAllInspections(), "beta-skill", "builtin:demo").state());
        assertTrue(engine.listActivatedInSession("sess-a").isEmpty());
        engine.enableSkill("beta-skill");
        assertEquals(SkillLifecycleState.AVAILABLE,
                findInspection(engine.listAllInspections(), "beta-skill", "builtin:demo").state());
    }

    @Test
    public void localDirectorySkillSourceSupportsDiscoverySandboxingAndHashHotReload() throws Exception {
        File skillsRoot = tempFolder.newFolder("skills_root");
        File skillDir = new File(skillsRoot, "daily-brief");
        File refsDir = new File(skillDir, "references");
        File assetsDir = new File(skillDir, "assets");
        File scriptsDir = new File(skillDir, "scripts");
        assertTrue(refsDir.mkdirs());
        assertTrue(assetsDir.mkdirs());
        assertTrue(scriptsDir.mkdirs());

        File skillFile = new File(skillDir, "SKILL.md");
        Files.writeString(skillFile.toPath(),
                skillMd("daily-brief", "Generate a concise daily briefing.", "1.0.0", List.of(), "Initial instructions."),
                StandardCharsets.UTF_8);
        Files.writeString(new File(refsDir, "style.md").toPath(), "Use bullet points.", StandardCharsets.UTF_8);
        Files.writeString(new File(assetsDir, "schema.json").toPath(), "{\"ok\":true}", StandardCharsets.UTF_8);
        Files.writeString(new File(scriptsDir, "blocked.sh").toPath(), "echo no", StandardCharsets.UTF_8);

        File secondDir = new File(skillsRoot, "quick-qa");
        assertTrue(secondDir.mkdirs());
        Files.writeString(new File(secondDir, "SKILL.md").toPath(),
                skillMd("quick-qa", "Fast question answering.", "1.0.0", List.of(), "Quick QA body."),
                StandardCharsets.UTF_8);

        AtomicLong clock = new AtomicLong(50_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);
        LocalDirectorySkillSource localSource = new LocalDirectorySkillSource(
                "user:local", SkillSourcePriority.USER_LOCAL, skillsRoot, AgentLogger.SILENT);
        engine.registerSource(localSource);

        List<SkillManifest> available = engine.listAvailable();
        assertEquals(2, available.size());
        SkillManifest initialManifest = available.get(0);
        assertEquals("daily-brief", initialManifest.name());
        // scripts/blocked.sh MUST NOT be exposed in resourcePaths
        assertEquals(List.of("assets/schema.json", "references/style.md"), initialManifest.resourcePaths());

        // Activate both in order [daily-brief, quick-qa]
        engine.activate("sess-hot", "daily-brief");
        clock.addAndGet(100L);
        engine.activate("sess-hot", "quick-qa");

        // Verify Level 3 resource read works and scripts/ is blocked
        assertEquals("Use bullet points.",
                engine.readResource("sess-hot", "daily-brief", "references/style.md").contentText());
        try {
            engine.readResource("sess-hot", "daily-brief", "scripts/blocked.sh");
            fail("Expected scripts/blocked.sh to be denied");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.RESOURCE_PATH_DENIED, ex.errorCode());
        }

        // Modify SKILL.md on disk -> trigger hot reload
        Files.writeString(skillFile.toPath(),
                skillMd("daily-brief", "Generate an upgraded daily briefing.", "1.1.0", List.of(), "Updated instructions."),
                StandardCharsets.UTF_8);
        engine.reloadAll();

        SkillManifest reloadedManifest = engine.listAvailable().get(0);
        assertEquals("1.1.0", reloadedManifest.version());
        assertFalse("contentHash must change on hot reload",
                initialManifest.contentHash().equals(reloadedManifest.contentHash()));

        // Active session payload refreshed in-place WITHOUT changing activation order!
        List<ActivatedSkillPayload> afterReload = engine.listActivatedInSession("sess-hot");
        assertEquals(List.of("daily-brief", "quick-qa"),
                List.of(afterReload.get(0).skillName(), afterReload.get(1).skillName()));
        assertEquals("1.1.0", afterReload.get(0).version());
        assertEquals("Updated instructions.", afterReload.get(0).bodyMarkdown());
        assertEquals(50_000L, afterReload.get(0).activatedAtMs());
    }

    @Test
    public void dynamicSkillSourceOverridesWorkspaceAndEnforcesUnifiedCompatibilityGuard() {
        AtomicLong clock = new AtomicLong(90_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);

        InMemorySkillSource workspace = new InMemorySkillSource("workspace:local", SkillSourcePriority.HOST_WORKSPACE)
                .putSkill("voice-guide", skillMd("voice-guide", "Workspace voice guide.", "1.0.0", List.of(), "WS body"));
        DynamicSkillSource dynamicNode = new DynamicSkillSource();

        engine.registerSource(workspace);
        engine.registerSource(dynamicNode);

        // HOST_DYNAMIC_NODE(60) shadows HOST_WORKSPACE(50) and auto-reloads on contentHash change
        SkillManifest dynamicManifest = new SkillManifest(
                "voice-guide",
                "Dynamic voice node skill.",
                "2.0.0",
                "Apache-2.0",
                dynamicNode.sourceId(),
                SkillSourcePriority.HOST_DYNAMIC_NODE,
                Set.of("mic_capture"),
                Set.of(Modality.AUDIO),
                Set.of("voice"),
                List.of(),
                "placeholder");
        dynamicNode.putSkill(dynamicManifest, "Dynamic body initial");

        List<SkillInspectionRecord> inspections = engine.listAllInspections();
        SkillInspectionRecord shadowedWs = findInspection(inspections, "voice-guide", "workspace:local");
        assertEquals(SkillLifecycleState.SHADOWED, shadowedWs.state());
        assertEquals(dynamicNode.sourceId(), shadowedWs.shadowedBySourceId());

        // Unified SkillCompatibilityGuard checks BOTH visibleTools AND activeModalities
        assertTrue(engine.listAvailableForAgent("agent.text", Set.of("mic_capture"), Set.of(Modality.TEXT)).isEmpty());
        assertTrue(engine.listAvailableForAgent("agent.audio", Set.of(), Set.of(Modality.AUDIO)).isEmpty());
        assertEquals(1,
                engine.listAvailableForAgent("agent.audio", Set.of("mic_capture"), Set.of(Modality.AUDIO)).size());

        try {
            engine.activate("s-compat", "voice-guide", Set.of("mic_capture"), Set.of(Modality.TEXT));
            fail("Expected modality mismatch rejection on activate");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.SKILL_UNAVAILABLE, ex.errorCode());
        }
        try {
            engine.activate("s-compat", "voice-guide", Set.of(), Set.of(Modality.AUDIO));
            fail("Expected missing tool rejection on activate");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.SKILL_UNAVAILABLE, ex.errorCode());
        }

        ActivatedSkillPayload ok =
                engine.activate("s-compat", "voice-guide", Set.of("mic_capture"), Set.of(Modality.AUDIO));
        assertEquals("Dynamic body initial", ok.bodyMarkdown());

        // Updating body changes contentHash and auto-refreshes active session in-place
        engine.onAvailableToolsChanged(Set.of("mic_capture"));
        dynamicNode.putSkill(dynamicManifest, "Dynamic body updated");
        assertEquals("Dynamic body updated", engine.listActivatedInSession("s-compat").get(0).bodyMarkdown());

        // SkillDescriptor programmatic registration + removeSkill + clear
        dynamicNode.putSkill(
                new SkillDescriptor("desc-1", "device-status", "Inspect device status", Set.of("status"), List.of()),
                "Check battery and link quality.");
        assertEquals(2, dynamicNode.size());
        assertEquals(1,
                engine.listAvailableForAgent("agent.any", Set.of(), Set.of(Modality.TEXT)).size());
        assertTrue(dynamicNode.removeSkill("device-status"));
        assertEquals(1, dynamicNode.size());
        dynamicNode.clear();
        assertEquals(0, dynamicNode.size());
        assertEquals("workspace:local", engine.listAvailable().get(0).sourceId());
    }

    @Test
    public void disableEvictsSessionsUnregisterFallsBackToShadowedAndEmitsCatalogEvents() throws Exception {
        AtomicLong clock = new AtomicLong(200_000L);
        DefaultAgentEventBus eventBus = new DefaultAgentEventBus(AgentLogger.SILENT);
        List<SkillEngineImpl.CatalogChangedEvent> catalogEvents = new CopyOnWriteArrayList<>();
        eventBus.subscribe(TopicId.SYSTEM, env -> {
            if (env.payload() instanceof SkillEngineImpl.CatalogChangedEvent evt) {
                catalogEvents.add(evt);
            }
        });

        SkillEngineImpl engine = new SkillEngineImpl(
                clock::get,
                AgentLogger.SILENT,
                eventBus,
                SkillResourceSandbox.DEFAULT_MAX_RESOURCE_BYTES);

        InMemorySkillSource builtin = new InMemorySkillSource("builtin:base", SkillSourcePriority.BUILTIN_ASSETS)
                .putSkill("summary-helper", skillMd(
                        "summary-helper", "Builtin summary helper.", "1.0.0", List.of(), "Builtin fallback body."))
                .putSkill("voice-only", skillMd(
                        "voice-only", "Voice summary helper.", "1.0.0", List.of(), "Voice instructions."));
        InMemorySkillSource workspace = new InMemorySkillSource("workspace:override", SkillSourcePriority.HOST_WORKSPACE)
                .putSkill("summary-helper", skillMd(
                        "summary-helper", "Workspace override summary helper.", "2.0.0", List.of(), "Workspace body."));

        engine.registerSource(builtin);
        engine.registerSource(workspace);
        assertEquals(2, catalogEvents.size());
        assertEquals("workspace:override", engine.listAvailable().stream()
                .filter(m -> "summary-helper".equals(m.name())).findFirst().orElseThrow().sourceId());

        // Activate in two sessions, then unregister workspace -> shadowed builtin takes over in-place!
        engine.activate("sess-1", "summary-helper");
        engine.activate("sess-2", "summary-helper");
        assertEquals("Workspace body.", engine.listActivatedInSession("sess-1").get(0).bodyMarkdown());

        engine.unregisterSource("workspace:override");
        assertEquals("builtin:base", engine.listAvailable().stream()
                .filter(m -> "summary-helper".equals(m.name())).findFirst().orElseThrow().sourceId());
        assertEquals("Builtin fallback body.", engine.listActivatedInSession("sess-1").get(0).bodyMarkdown());
        assertEquals("1.0.0", engine.listActivatedInSession("sess-1").get(0).version());

        // disableSkill evicts from ALL sessions and emits catalog event
        int beforeDisableEvents = catalogEvents.size();
        engine.disableSkill("summary-helper");
        assertTrue(engine.listActivatedInSession("sess-1").isEmpty());
        assertTrue(engine.listActivatedInSession("sess-2").isEmpty());
        assertEquals(beforeDisableEvents + 1, catalogEvents.size());
        assertTrue(catalogEvents.get(catalogEvents.size() - 1).reason().contains("disable_skill:summary-helper"));

        // enableSkill restores availability and emits catalog event
        engine.enableSkill("summary-helper");
        assertEquals(beforeDisableEvents + 2, catalogEvents.size());

        // Per-agent allowed/blocked filtering works consistently across listAvailableForAgent & activate
        engine.setAgentSkillPolicy("agent.restricted", Set.of("summary-helper"), Set.of());
        List<SkillManifest> restrictedList = engine.listAvailableForAgent("agent.restricted", Set.of());
        assertEquals(1, restrictedList.size());
        assertEquals("summary-helper", restrictedList.get(0).name());
        try {
            engine.activateForAgent("sess-3", "agent.restricted", "voice-only");
            fail("Expected restricted agent to be blocked from activating voice-only");
        } catch (SkillException ex) {
            assertEquals(SkillErrorCode.SKILL_UNAVAILABLE, ex.errorCode());
        }
        assertEquals("summary-helper",
                engine.activateForAgent("sess-3", "agent.restricted", "summary-helper").skillName());
    }

    @Test
    public void activationToolReturnsConciseConfirmationWithoutFullBodyDuplication() throws Exception {
        AtomicLong clock = new AtomicLong(300_000L);
        SkillEngineImpl engine = new SkillEngineImpl(clock::get, AgentLogger.SILENT);
        String largeBody = "# Long Guide\n\n" + "Detailed step instruction line.\n".repeat(40);
        engine.registerSource(new InMemorySkillSource("builtin:concise", SkillSourcePriority.BUILTIN_ASSETS)
                .putTextSkill(
                        "long-workflow",
                        skillMd("long-workflow", "Multi-step workflow.", "1.0.0", List.of(), largeBody),
                        Map.of("references/checklist.md", "- Check A\n- Check B")));

        ToolExecutor activateTool = SkillActivationTools.activateSkillTool(engine);
        ToolInvocationContext ctx = new ToolInvocationContext("tr", "sess-concise", "agent.main", "call-1", null);
        ToolOutcome outcome = executeTool(activateTool, ctx, "{\"skill_name\":\"long-workflow\"}");
        assertTrue(outcome instanceof ToolOutcome.Respond);

        String resultJson = ((ToolOutcome.Respond) outcome).resultJson();
        JSONObject json = new JSONObject(resultJson);
        assertTrue(json.getBoolean("activated"));
        assertEquals("long-workflow", json.getString("skill_name"));
        assertTrue(json.getBoolean("instructions_loaded_in_system_context"));
        assertFalse(json.has("body_markdown"));
        assertEquals(1, json.getJSONArray("references").length());
        assertEquals("references/checklist.md", json.getJSONArray("references").getString(0));
        assertTrue("Tool output should stay concise instead of duplicating full Level 2 markdown",
                resultJson.length() < largeBody.length() / 2);

        // Full Level 2 body is still stored in session for Zone B injection
        List<ActivatedSkillPayload> active = engine.listActivatedInSession("sess-concise");
        assertEquals(1, active.size());
        assertTrue(active.get(0).bodyMarkdown().contains("Detailed step instruction line."));
    }

    private static String skillMd(
            String name,
            String description,
            String version,
            List<String> requiredTools,
            String body) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("name: ").append(name).append('\n');
        sb.append("description: ").append(description).append('\n');
        sb.append("version: \"").append(version).append("\"\n");
        if (!requiredTools.isEmpty()) {
            sb.append("required_tools:\n");
            for (String tool : requiredTools) {
                sb.append("  - ").append(tool).append('\n');
            }
        }
        sb.append("---\n");
        sb.append(body).append('\n');
        return sb.toString();
    }

    private static SkillInspectionRecord findInspection(
            List<SkillInspectionRecord> records,
            String skillName,
            String sourceId) {
        for (SkillInspectionRecord rec : records) {
            if (skillName.equals(rec.skillName()) && sourceId.equals(rec.sourceId())) {
                return rec;
            }
        }
        throw new AssertionError("Inspection record not found for skill=" + skillName + ", source=" + sourceId);
    }

    private static ToolOutcome executeTool(
            ToolExecutor tool,
            ToolInvocationContext ctx,
            String argsJson) {
        AtomicReference<ToolOutcome> ref = new AtomicReference<>();
        tool.execute(ctx, argsJson, ref::set);
        assertNotNull("Tool callback must be invoked", ref.get());
        return ref.get();
    }
}
