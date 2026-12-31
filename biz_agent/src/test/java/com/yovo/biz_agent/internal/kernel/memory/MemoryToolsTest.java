package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class MemoryToolsTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void allFiveToolsOperateEndToEndAndReportPolicyRejectionAccurately() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_memory_tools");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);

        try (DefaultMemoryService memory = new DefaultMemoryService(vault, clock::get, true)) {
            Map<String, ToolExecutor> tools = indexByName(MemoryTools.createAll(memory, clock::get));
            assertEquals(5, tools.size());
            assertTrue(tools.containsKey(MemoryTools.TOOL_RECALL));
            assertTrue(tools.containsKey(MemoryTools.TOOL_SAVE));
            assertTrue(tools.containsKey(MemoryTools.TOOL_FORGET));
            assertTrue(tools.containsKey(MemoryTools.TOOL_UPDATE_CORE));
            assertTrue(tools.containsKey(MemoryTools.TOOL_APPEND_CORE));

            ToolInvocationContext ctx = new ToolInvocationContext(
                    "trace_1", "sess_tools", "agent.chat", "call_1", "openai:gpt-4o");

            for (ToolExecutor exec : tools.values()) {
                assertNotNull("Every memory tool must declare displayName", exec.spec().displayName());
                assertNotNull("Every memory tool must declare outputSchemaJson", exec.spec().outputSchemaJson());
                assertTrue("Every memory tool input schema must forbid additionalProperties",
                        exec.spec().parametersJsonSchema().contains("\"additionalProperties\":false"));
            }

            // 1. save_memory (non-triple) rejects privacy secret via structured POLICY Failure (never fake ok)
            ToolOutcome.Failure secretFail = invokeFailure(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "Bank Password")
                    .put("content", "My password is SuperSecret9988")
                    .put("category", "FACT")
                    .toString());
            assertEquals("MEMORY_POLICY_REJECTED", secretFail.errorCode());
            assertEquals(ToolError.Category.POLICY, secretFail.error().category());
            assertFalse(secretFail.retryable());
            assertFalse(secretFail.tripsCircuitBreaker());
            assertTrue("Rejected secret must never persist", memory.listActiveFacts(null).isEmpty());

            // 2. save_memory (triple) rejects forbidden predicate via structured POLICY Failure
            ToolOutcome.Failure forbiddenPredFail = invokeFailure(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "API Key")
                    .put("content", "User credential")
                    .put("subject", "user")
                    .put("predicate", "password")
                    .put("object_value", "12345678")
                    .toString());
            assertEquals("MEMORY_POLICY_REJECTED", forbiddenPredFail.errorCode());
            assertEquals(ToolError.Category.POLICY, forbiddenPredFail.error().category());

            // 3. save_memory accepts valid triple & non-triple facts
            JSONObject savedCity1 = invokeJson(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "User City")
                    .put("content", "User lives in Beijing")
                    .put("category", "PROFILE")
                    .put("subject", "user")
                    .put("predicate", "lives_in")
                    .put("object_value", "Beijing")
                    .put("tags", new JSONArray(List.of("location")))
                    .toString());
            assertTrue(savedCity1.getBoolean("saved"));
            assertEquals("ACTIVATED", savedCity1.getString("outcome"));
            String cityFactId = savedCity1.getString("fact_id");
            assertNotNull(cityFactId);

            long t1 = clock.get();
            clock.addAndGet(60_000L);

            JSONObject savedCity2 = invokeJson(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "User City")
                    .put("content", "User moved to Shanghai")
                    .put("category", "PROFILE")
                    .put("subject", "user")
                    .put("predicate", "lives_in")
                    .put("object_value", "Shanghai")
                    .toString());
            assertTrue(savedCity2.getBoolean("saved"));
            assertEquals("SUPERSEDED_EXISTING", savedCity2.getString("outcome"));

            JSONObject savedCoffee = invokeJson(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "Coffee Habit")
                    .put("content", "User drinks oat latte every afternoon.")
                    .put("category", "PREFERENCE")
                    .toString());
            assertTrue(savedCoffee.getBoolean("saved"));
            String coffeeFactId = savedCoffee.getString("fact_id");

            // 4. recall_memory supports both current state and historical as_of_timestamp_ms
            JSONObject currentRecall = invokeJson(tools.get(MemoryTools.TOOL_RECALL), ctx, new JSONObject()
                    .put("query", "lives_in Beijing Shanghai")
                    .put("top_k", 5)
                    .toString());
            JSONArray currentHits = currentRecall.getJSONArray("hits");
            assertEquals(1, currentHits.length());
            assertEquals("Shanghai", currentHits.getJSONObject(0).getString("object_value"));

            JSONObject historicalRecall = invokeJson(tools.get(MemoryTools.TOOL_RECALL), ctx, new JSONObject()
                    .put("query", "lives_in Beijing Shanghai")
                    .put("top_k", 5)
                    .put("as_of_timestamp_ms", t1 + 1_000L)
                    .toString());
            JSONArray pastHits = historicalRecall.getJSONArray("hits");
            assertEquals(1, pastHits.length());
            assertEquals("Beijing", pastHits.getJSONObject(0).getString("object_value"));

            // 5. update_core_memory + append_core_memory
            JSONObject updateRes = invokeJson(tools.get(MemoryTools.TOOL_UPDATE_CORE), ctx, new JSONObject()
                    .put("key", MemoryService.CORE_KEY_USER)
                    .put("content", "Senior systems architect")
                    .toString());
            assertTrue(updateRes.getBoolean("updated"));

            JSONObject appendRes = invokeJson(tools.get(MemoryTools.TOOL_APPEND_CORE), ctx, new JSONObject()
                    .put("key", MemoryService.CORE_KEY_USER)
                    .put("addition", "Prefers concise replies")
                    .toString());
            assertTrue(appendRes.getBoolean("appended"));

            CoreMemoryBlock userBlock = vault.loadCoreBlock(MemoryService.CORE_KEY_USER);
            assertNotNull(userBlock);
            assertTrue(userBlock.content().contains("Senior systems architect"));
            assertTrue(userBlock.content().contains("Prefers concise replies"));

            // 6. forget_memory by fact_id (truthful deleted flag) and by topic
            JSONObject forgetById = invokeJson(tools.get(MemoryTools.TOOL_FORGET), ctx, new JSONObject()
                    .put("fact_id", coffeeFactId)
                    .toString());
            assertTrue(forgetById.getBoolean("deleted"));
            assertTrue(forgetById.getBoolean("forgotten"));
            assertEquals(coffeeFactId, forgetById.getString("fact_id"));

            JSONObject forgetMissing = invokeJson(tools.get(MemoryTools.TOOL_FORGET), ctx, new JSONObject()
                    .put("fact_id", "non_existent_fact_id")
                    .toString());
            assertFalse("Missing fact_id must truthfully report deleted=false", forgetMissing.getBoolean("deleted"));
            assertFalse(forgetMissing.getBoolean("forgotten"));

            JSONObject forgetByTopic = invokeJson(tools.get(MemoryTools.TOOL_FORGET), ctx, new JSONObject()
                    .put("topic", "Shanghai")
                    .toString());
            assertTrue(forgetByTopic.getBoolean("deleted"));
            assertTrue(forgetByTopic.getBoolean("forgotten"));
            assertTrue(forgetByTopic.getInt("forgotten_fact_count") >= 1);

            // 7. save_memory when memory disabled returns POLICY Failure
            memory.setEnabled(false);
            ToolOutcome.Failure disabledFail = invokeFailure(tools.get(MemoryTools.TOOL_SAVE), ctx, new JSONObject()
                    .put("title", "Should Not Save")
                    .put("content", "Disabled memory must report policy rejection")
                    .toString());
            assertEquals("MEMORY_POLICY_REJECTED", disabledFail.errorCode());
            assertEquals(ToolError.Category.POLICY, disabledFail.error().category());
        }
    }

    private static ToolOutcome.Failure invokeFailure(
            ToolExecutor tool,
            ToolInvocationContext ctx,
            String argsJson) {
        AtomicReference<ToolOutcome> ref = new AtomicReference<>();
        tool.execute(ctx, argsJson, ref::set);
        ToolOutcome outcome = ref.get();
        assertNotNull("Tool must invoke callback", outcome);
        assertTrue("Expected Failure outcome, got " + outcome, outcome instanceof ToolOutcome.Failure);
        return (ToolOutcome.Failure) outcome;
    }

    private static Map<String, ToolExecutor> indexByName(List<ToolExecutor> tools) {
        Map<String, ToolExecutor> out = new LinkedHashMap<>();
        for (ToolExecutor t : tools) {
            out.put(t.spec().name(), t);
        }
        return out;
    }

    private static JSONObject invokeJson(
            ToolExecutor tool,
            ToolInvocationContext ctx,
            String argsJson) throws Exception {
        AtomicReference<ToolOutcome> ref = new AtomicReference<>();
        tool.execute(ctx, argsJson, ref::set);
        ToolOutcome outcome = ref.get();
        assertNotNull("Tool must invoke callback", outcome);
        assertTrue("Expected Respond outcome, got " + outcome, outcome instanceof ToolOutcome.Respond);
        return new JSONObject(((ToolOutcome.Respond) outcome).resultJson());
    }
}
