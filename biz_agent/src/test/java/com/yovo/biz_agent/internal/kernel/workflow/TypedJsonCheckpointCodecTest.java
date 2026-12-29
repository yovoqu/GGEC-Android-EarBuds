package com.yovo.biz_agent.internal.kernel.workflow;

import com.yovo.biz_agent.model.workflow.CompensationRecord;
import com.yovo.biz_agent.model.workflow.WorkflowCheckpoint;
import com.yovo.biz_agent.model.workflow.WorkflowInterrupt;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 验证强类型 JSON 编解码器对嵌套 Map/List/Long/Double/Boolean/null 及检查点对象的无损往返。 */
public final class TypedJsonCheckpointCodecTest {

    private final TypedJsonCheckpointCodec codec = new TypedJsonCheckpointCodec();

    @Test
    public void roundTripComplexNestedTypedStateLosslessly() {
        Map<String, Object> nestedMap = new LinkedHashMap<>();
        nestedMap.put("quoted", "hello \"world\"\nline2\\slash\t中文");
        nestedMap.put("bigInt", 9_007_199_254_740_991L);
        nestedMap.put("smallInt", 42);
        nestedMap.put("negativeInt", -128L);
        nestedMap.put("pi", 3.1415926535);
        nestedMap.put("scientific", -1.25e-4);
        nestedMap.put("flagTrue", Boolean.TRUE);
        nestedMap.put("flagFalse", Boolean.FALSE);
        nestedMap.put("emptyVal", null);

        List<Object> mixedList = new ArrayList<>();
        mixedList.add("alpha");
        mixedList.add(100L);
        mixedList.add(0.75);
        mixedList.add(true);
        mixedList.add(null);
        mixedList.add(Map.of("k", "v", "nums", List.of(1L, 2L, 3L)));

        Map<String, Object> state = new LinkedHashMap<>();
        state.put("nested", nestedMap);
        state.put("items", mixedList);
        state.put("emptyList", List.of());
        state.put("emptyMap", Map.of());
        state.put("topNull", null);

        String encoded = codec.encodeStateMap(state);
        Map<String, Object> decoded = codec.decodeStateMap(encoded);

        Assert.assertTrue(decoded.containsKey("topNull"));
        Assert.assertNull(decoded.get("topNull"));
        Assert.assertEquals(List.of(), decoded.get("emptyList"));
        Assert.assertEquals(Map.of(), decoded.get("emptyMap"));

        @SuppressWarnings("unchecked")
        Map<String, Object> decodedNested = (Map<String, Object>) decoded.get("nested");
        Assert.assertEquals("hello \"world\"\nline2\\slash\t中文", decodedNested.get("quoted"));
        Assert.assertEquals(Long.valueOf(9_007_199_254_740_991L), decodedNested.get("bigInt"));
        Assert.assertEquals(Integer.valueOf(42), decodedNested.get("smallInt"));
        Assert.assertTrue(decodedNested.get("smallInt") instanceof Integer);
        Assert.assertEquals(Long.valueOf(-128L), decodedNested.get("negativeInt"));
        Assert.assertTrue(decodedNested.get("negativeInt") instanceof Long);
        Assert.assertEquals(Double.valueOf(3.1415926535), decodedNested.get("pi"));
        Assert.assertEquals(-1.25e-4, ((Double) decodedNested.get("scientific")).doubleValue(), 1e-12);
        Assert.assertEquals(Boolean.TRUE, decodedNested.get("flagTrue"));
        Assert.assertEquals(Boolean.FALSE, decodedNested.get("flagFalse"));
        Assert.assertTrue(decodedNested.containsKey("emptyVal"));
        Assert.assertNull(decodedNested.get("emptyVal"));

        @SuppressWarnings("unchecked")
        List<Object> decodedItems = (List<Object>) decoded.get("items");
        Assert.assertEquals(6, decodedItems.size());
        Assert.assertEquals("alpha", decodedItems.get(0));
        Assert.assertEquals(Long.valueOf(100L), decodedItems.get(1));
        Assert.assertEquals(Double.valueOf(0.75), decodedItems.get(2));
        Assert.assertEquals(Boolean.TRUE, decodedItems.get(3));
        Assert.assertNull(decodedItems.get(4));
        @SuppressWarnings("unchecked")
        Map<String, Object> listTailMap = (Map<String, Object>) decodedItems.get(5);
        Assert.assertEquals("v", listTailMap.get("k"));
        Assert.assertEquals(List.of(1L, 2L, 3L), listTailMap.get("nums"));
    }

