package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
import com.yovo.biz_agent.model.tool.SkillDescriptor;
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
    public void composeBlocksEnforcesThreeZonesCacheBreakpointsAndStaticPrefixPurity() {
        ToolSpec zebraTool = tool("z_weather", "Get weather forecast");
        ToolSpec alphaTool = tool("a_calendar", "Read calendar events");
        ToolSpec midTool = tool("m_notes", "Search personal notes");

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
                "sess_1", "msg_8", 8, "Goal:\n- Ship context engine\nDecisions:\n- Freeze Zone A", 3_000L);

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
        assertEquals(4, zoneB.size()); // core_memory + 2 activated skills + compaction_checkpoint
        assertEquals(4, zoneC.size()); // runtime + memory_recall + working_belief + external_resources

        // 2. 验证 Zone A 缓存断点仅挂于最后一个 Zone A 块
        assertFalse(zoneA.get(0).cacheBreakpoint());
        assertFalse(zoneA.get(1).cacheBreakpoint());
        assertTrue(zoneA.get(2).cacheBreakpoint());

        // 3. 验证 Zone A 工具目录严格按字典序排序且渲染 Level 1 <available_skills>
        String toolsText = zoneA.get(1).text();
        assertTrue(toolsText.indexOf("a_calendar") < toolsText.indexOf("m_notes"));
        assertTrue(toolsText.indexOf("m_notes") < toolsText.indexOf("z_weather"));

        String skillsText = zoneA.get(2).text();
        assertTrue(skillsText.contains("<available_skills>"));
        assertTrue(skillsText.indexOf("alpha_planner") < skillsText.indexOf("zebra_writer"));

        // 4. 铁律验证：Zone A 绝不含时间、召回记忆或 WorkingBelief
        String allZoneA = PromptComposer.flatten(zoneA);
        assertFalse(allZoneA.contains("2026-12-28"));
        assertFalse(allZoneA.contains("concise Chinese answers"));
        assertFalse(allZoneA.contains("Analyze logs"));

        // 5. 验证 Zone B：Core Memory 按 SOUL -> USER -> ACTIVE_CONTEXT，Skill L2 严格按激活顺序追加，Checkpoint 在末尾
        String coreText = zoneB.get(0).text();
        assertTrue(coreText.indexOf("[core:SOUL]") < coreText.indexOf("[core:USER]"));
        assertTrue(coreText.indexOf("[core:USER]") < coreText.indexOf("[core:ACTIVE_CONTEXT]"));

        assertEquals(PromptComposer.BLOCK_ZONE_B_SKILL_PREFIX + "zebra_writer", zoneB.get(1).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_B_SKILL_PREFIX + "alpha_planner", zoneB.get(2).blockId());
        assertTrue(zoneB.get(1).text().contains("references/style.md"));
        assertEquals(PromptComposer.BLOCK_ZONE_B_COMPACTION_CHECKPOINT, zoneB.get(3).blockId());
        assertTrue(zoneB.get(3).text().contains("up_to_message_id=\"msg_8\""));

        // Zone B 缓存断点仅挂于最后一个 Zone B 块（即 CompactionCheckpoint）
        assertFalse(zoneB.get(0).cacheBreakpoint());
        assertFalse(zoneB.get(1).cacheBreakpoint());
        assertFalse(zoneB.get(2).cacheBreakpoint());
        assertTrue(zoneB.get(3).cacheBreakpoint());

        // 6. 验证 Zone C 所有块绝不设置缓存断点
        for (PromptBlock block : zoneC) {
            assertFalse("Zone C blocks must never set cacheBreakpoint", block.cacheBreakpoint());
        }
        assertEquals(PromptComposer.BLOCK_ZONE_C_RUNTIME_CONTEXT, zoneC.get(0).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_MEMORY_RECALL, zoneC.get(1).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_WORKING_BELIEF, zoneC.get(2).blockId());
        assertEquals(PromptComposer.BLOCK_ZONE_C_EXTERNAL_RESOURCES, zoneC.get(3).blockId());
    }

    @Test
    public void legacyComposeRendersDiscoverableSkillsInZoneAAndPreservesOrder() {
        List<SkillDescriptor> legacySkills = List.of(
                new SkillDescriptor("s2", "z_skill", "Use for Z tasks", Set.of(), List.of()),
                new SkillDescriptor("s1", "a_skill", "Use for A tasks", Set.of(), List.of()));

        String prompt = PromptComposer.compose(
                "You are YoBot.",
                legacySkills,
                Map.of("activated_one", "Do step 1."),
                "Always reply concisely.",
                null,
                List.of(new CoreMemoryBlock("USER", "Prefers Mandarin", 1_600, 1L)),
                "Active background tasks:\n- [RUNNING] Compare proposals",
                "Goal:\n- Build agent",
                List.of(),
                Map.of("mcp://status/latest", "{\"ok\":true}"));

        // 修复旧 Bug：discoverableSkills 必须渲染进 Zone A 的 <available_skills>
        int idxSafety = prompt.indexOf("Security rule:");
        int idxPersona = prompt.indexOf("You are YoBot.");
        int idxCatalog = prompt.indexOf("<available_skills>");
        int idxSkillA = prompt.indexOf("a_skill");
        int idxSkillZ = prompt.indexOf("z_skill");
        int idxCore = prompt.indexOf("<core_memory trust=\"data_only\">");
        int idxActivated = prompt.indexOf("<activated_skill name=\"activated_one\">");
        int idxSummary = prompt.indexOf("<conversation_summary trust=\"data_only\">");
        int idxBelief = prompt.indexOf("<working_belief trust=\"data_only\">");
        int idxResource = prompt.indexOf("<external_resource uri=\"mcp://status/latest\"");

        assertTrue(idxSafety >= 0 && idxSafety < idxPersona);
        assertTrue(idxPersona < idxCatalog);
        assertTrue(idxCatalog < idxSkillA && idxSkillA < idxSkillZ);
        assertTrue(idxSkillZ < idxCore);
        assertTrue(idxCore < idxActivated);
        assertTrue(idxActivated < idxSummary);
        assertTrue(idxSummary < idxBelief);
        assertTrue(idxBelief < idxResource);
    }

    @Test
    public void zoneAAndZoneBRemainByteIdenticalWhenZoneCChangesAcrossTurns() {
        ToolSpec toolA = tool("alpha", "Alpha tool");
        ToolSpec toolB = tool("beta", "Beta tool");

        List<PromptBlock> turn1 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static persona")
                        .visibleTools(List.of(toolB, toolA))
                        .renderedSkillCatalog("<available_skills>\n- demo: Demo skill\n</available_skills>")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Architect", 800, 1L)))
                        .dynamicContextNote("time=10:00:00")
                        .workingBeliefSection("Task 1")
                        .build());

        List<PromptBlock> turn2 = PromptComposer.composeBlocks(
                PromptComposer.CompositionInput.builder("Static persona")
                        .visibleTools(List.of(toolA, toolB)) // 输入顺序改变但输出字典序不变
                        .renderedSkillCatalog("<available_skills>\n- demo: Demo skill\n</available_skills>")
                        .coreBlocks(List.of(new CoreMemoryBlock("USER", "Architect", 800, 1L)))
                        .dynamicContextNote("time=10:05:30")
                        .workingBeliefSection("Task 2 updated")
                        .build());

        List<PromptBlock> prefix1 = turn1.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        List<PromptBlock> prefix2 = turn2.stream().filter(b -> b.zone() != PromptZone.ZONE_C_DYNAMIC).toList();
        assertEquals(prefix1, prefix2);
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
