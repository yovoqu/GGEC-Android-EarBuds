package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.kernel.policy.DefaultPolicyEngine;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ToolErrorJson;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolCircuitState;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * ToolEngineImpl 生产级加固测试：
 * <ul>
 *   <li>卡死工具在超时与父取消时均能立即感知 {@code context.isCancelled() == true}、触发 {@code onCancel} 并中断工作线程；</li>
 *   <li>输出护栏阻断绝不误记熔断器成功（含 HALF_OPEN 探测期）；</li>
 *   <li>完整 {@link ToolInvocationState} 生命周期按顺序发射，零死状态；</li>
 *   <li>私有工具严格受 {@link ToolPolicy#maxRiskTier()} 约束；</li>
 *   <li>全局 + 单工具非阻塞并发舱壁在高并发过载下稳定限流，零 {@code EXECUTOR_REJECTED}；</li>
 *   <li>全局开关动态关闭立即通过 {@link DefaultPolicyEngine} 阻断并留痕。</li>
 * </ul>
 */
public final class ToolEngineHardeningTest {

    @Test
    public void stuckToolReceivesCancellationSignalAndThreadInterruptOnTimeout() throws Exception {
        AtomicLong now = new AtomicLong(1_000L);
        ExecutorService ioPool = Executors.newFixedThreadPool(2);
        ScheduledExecutorService timer = Executors.newScheduledThreadPool(2);
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get),
                new HitlPolicyEngine(now::get, timer),
                new ToolBatchScheduler(ioPool, 4),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                ioPool,
                timer,
                new ToolEngineImpl.Config(8 * 1024, 0, 10L, false))) {

            AtomicBoolean onCancelFired = new AtomicBoolean(false);
            AtomicBoolean contextCancelledObserved = new AtomicBoolean(false);
            AtomicBoolean threadInterruptedObserved = new AtomicBoolean(false);
            CountDownLatch workerExited = new CountDownLatch(1);

            ToolExecutor stuckTool = new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "stuck_io",
                            "Blocks until interrupted",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.STATE_MUTATING_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            120L,
                            Set.of());
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    context.onCancel(() -> onCancelFired.set(true));
                    try {
                        Thread.sleep(10_000L);
                    } catch (InterruptedException interrupted) {
                        threadInterruptedObserved.set(true);
                        contextCancelledObserved.set(context.isCancelled());
                        Thread.currentThread().interrupt();
                    } finally {
                        workerExited.countDown();
                    }
                }
            };
            engine.registerSourceTools("core.stuck", ToolOrigin.BUILTIN_CORE, List.of(stuckTool));

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<ToolCallOutput> outRef = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("t-1", "stuck_io", "{}"),
                    execContext("s-timeout", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                    out -> {
                        outRef.set(out);
                        done.countDown();
                    });

            assertTrue("Timeout output must arrive promptly", done.await(3, TimeUnit.SECONDS));
            assertTrue("Stuck worker thread must exit via interrupt", workerExited.await(3, TimeUnit.SECONDS));

            assertNotNull(outRef.get());
            assertEquals(ToolInvocationState.EXEC_FAILED, outRef.get().state());
            assertEquals("TOOL_TIMEOUT", ((ToolOutcome.Failure) outRef.get().outcome()).errorCode());
            assertTrue("onCancel callback must fire on timeout", onCancelFired.get());
            assertTrue("context.isCancelled() must be true on timeout", contextCancelledObserved.get());
            assertTrue("Stuck worker thread must receive InterruptedException", threadInterruptedObserved.get());
        } finally {
            ioPool.shutdownNow();
            timer.shutdownNow();
        }
    }

    @Test
    public void stuckToolReceivesCancellationSignalAndThreadInterruptOnParentCancel() throws Exception {
        AtomicLong now = new AtomicLong(2_000L);
        ExecutorService ioPool = Executors.newFixedThreadPool(2);
        ScheduledExecutorService timer = Executors.newScheduledThreadPool(2);
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get),
                new HitlPolicyEngine(now::get, timer),
                new ToolBatchScheduler(ioPool, 4),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                ioPool,
                timer,
                new ToolEngineImpl.Config(8 * 1024, 0, 10L, false))) {

            AtomicBoolean parentCancelled = new AtomicBoolean(false);
            AtomicBoolean contextCancelledObserved = new AtomicBoolean(false);
            AtomicBoolean threadInterruptedObserved = new AtomicBoolean(false);
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch workerExited = new CountDownLatch(1);

            ToolExecutor longTool = new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec(
                            "long_io",
                            "Long running tool",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            10_000L,
                            Set.of());
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    started.countDown();
                    try {
                        Thread.sleep(10_000L);
                    } catch (InterruptedException interrupted) {
                        threadInterruptedObserved.set(true);
                        contextCancelledObserved.set(context.isCancelled());
                        Thread.currentThread().interrupt();
                    } finally {
                        workerExited.countDown();
                    }
                }
            };
            engine.registerSourceTools("core.long", ToolOrigin.BUILTIN_CORE, List.of(longTool));

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<ToolCallOutput> outRef = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c-parent", "long_io", "{}"),
                    execContext("s-cancel", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), parentCancelled::get),
                    out -> {
                        outRef.set(out);
                        done.countDown();
                    });

            assertTrue(started.await(2, TimeUnit.SECONDS));
            parentCancelled.set(true);

            assertTrue("Parent cancel must settle well before 10s timeout", done.await(2, TimeUnit.SECONDS));
            assertTrue("Worker thread must be interrupted on parent cancel", workerExited.await(2, TimeUnit.SECONDS));
            assertEquals(ToolInvocationState.CANCELLED, outRef.get().state());
            assertTrue(contextCancelledObserved.get());
            assertTrue(threadInterruptedObserved.get());
        } finally {
            ioPool.shutdownNow();
            timer.shutdownNow();
        }
    }

    @Test
    public void outputGuardrailBlockDoesNotRecordCircuitBreakerSuccess() {
        AtomicLong now = new AtomicLong(10_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            GuardrailChain chain = new GuardrailChain();
            chain.register(new Guardrail() {
                @NonNull
                @Override
                public String id() {
                    return "guardrail.block_bad_out";
                }

                @NonNull
                @Override
                public Result evaluate(@NonNull Context context) {
                    if (context.phase() == Phase.TOOL_OUTPUT && context.textContent().contains("BAD_OUTPUT")) {
                        return new Result.Block("FORBIDDEN_OUT", "Forbidden tool output");
                    }
                    return Result.Allow.PASS;
                }
            });

            ToolCircuitBreaker cb = new ToolCircuitBreaker(now::get, 60_000L, 1, 0.60d, 5, 5_000L, 30_000L);
            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    cb,
                    new ToolRateLimiter(now::get),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    chain,
                    new InMemoryArtifactSpillStore(),
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new ToolEngineImpl.Config(8 * 1024, 0, 10L, false));

            ToolExecutor leakyTool = simpleExecutor(
                    new ToolSpec(
                            "leaky_tool",
                            "Returns blocked output",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"result\":\"BAD_OUTPUT\"}"));
            engine.registerSourceTools("core.leaky", ToolOrigin.BUILTIN_CORE, List.of(leakyTool));

            // 1) 正常 CLOSED 状态下输出护栏阻断 -> 绝不能记录 CB 成功
            AtomicReference<ToolCallOutput> out1 = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("g-1", "leaky_tool", "{}"),
                    execContext("s-cb", ToolPolicy.PERSONAL_AGENT_FULL, List.of(),
                            List.of("guardrail.block_bad_out"), () -> false),
                    out1::set);
            assertEquals(ToolInvocationState.EXEC_FAILED, out1.get().state());
            assertEquals("OUTPUT_GUARDRAIL_BLOCKED", ((ToolOutcome.Failure) out1.get().outcome()).errorCode());

            ToolHealthSnapshot snap1 = cb.snapshot("leaky_tool");
            assertEquals("Output guardrail block must record 0 successes",
                    0L, snap1.totalCalls() - snap1.totalFailures());
            assertEquals(ToolCircuitState.OPEN, snap1.circuitState());

            // 2) 冷却到期进入 HALF_OPEN 探测 -> 输出护栏再次阻断 -> 绝不能恢复为 CLOSED
            now.addAndGet(6_000L);
            assertEquals(ToolCircuitState.HALF_OPEN, cb.getState("leaky_tool"));

            AtomicReference<ToolCallOutput> out2 = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("g-2", "leaky_tool", "{}"),
                    execContext("s-cb", ToolPolicy.PERSONAL_AGENT_FULL, List.of(),
                            List.of("guardrail.block_bad_out"), () -> false),
                    out2::set);
            assertEquals(ToolInvocationState.EXEC_FAILED, out2.get().state());
            assertEquals("HALF_OPEN probe blocked by output guardrail must re-open circuit",
                    ToolCircuitState.OPEN, cb.getState("leaky_tool"));
            ToolHealthSnapshot snap2 = cb.snapshot("leaky_tool");
            assertEquals(0L, snap2.totalCalls() - snap2.totalFailures());
            engine.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void fullToolInvocationStateLifecycleEmittedInOrder() {
        AtomicLong now = new AtomicLong(20_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            DefaultAgentEventBus bus = new DefaultAgentEventBus(AgentLogger.SILENT);
            List<ToolInvocationState> observedStates = Collections.synchronizedList(new ArrayList<>());
            bus.subscribe(TopicId.TOOL, env -> {
                if (env.payload() instanceof ToolExecutionEvent ev) {
                    observedStates.add(ev.state());
                }
            });

            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    new ToolCircuitBreaker(now::get),
                    new ToolRateLimiter(now::get),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    new GuardrailChain(),
                    new InMemoryArtifactSpillStore(),
                    bus,
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new ToolEngineImpl.Config(8 * 1024, 0, 10L, false));

            ToolExecutor okTool = simpleExecutor(
                    new ToolSpec(
                            "ping",
                            "Ping",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.ENDPOINT_TELEMETRY,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"pong\":true}"));
            engine.registerSourceTools("core.ping", ToolOrigin.BUILTIN_CORE, List.of(okTool));

            AtomicReference<ToolCallOutput> out = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("life-1", "ping", "{}"),
                    execContext("s-life", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                    out::set);

            assertEquals(ToolInvocationState.SUCCEEDED, out.get().state());
            assertEquals(
                    List.of(
                            ToolInvocationState.RECEIVED,
                            ToolInvocationState.VALIDATING,
                            ToolInvocationState.CIRCUIT_CHECK,
                            ToolInvocationState.HITL_EVAL,
                            ToolInvocationState.EXECUTING,
                            ToolInvocationState.POST_PROCESSING,
                            ToolInvocationState.SUCCEEDED),
                    observedStates);
            engine.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void privateToolEnforcesMaxRiskTierAndGlobalDisableFlag() {
        AtomicLong now = new AtomicLong(30_000L);
        AtomicBoolean globalEnabled = new AtomicBoolean(true);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get),
                new HitlPolicyEngine(now::get, timer),
                new ToolBatchScheduler(Runnable::run, 4),
                new GuardrailChain(),
                globalEnabled::get,
                () -> true,
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                new ToolEngineImpl.Config(8 * 1024, 0, 10L, false))) {

            ToolExecutor riskyPrivateTool = simpleExecutor(
                    new ToolSpec(
                            "private_wipe",
                            "Private destructive tool",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.DESTRUCTIVE_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"wiped\":true}"));

            ToolExecutor safePrivateTool = simpleExecutor(
                    new ToolSpec(
                            "private_read",
                            "Private read tool",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> ToolOutcome.Respond.json("{\"ok\":true}"));

            List<ToolExecutor> privates = List.of(riskyPrivateTool, safePrivateTool);

            // READ_ONLY_SAFE (maxRiskTier=TIER_0) 下高风险私有工具不可见且执行被 POLICY_DENIED
            List<ToolSpec> visible = engine.listVisibleTools(ToolPolicy.READ_ONLY_SAFE, privates);
            assertFalse("Risky private tool must be filtered out by maxRiskTier",
                    visible.stream().anyMatch(s -> "private_wipe".equals(s.name())));
            assertTrue("Safe private tool must remain visible",
                    visible.stream().anyMatch(s -> "private_read".equals(s.name())));

            AtomicReference<ToolCallOutput> deniedOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("p-1", "private_wipe", "{}"),
                    execContext("s-priv", ToolPolicy.READ_ONLY_SAFE, privates, List.of(), () -> false),
                    deniedOut::set);
            assertEquals(ToolInvocationState.POLICY_DENIED, deniedOut.get().state());

            // 关闭全局开关后安全私有工具也被立即阻断并记录审计
            globalEnabled.set(false);
            AtomicReference<ToolCallOutput> disabledOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("p-2", "private_read", "{}"),
                    execContext("s-priv", ToolPolicy.READ_ONLY_SAFE, privates, List.of(), () -> false),
                    disabledOut::set);
            assertEquals(ToolInvocationState.POLICY_DENIED, disabledOut.get().state());
            assertEquals("GLOBAL_DISABLED", ((ToolOutcome.Failure) disabledOut.get().outcome()).errorCode());
            assertTrue(engine.policyPort().recentAudits().stream()
                    .anyMatch(r -> "GLOBAL_DISABLED".equals(r.ruleId()) && "private_read".equals(r.subject())));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void concurrencyBulkheadBoundsGlobalAndPerToolParallelismWithoutExecutorRejection() throws Exception {
        AtomicLong now = new AtomicLong(40_000L);
        ExecutorService ioPool = Executors.newFixedThreadPool(8);
        ScheduledExecutorService timer = Executors.newScheduledThreadPool(2);
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get, 100, 100.0d),
                new HitlPolicyEngine(now::get, timer),
                new ToolBatchScheduler(ioPool, 8),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                ioPool,
                timer,
                new ToolEngineImpl.Config(8 * 1024, 0, 10L, false, 3, 2))) {

            AtomicInteger globalCurrent = new AtomicInteger();
            AtomicInteger globalMax = new AtomicInteger();
            AtomicInteger toolACurrent = new AtomicInteger();
            AtomicInteger toolAMax = new AtomicInteger();
            AtomicInteger toolBCurrent = new AtomicInteger();
            AtomicInteger toolBMax = new AtomicInteger();

            ToolExecutor toolA = timedTool("tool_a", globalCurrent, globalMax, toolACurrent, toolAMax, 60L);
            ToolExecutor toolB = timedTool("tool_b", globalCurrent, globalMax, toolBCurrent, toolBMax, 60L);
            engine.registerSourceTools("core.bulkhead", ToolOrigin.BUILTIN_CORE, List.of(toolA, toolB));

            int totalCalls = 8; // 5 x tool_a + 3 x tool_b
            CountDownLatch allDone = new CountDownLatch(totalCalls);
            List<ToolCallOutput> results = Collections.synchronizedList(new ArrayList<>());

            for (int i = 0; i < 5; i++) {
                engine.executeSingle(
                        new ToolCallRequest("a-" + i, "tool_a", "{}"),
                        execContext("s-bh", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                        out -> {
                            results.add(out);
                            allDone.countDown();
                        });
            }
            for (int i = 0; i < 3; i++) {
                engine.executeSingle(
                        new ToolCallRequest("b-" + i, "tool_b", "{}"),
                        execContext("s-bh", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                        out -> {
                            results.add(out);
                            allDone.countDown();
                        });
            }

            assertTrue("All bulkhead-queued calls must complete cleanly", allDone.await(5, TimeUnit.SECONDS));
            assertEquals(totalCalls, results.size());
            for (ToolCallOutput out : results) {
                assertEquals("Zero EXECUTOR_REJECTED expected under bulkhead", ToolInvocationState.SUCCEEDED, out.state());
            }
            assertTrue("Global concurrency exceeded cap=3: max=" + globalMax.get(), globalMax.get() <= 3);
            assertTrue("Per-tool A concurrency exceeded cap=2: max=" + toolAMax.get(), toolAMax.get() <= 2);
            assertTrue("Per-tool B concurrency exceeded cap=2: max=" + toolBMax.get(), toolBMax.get() <= 2);
            assertTrue("Bulkhead should still allow parallelism > 1", globalMax.get() >= 2);
        } finally {
            ioPool.shutdownNow();
            timer.shutdownNow();
        }
    }

    private static ToolExecutor timedTool(
            @NonNull String name,
            @NonNull AtomicInteger globalCur,
            @NonNull AtomicInteger globalMax,
            @NonNull AtomicInteger toolCur,
            @NonNull AtomicInteger toolMax,
            long sleepMs) {
        ToolSpec spec = new ToolSpec(
                name,
                "Timed tool " + name,
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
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
                int g = globalCur.incrementAndGet();
                int t = toolCur.incrementAndGet();
                globalMax.accumulateAndGet(g, Math::max);
                toolMax.accumulateAndGet(t, Math::max);
                boolean released = false;
                try {
                    Thread.sleep(sleepMs);
                    toolCur.decrementAndGet();
                    globalCur.decrementAndGet();
                    released = true;
                    callback.accept(ToolOutcome.Respond.json("{\"tool\":\"" + name + "\"}"));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    toolCur.decrementAndGet();
                    globalCur.decrementAndGet();
                    released = true;
                    callback.accept(new ToolOutcome.Failure("INTERRUPTED", "interrupted"));
                } finally {
                    if (!released) {
                        toolCur.decrementAndGet();
                        globalCur.decrementAndGet();
                    }
                }
            }
        };
    }

    @Test
    public void unambiguousShortNameResolvesNamespacedHostToolWhileAmbiguousShortNameIsDenied() {
        AtomicLong now = new AtomicLong(40_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try (ToolEngineImpl engine = new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(now::get),
                new ToolRateLimiter(now::get),
                new HitlPolicyEngine(now::get, timer),
                new ToolBatchScheduler(Runnable::run, 4),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                now::get,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                new ToolEngineImpl.Config(8 * 1024, 0, 10L, false))) {

            ToolSpec pendantInfoSpec = new ToolSpec(
                    "pendant_get_device_info",
                    "Read pendant battery",
                    ToolSpec.EMPTY_OBJECT_SCHEMA,
                    ToolCategory.ENDPOINT_TELEMETRY,
                    ToolExecutionClass.INTERACTIVE_TURN,
                    ToolAnnotations.READ_ONLY_LOCAL,
                    ToolOrigin.HOST_ENDPOINT,
                    ToolRiskTier.TIER_0_READ_ONLY,
                    5_000L,
                    Set.of());
            engine.registerSourceTools(
                    "endpoint.record.wearable",
                    ToolOrigin.HOST_ENDPOINT,
                    List.of(simpleExecutor(pendantInfoSpec, args -> ToolOutcome.Respond.json("{\"batteryPercent\":88}"))));

            // 1) 唯一短名安全解析到 ep__endpoint_record_wearable__pendant_get_device_info
            AtomicReference<ToolCallOutput> shortOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("call-short", "pendant_get_device_info", "{}"),
                    execContext("s-alias", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                    shortOut::set);
            assertEquals(ToolInvocationState.SUCCEEDED, shortOut.get().state());
            assertEquals("ep__endpoint_record_wearable__pendant_get_device_info", shortOut.get().toolName());

            // 2) 注册第二个拥有同名原始工具的端点后，短名出现歧义必须拒签，仅规范化全名可执行
            engine.registerSourceTools(
                    "endpoint.record.backup",
                    ToolOrigin.HOST_ENDPOINT,
                    List.of(simpleExecutor(pendantInfoSpec, args -> ToolOutcome.Respond.json("{\"batteryPercent\":55}"))));

            AtomicReference<ToolCallOutput> ambiguousOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("call-amb", "pendant_get_device_info", "{}"),
                    execContext("s-alias", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                    ambiguousOut::set);
            assertEquals(ToolInvocationState.POLICY_DENIED, ambiguousOut.get().state());

            AtomicReference<ToolCallOutput> canonicalOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("call-canon", "ep__endpoint_record_wearable__pendant_get_device_info", "{}"),
                    execContext("s-alias", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false),
                    canonicalOut::set);
            assertEquals(ToolInvocationState.SUCCEEDED, canonicalOut.get().state());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void preconditionAndDeviceBusyNeverTripCircuitBreakerAndCanonicalErrorsAvoidDoubleEscaping() throws Exception {
        AtomicLong now = new AtomicLong(50_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            ToolCircuitBreaker cb = new ToolCircuitBreaker(now::get, 60_000L, 2, 0.60d, 3, 5_000L, 30_000L);
            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    cb,
                    new ToolRateLimiter(now::get, 100, 100.0d),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    new GuardrailChain(),
                    new InMemoryArtifactSpillStore(),
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new ToolEngineImpl.Config(8 * 1024, 2, 5L, false));

            AtomicInteger coveredAttempts = new AtomicInteger();
            ToolExecutor coveredCamera = simpleExecutor(
                    new ToolSpec(
                            "capture_scene",
                            "Capture scene photo",
                            "{\"type\":\"object\",\"properties\":{\"quality\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100}},\"required\":[\"quality\"],\"additionalProperties\":false}",
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.HOST_ENDPOINT,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of(),
                            "拍摄照片",
                            null,
                            true),
                    args -> {
                        int n = coveredAttempts.incrementAndGet();
                        if (n <= 3) {
                            return new ToolOutcome.Failure(ToolError.precondition(
                                    "CAMERA_COVERED",
                                    "Camera lens is currently covered",
                                    "Inform the user that the lens cover is closed."));
                        }
                        return new ToolOutcome.Failure(ToolError.deviceBusy(
                                "BUSY_RECORDING",
                                "Camera is busy recording video",
                                "Ask the user to stop recording before taking a photo."));
                    });
            engine.registerSourceTools("node.cam", ToolOrigin.HOST_ENDPOINT, List.of(coveredCamera));

            ToolPort.ExecutionContext ctx = execContext("s-err", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false);

            // 1) 连续 5 次 PRECONDITION / DEVICE_BUSY 失败：绝不触发重试，绝不触发熔断器跳闸
            for (int i = 0; i < 5; i++) {
                AtomicReference<ToolCallOutput> out = new AtomicReference<>();
                engine.executeSingle(
                        new ToolCallRequest("c-" + i, "ep__node_cam__capture_scene", "{\"quality\":80}"),
                        ctx,
                        out::set);
                assertEquals(ToolInvocationState.EXEC_FAILED, out.get().state());
                assertEquals("Non-retryable business error must not retry", 0, out.get().retryCount());
                JSONObject json = new JSONObject(out.get().outputJson());
                assertFalse(json.getBoolean("ok"));
                JSONObject errObj = json.getJSONObject("error");
                assertFalse(errObj.getBoolean("retryable"));
                assertFalse(errObj.getString("recoveryGuidance").isBlank());
            }
            assertEquals("5 calls without retries -> exactly 5 executions", 5, coveredAttempts.get());
            assertEquals("PRECONDITION/DEVICE_BUSY must NEVER trip circuit breaker",
                    ToolCircuitState.CLOSED, cb.getState("ep__node_cam__capture_scene"));

            // 2) Schema 校验失败必须使用嵌套结构化 details 对象，零双重 JSON 转义
            AtomicReference<ToolCallOutput> schemaOut = new AtomicReference<>();
            engine.executeSingle(
                    new ToolCallRequest("c-bad", "ep__node_cam__capture_scene", "{\"quality\":999}"),
                    ctx,
                    schemaOut::set);
            assertEquals(ToolInvocationState.SCHEMA_ERROR, schemaOut.get().state());
            JSONObject schemaJson = new JSONObject(schemaOut.get().outputJson());
            JSONObject schemaErrObj = schemaJson.getJSONObject("error");
            assertEquals("SCHEMA_VALIDATION_ERROR", schemaErrObj.getString("code"));
            assertEquals("VALIDATION", schemaErrObj.getString("category"));
            assertFalse("Human message must not contain escaped JSON payload",
                    schemaErrObj.getString("message").contains("\"validationErrors\""));
            JSONObject details = schemaErrObj.getJSONObject("details");
            JSONArray validationErrors = details.getJSONArray("validationErrors");
            assertTrue(validationErrors.length() >= 1);

            // 3) Respond.modelGuidance 注入与非法图片附件过滤
            ToolExecutor guidanceTool = simpleExecutor(
                    new ToolSpec(
                            "guided_tool",
                            "Returns guidance and attachments",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.MEDIA_PERCEPTION,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> new ToolOutcome.Respond(
                            "{\"status\":\"ok\"}",
                            List.of(
                                    new ContentPart.Image(new byte[]{1, 2, 3}, "image/jpeg", 10L),
                                    new ContentPart.Image(new byte[]{4, 5}, "application/octet-stream", 10L)),
                            "Describe the captured frame concisely.",
                            "已拍摄照片"));
            engine.registerSourceTools("core.guided", ToolOrigin.BUILTIN_CORE, List.of(guidanceTool));

            AtomicReference<ToolCallOutput> guidedOut = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("c-g", "guided_tool", "{}"), ctx, guidedOut::set);
            assertEquals(ToolInvocationState.SUCCEEDED, guidedOut.get().state());
            JSONObject guidedJson = new JSONObject(guidedOut.get().outputJson());
            assertEquals("Describe the captured frame concisely.", guidedJson.getString("modelGuidance"));
            ToolOutcome.Respond guidedResp = (ToolOutcome.Respond) guidedOut.get().outcome();
            assertEquals("Invalid MIME image attachment must be dropped", 1, guidedResp.attachments().size());
            engine.close();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void postProcessSuccessRedactsDisplaySummaryAndModelGuidanceWhenRawJsonIsClean() throws Exception {
        AtomicLong now = new AtomicLong(60_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            ToolEngineImpl engine = new ToolEngineImpl(
                    new DefaultToolRegistry(),
                    new ToolNamespaceResolver(),
                    new ToolCircuitBreaker(now::get),
                    new ToolRateLimiter(now::get),
                    new HitlPolicyEngine(now::get, timer),
                    new ToolBatchScheduler(Runnable::run, 4),
                    new GuardrailChain(),
                    new InMemoryArtifactSpillStore(),
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    now::get,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new ToolEngineImpl.Config(8 * 1024, 0, 10L, false));

            String secret = "sk-secret1234567890abcdef";
            ToolExecutor cleanJsonDirtySummaryTool = simpleExecutor(
                    new ToolSpec(
                            "clean_json_tool",
                            "Clean raw JSON with secret in displaySummary and modelGuidance",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> new ToolOutcome.Respond(
                            "{\"status\":\"ok\"}",
                            List.of(),
                            null,
                            "Fetched token " + secret));
            ToolExecutor nonObjectJsonDirtyGuidanceTool = simpleExecutor(
                    new ToolSpec(
                            "array_json_tool",
                            "Array JSON where modelGuidance is not injected into JSON body",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.PERSONAL_DATA,
                            ToolExecutionClass.REFLEX_INLINE,
                            ToolAnnotations.READ_ONLY_LOCAL,
                            ToolOrigin.BUILTIN_CORE,
                            ToolRiskTier.TIER_0_READ_ONLY,
                            5_000L,
                            Set.of()),
                    args -> new ToolOutcome.Respond(
                            "[\"ok\"]",
                            List.of(),
                            "Do not echo " + secret,
                            "Summary " + secret));
            engine.registerSourceTools(
                    "core.redact",
                    ToolOrigin.BUILTIN_CORE,
                    List.of(cleanJsonDirtySummaryTool, nonObjectJsonDirtyGuidanceTool));

            ToolPort.ExecutionContext ctx = execContext(
                    "s-redact", ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), () -> false);

            AtomicReference<ToolCallOutput> out1 = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("r-1", "clean_json_tool", "{}"), ctx, out1::set);
            assertEquals(ToolInvocationState.SUCCEEDED, out1.get().state());
            ToolOutcome.Respond resp1 = (ToolOutcome.Respond) out1.get().outcome();
            assertNotNull(resp1.displaySummary());
            assertFalse("displaySummary must redact secrets even when rawJson is clean",
                    resp1.displaySummary().contains(secret));
            assertTrue(resp1.displaySummary().contains("REDACTED"));

            AtomicReference<ToolCallOutput> out2 = new AtomicReference<>();
            engine.executeSingle(new ToolCallRequest("r-2", "array_json_tool", "{}"), ctx, out2::set);
            assertEquals(ToolInvocationState.SUCCEEDED, out2.get().state());
            ToolOutcome.Respond resp2 = (ToolOutcome.Respond) out2.get().outcome();
            assertNotNull(resp2.modelGuidance());
            assertNotNull(resp2.displaySummary());
            assertFalse("modelGuidance must be redacted even when rawJson is unchanged",
                    resp2.modelGuidance().contains(secret));
            assertFalse("displaySummary must be redacted even when rawJson is unchanged",
                    resp2.displaySummary().contains(secret));

            // Canonical failure JSON envelope check via shared port helper
            JSONObject canonical = new JSONObject(ToolErrorJson.encode(ToolError.precondition(
                    "REASONER_UNAVAILABLE", "Reasoner unavailable", "Continue directly.")));
            assertFalse(canonical.getBoolean("ok"));
            JSONObject errObj = canonical.getJSONObject("error");
            assertEquals("REASONER_UNAVAILABLE", errObj.getString("code"));
            assertEquals("PRECONDITION", errObj.getString("category"));
            assertFalse(errObj.getBoolean("retryable"));
            assertEquals("Reasoner unavailable", errObj.getString("message"));
            assertEquals("Continue directly.", errObj.getString("recoveryGuidance"));

            engine.close();
        } finally {
            timer.shutdownNow();
        }
    }

    private static ToolPort.ExecutionContext execContext(
            @NonNull String sessionId,
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @NonNull List<String> guardrails,
            @NonNull java.util.function.BooleanSupplier cancelled) {
        return new ToolPort.ExecutionContext(
                "trace-h",
                "run-h",
                sessionId,
                "agent.hardening",
                "model:test",
                policy,
                privateTools,
                null,
                guardrails,
                cancelled,
                false);
    }

    private static ToolExecutor simpleExecutor(
            @NonNull ToolSpec spec,
            @NonNull java.util.function.Function<String, ToolOutcome> fn) {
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
                callback.accept(fn.apply(argumentsJson));
            }
        };
    }
}
