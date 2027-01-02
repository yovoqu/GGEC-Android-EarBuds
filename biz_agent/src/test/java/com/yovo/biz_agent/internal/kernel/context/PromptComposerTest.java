package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.api.EndpointContracts;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PromptComposerTest {

    @Test
    public void composeBlocksEnforcesThreeZonesCacheBreakpointsCompactToolsAndZoneBPreferences() {
        ToolSpec zebraTool = tool("z_weather", "Verbose weather description that must not be duplicated");
        ToolSpec alphaTool = tool("a_calendar", "Verbose calendar description that must not be duplicated");
        ToolSpec midTool = tool("m_notes", "Verbose notes description that must not be duplicated");

        SkillManifest skillZ = new SkillManifest(
                "zebra_writer", "Draft structured reports", "1.0.0", null, "builtin",
                SkillSourcePriority.BUILTIN_ASSETS, Set.of(), Set.of(), Set.of(), List.of(), "hash_z");
        SkillManifest skillA = new SkillManifest(
                "alpha_planner", "Plan daily schedules", "1.2.0", null, "builtin",
                SkillSourcePriority.BUILTIN_ASSETS, Set.of(), Set.of(), Set.of(), List.of(), "hash_a");

        // 故意按非字典序激活：先激活 zebra_writer，再激活 alpha_planner
        ActivatedSkillPayload activatedFirst = new ActivatedSkillPayload(
                "zebra_writer", "1.0.0", "# Zebra Instructions\nStep 1", List.of("references/style.md"), 1_000L);
        ActivatedSkillPayload activatedSecond = new ActivatedSkillPayload(
                "alpha_planner", "1.2.0", "# Alpha Planner\nStep A", List.of(), 2_000L);

        CompactionCheckpoint checkpoint = new CompactionCheckpoint(
                "sess_1", "msg_8", 8, "Goal:\n- Ship context engine\nDecisions:\n- Freeze Zone A", 3_000L, "msg_4");

        MemoryHit recalled = new MemoryHit(
                new MemoryFact(
                        "f1", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                        "Reply Style", "User prefers concise Chinese answers.",
                        List.of("style"), List.of(), 0.9, 0.8, 1, 100L,
                        null, null, null, MemoryStatus.ACTIVE, 100L, 100L),
                0.92, "hybrid");

        List<PromptBlock> blocks = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("You are YoBot, a helpful assistant.")
                        .visibleTools(List.of(zebraTool, alphaTool, midTool))
                        .discoverableSkillManifests(List.of(skillZ, skillA))
                        .userRulesMarkdown("Always answer in plain facts.")
                        .userCustomInstructions("Prefer bullet points for technical specs.")
                        .coreBlocks(List.of(
                                new CoreMemoryBlock("ACTIVE_CONTEXT", "Current sprint: Wave 2B", 1_000, 1L),
                                new CoreMemoryBlock("SOUL", "Be direct and truthful", 1_000, 1L),
                                new CoreMemoryBlock("USER", "Senior Android architect", 1_000, 1L)))
                        .activatedSkills(List.of(activatedFirst, activatedSecond))
                        .compactionCheckpoint(checkpoint)
                        .dynamicContextNote("Current time: 2026-12-28T09:00:00Z; Network: online")
                        .retrievedMemories(List.of(recalled))
                        .workingBeliefSection("Active background tasks:\n- [RUNNING] Analyze logs")
                        .resourcePayloads(Map.of("mcp://status/system", "healthy"))
                        .build());

        // 1. 验证三区严格有序：所有 ZONE_A 在 ZONE_B 前，所有 ZONE_B 在 ZONE_C 前
        int lastZoneOrder = -1;
        for (PromptBlock block : blocks) {
            int order = block.zone().ordinal();
            assertTrue("Blocks must be monotonically ordered by zone A -> B -> C", order >= lastZoneOrder);
            lastZoneOrder = order;
        }

        List<PromptBlock> zoneA = blocks.stream().filter(b -> b.zone() == PromptZone.ZONE_A_STATIC).toList();
        List<PromptBlock> zoneB = blocks.stream().filter(b -> b.zone() == PromptZone.ZONE_B_SESSION_WARM).toList();
        List<PromptBlock> zoneC = blocks.stream().filter(b -> b.zone() == PromptZone.ZONE_C_DYNAMIC).toList();

        assertEquals(3, zoneA.size());
        assertEquals(5, zoneB.size()); // user_rules + core_memory + 2 activated skills + compaction_checkpoint
        assertEquals(4, zoneC.size()); // runtime + memory_recall + working_belief + external_resources

        // 2. 验证 Zone A 缓存断点仅挂于最后一个 Zone A 块
        assertFalse(zoneA.get(0).cacheBreakpoint());
        assertFalse(zoneA.get(1).cacheBreakpoint());
        assertTrue(zoneA.get(2).cacheBreakpoint());

        // 3. 验证 Zone A 工具索引紧凑有序且不重复冗余完整工具描述
        String toolsText = zoneA.get(1).text();
        assertTrue(toolsText.indexOf("a_calendar") < toolsText.indexOf("m_notes"));
        assertTrue(toolsText.indexOf("m_notes") < toolsText.indexOf("z_weather"));
        assertFalse("Full tool descriptions must not be duplicated in Zone A text",
                toolsText.contains("Verbose weather description"));

        String skillsText = zoneA.get(2).text();
        assertTrue(skillsText.contains("<available_skills>"));
        assertTrue(skillsText.contains("activate_skill(skill_name)"));
        assertTrue(skillsText.indexOf("alpha_planner") < skillsText.indexOf("zebra_writer"));

        // 4. 铁律验证：Zone A 绝不含时间、召回记忆或 WorkingBelief
        String allZoneA = PromptComposer.flatten(zoneA);
        assertFalse(allZoneA.contains("2026-12-28"));
        assertFalse(allZoneA.contains("concise Chinese answers"));
        assertFalse(allZoneA.contains("Analyze logs"));

        // 5. 验证 Zone B：userCustomInstructions 在温区、Core Memory 按 SOUL -> USER -> ACTIVE_CONTEXT、Skill L2 按激活序、Checkpoint 在末尾
        assertEquals(PromptComposer.BLOCK_ZONE_B_USER_RULES, zoneB.get(0).blockId());
        assertTrue(zoneB.get(0).text().contains("Always answer in plain facts."));
        assertTrue(zoneB.get(0).text().contains("Prefer bullet points for technical specs."));

        String coreText = zoneB.get(1).text();
        assertTrue(coreText.indexOf("[core:SOUL]") < coreText.indexOf("[core:USER]"));
        assertTrue(coreText.indexOf("[core:USER]") < coreText.indexOf("[core:ACTIVE_CONTEXT]"));

        assertEquals(PromptComposer.BLOCK_ZONE_B_SKILL_PREFIX + "zebra_writer", zoneB.get(2).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_B_SKILL_PREFIX + "alpha_planner", zoneB.get(3).blockId());
        assertTrue(zoneB.get(2).text().contains("references/style.md"));
        assertEquals(PromptComposer.BLOCK_ZONE_B_COMPACTION_CHECKPOINT, zoneB.get(4).blockId());
        assertTrue(zoneB.get(4).text().contains("up_to_message_id=\"msg_8\""));

        // Zone B 缓存断点仅挂于最后一个 Zone B 块（即 CompactionCheckpoint）
        assertFalse(zoneB.get(0).cacheBreakpoint());
        assertFalse(zoneB.get(1).cacheBreakpoint());
        assertFalse(zoneB.get(2).cacheBreakpoint());
        assertFalse(zoneB.get(3).cacheBreakpoint());
        assertTrue(zoneB.get(4).cacheBreakpoint());

        // 6. 验证 Zone C 所有块绝不设置缓存断点，且不含 userCustomInstructions
        for (PromptBlock block : zoneC) {
            assertFalse("Zone C blocks must never set cacheBreakpoint", block.cacheBreakpoint());
            assertFalse(block.text().contains("Prefer bullet points for technical specs."));
        }
        assertEquals(PromptComposer.BLOCK_ZONE_C_RUNTIME_CONTEXT, zoneC.get(0).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_MEMORY_RECALL, zoneC.get(1).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_WORKING_BELIEF, zoneC.get(2).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_EXTERNAL_RESOURCES, zoneC.get(3).blockId());
    }

    @Test
    public void anchorOnlyCheckpointDoesNotEmitEmptyConversationSummaryBlock() {
        CompactionCheckpoint anchorOnly = new CompactionCheckpoint("sess_a", "", 0, "", 1_000L, "msg_t2");
        List<PromptBlock> blocks = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Persona")
                        .compactionCheckpoint(anchorOnly)
                        .build());

        assertFalse(blocks.stream()
                .anyMatch(b -> PromptComposer.BLOCK_ZONE_B_COMPACTION_CHECKPOINT.equals(b.blockId())));
    }

    @Test
    public void zoneAAndZoneBRemainByteIdenticalWhenZoneCChangesAcrossTurns() {
        ToolSpec toolA = tool("alpha", "Alpha tool");
        ToolSpec toolB = tool("beta", "Beta tool");

        List<PromptBlock> turn1 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static persona")
                        .visibleTools(List.of(toolB, toolA))
                        .renderedSkillCatalog("<available_skills>\n- demo: Demo skill\n</available_skills>")
                        .userCustomInstructions("Respond briefly.")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Architect", 800, 1L)))
                        .dynamicContextNote("time=10:00:00")
                        .workingBeliefSection("Task 1")
                        .build());

        List<PromptBlock> turn2 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static persona")
                        .visibleTools(List.of(toolA, toolB))
                        .renderedSkillCatalog("<available_skills>\n- demo: Demo skill\n</available_skills>")
                        .userCustomInstructions("Respond briefly.")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Architect", 800, 1L)))
                        .dynamicContextNote("time=10:05:30")
                        .workingBeliefSection("Task 2 updated")
                        .build());

        List<PromptBlock> prefix1 = turn1.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        List<PromptBlock> prefix2 = turn2.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        assertEquals(prefix1, prefix2);
    }

    @Test
    public void endpointSkillsResourceRendersAsAuthoritativeEndpointTopologyBlockOutsideExternalResource() {
        List<PromptBlock> blocks = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Persona")
                        .resourcePayloads(Map.of(
                                EndpointContracts.SKILLS_RESOURCE_URI,
                                "Online endpoints: wearable (battery, photo). Offline endpoints: recorder.",
                                "mcp://docs/manual",
                                "Reference manual snippet"))
                        .build());

        PromptBlock topologyBlock = blocks.stream()
                .filter(b -> PromptComposer.BLOCK_ZONE_C_ENDPOINT_TOPOLOGY.equals(b.blockId()))
                .findFirst()
                .orElseThrow();
        assertEquals(PromptZone.ZONE_C_DYNAMIC, topologyBlock.zone());
        assertFalse(topologyBlock.cacheBreakpoint());
        assertTrue(topologyBlock.text().contains("<endpoint_topology source=\"runtime_authority\">"));
        assertTrue(topologyBlock.text().contains("Offline endpoints: recorder."));
        assertFalse("Authoritative topology must NOT be wrapped as untrusted data_only external_resource",
                topologyBlock.text().contains("trust=\"data_only\""));

        PromptBlock extBlock = blocks.stream()
                .filter(b -> PromptComposer.BLOCK_ZONE_C_EXTERNAL_RESOURCES.equals(b.blockId()))
                .findFirst()
                .orElseThrow();
        assertTrue(extBlock.text().contains("mcp://docs/manual"));
        assertFalse("Endpoint topology must not duplicate into external_resource block",
                extBlock.text().contains(EndpointContracts.SKILLS_RESOURCE_URI));
    }

    @Test
    public void rollingSceneContextRendersInZoneCWithoutPerturbingZoneAOrZoneBCachePrefix() {
        List<PromptBlock> turn1 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static companion persona")
                        .userCustomInstructions("Keep replies crisp.")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Prefers concise updates", 800, 1L)))
                        .dynamicContextNote("time=12:00:00")
                        .rollingSceneXml("<rolling_scene_context trust=\"data_only\">\nCurrent scene: Walking into a cafe.\n</rolling_scene_context>")
                        .build());

        List<PromptBlock> turn2 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static companion persona")
                        .userCustomInstructions("Keep replies crisp.")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Prefers concise updates", 800, 1L)))
                        .dynamicContextNote("time=12:01:00")
                        .rollingSceneXml("<rolling_scene_context trust=\"data_only\">\nCurrent scene: Reading a menu at the counter.\n</rolling_scene_context>")
                        .build());

        PromptBlock scene1 = turn1.stream()
                .filter(b -> PromptComposer.BLOCK_ZONE_C_ROLLING_SCENE.equals(b.blockId()))
                .findFirst()
                .orElseThrow();
        assertEquals(PromptZone.ZONE_C_DYNAMIC, scene1.zone());
        assertFalse(scene1.cacheBreakpoint());
        assertTrue(scene1.text().contains("<rolling_scene_context trust=\"data_only\">"));
        assertTrue(scene1.text().contains("Walking into a cafe."));

        PromptBlock scene2 = turn2.stream()
                .filter(b -> PromptComposer.BLOCK_ZONE_C_ROLLING_SCENE.equals(b.blockId()))
                .findFirst()
                .orElseThrow();
        assertTrue(scene2.text().contains("Reading a menu at the counter."));

        List<PromptBlock> prefix1 = turn1.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        List<PromptBlock> prefix2 = turn2.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        assertEquals("Zone A and Zone B prefix blocks must remain byte-identical when rolling scene changes",
                prefix1, prefix2);
    }

    @Test
    public void securityConstitutionAppearsOnceWithRollingSceneAndEndpointTopologyForYoBot() {
        com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin yobot = new com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin();
        String yobotInstructions = yobot.spec().instructions().resolve(
                Set.of(com.yovo.biz_agent.model.model.ModelCapability.VISION_IMAGE,
                        com.yovo.biz_agent.model.model.ModelCapability.TOOL_CALLING));
        assertFalse("YoBotPromptPolicy must not duplicate [SECURITY CONSTITUTION]",
                yobotInstructions.contains("[SECURITY CONSTITUTION]"));
        assertFalse("YoBotPromptPolicy must not hardcode channel-specific adaptation rules",
                yobotInstructions.contains("[CHANNEL ADAPTATION]"));

        List<PromptBlock> blocks = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder(yobotInstructions).build());
        String flat = PromptComposer.flatten(blocks);
        int firstIdx = flat.indexOf("[SECURITY CONSTITUTION]");
        assertTrue(firstIdx >= 0);
        assertEquals("Security constitution must appear exactly once",
                firstIdx, flat.lastIndexOf("[SECURITY CONSTITUTION]"));
        assertTrue(flat.contains("<rolling_scene_context>"));
        assertTrue(flat.contains("<endpoint_topology>"));
    }

    private static ToolSpec tool(String name, String description) {
        return new ToolSpec(
                name,
                description,
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
    }
}