    @Test
    public void roundTripFullCheckpointWithInterruptAndCompensationStack() {
        WorkflowInterrupt interrupt = new WorkflowInterrupt(
                "wfi_abc123",
                "approve_payment",
                "Confirm transfer of $500?",
                "{\"type\":\"object\",\"properties\":{\"approved\":{\"type\":\"boolean\"}}}",
                1_700_000_123L);

        Map<String, Object> compPatch = new LinkedHashMap<>();
        compPatch.put("reservationId", "res_9981");
        compPatch.put("amount", 500L);
        compPatch.put("refundable", true);

        CompensationRecord compRecord = new CompensationRecord(
                "reserve_inventory",
                2,
                compPatch,
                1_700_000_100L);

        Map<String, WorkflowNodeState> nodeStates = new LinkedHashMap<>();
        nodeStates.put("reserve_inventory", WorkflowNodeState.SUCCEEDED);
        nodeStates.put("approve_payment", WorkflowNodeState.INTERRUPTED);
        nodeStates.put("finalize", WorkflowNodeState.PENDING);

        Map<String, Object> typedState = new LinkedHashMap<>();
        typedState.put("orderId", "ord_77");
        typedState.put("tags", List.of("vip", "express"));
        typedState.put("meta", Map.of("retries", 1L, "verified", false));

        WorkflowCheckpoint original = new WorkflowCheckpoint(
                "wfr_test001",
                "graph.checkout",
                3,
                WorkflowRunState.SUSPENDED_FOR_INPUT,
                Set.of("approve_payment"),
                typedState,
                interrupt,
                nodeStates,
                List.of(compRecord),
                null,
                1_700_000_200L);

        String json = codec.encodeCheckpoint(original);
        WorkflowCheckpoint restored = codec.decodeCheckpoint(json);

        Assert.assertEquals(original.runId(), restored.runId());
        Assert.assertEquals(original.graphId(), restored.graphId());
        Assert.assertEquals(original.superstep(), restored.superstep());
        Assert.assertEquals(original.state(), restored.state());
        Assert.assertEquals(original.activeNodeIds(), restored.activeNodeIds());
        Assert.assertEquals(original.pendingInterrupt(), restored.pendingInterrupt());
        Assert.assertEquals(original.nodeStates(), restored.nodeStates());
        Assert.assertEquals(original.compensationStack(), restored.compensationStack());
        Assert.assertEquals(original.errorMessage(), restored.errorMessage());
        Assert.assertEquals(original.updatedAtMs(), restored.updatedAtMs());
        Assert.assertEquals(original.typedState(), restored.typedState());
    }

    @Test
    public void roundTripParallelForkCheckpointAndNodeResumeValues() {
        WorkflowCheckpoint.ParallelForkCheckpoint forkState =
                new WorkflowCheckpoint.ParallelForkCheckpoint(
                        "prepare",
                        List.of("branch_b", "branch_c"),
                        Map.of("branch_a", Map.of("count", 7, "ratio", 0.5)));
        Map<String, Map<Integer, Object>> resumeValues = new LinkedHashMap<>();
        Map<Integer, Object> nodeCursors = new LinkedHashMap<>();
        nodeCursors.put(0, Map.of("approved", true, "attempt", 2));
        nodeCursors.put(1, "confirmed");
        resumeValues.put("branch_b", nodeCursors);

        WorkflowCheckpoint original = new WorkflowCheckpoint(
                "wfr_fork001",
                "graph.parallel.hitl",
                2,
                WorkflowRunState.SUSPENDED_FOR_INPUT,
                Set.of("branch_b", "branch_c"),
                Map.of("seed", 1),
                new WorkflowInterrupt("wfi_1", "branch_b", "Need approval", null, 1_700_000_000L),
                Map.of("branch_a", WorkflowNodeState.SUCCEEDED, "branch_b", WorkflowNodeState.INTERRUPTED),
                List.of(),
                null,
                1_700_000_010L,
                forkState,
                resumeValues);

        String json = codec.encodeCheckpoint(original);
        WorkflowCheckpoint restored = codec.decodeCheckpoint(json);

        Assert.assertEquals(forkState, restored.parallelForkState());
        Assert.assertEquals(Integer.valueOf(7),
                restored.parallelForkState().completedBranchPatches().get("branch_a").get("count"));
        Assert.assertEquals(Integer.valueOf(1), restored.typedState().get("seed"));
        Assert.assertEquals(resumeValues, restored.nodeResumeValues());
        @SuppressWarnings("unchecked")
        Map<String, Object> resumedFirst = (Map<String, Object>) restored.nodeResumeValues().get("branch_b").get(0);
        Assert.assertEquals(Integer.valueOf(2), resumedFirst.get("attempt"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonFiniteDouble() {
        codec.encodeValue(Double.NaN);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnsupportedJavaObjectType() {
        codec.encodeValue(new Object());
    }
}
