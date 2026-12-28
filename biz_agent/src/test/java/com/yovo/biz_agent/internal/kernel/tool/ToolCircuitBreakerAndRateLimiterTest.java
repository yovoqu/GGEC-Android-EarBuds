package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.tool.ToolCircuitState;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 验证每工具熔断器 FSM（{@code CLOSED -> OPEN -> HALF_OPEN -> CLOSED / OPEN} 指数翻倍冷却 + 60s 滑动窗口失败率）
 * 与非阻塞令牌桶限流器。
 */
public final class ToolCircuitBreakerAndRateLimiterTest {

    @Test
    public void circuitBreakerTransitionsWithExponentialBackoffAndRecovery() {
        AtomicLong now = new AtomicLong(1_000_000L);
        ToolCircuitBreaker breaker = new ToolCircuitBreaker(now::get);
        String tool = "mcp__weather__forecast";

        assertEquals(ToolCircuitState.CLOSED, breaker.getState(tool));
        assertTrue(breaker.tryAcquire(tool));

        // 连续失败 3 次 -> 立即跳闸 OPEN，初始冷却 30s
        breaker.recordFailure(tool);
        breaker.recordFailure(tool);
        assertEquals(ToolCircuitState.CLOSED, breaker.getState(tool));
        breaker.recordFailure(tool);

        assertEquals(ToolCircuitState.OPEN, breaker.getState(tool));
        assertFalse("OPEN state must reject calls", breaker.tryAcquire(tool));
        assertEquals(30_000L, breaker.remainingCooldownMs(tool));

        // 29.9s 仍处于 OPEN
        now.addAndGet(29_900L);
        assertEquals(ToolCircuitState.OPEN, breaker.getState(tool));
        assertFalse(breaker.tryAcquire(tool));

        // 到达 30s -> HALF_OPEN，仅放行 1 个探测请求
        now.addAndGet(100L);
        assertEquals(ToolCircuitState.HALF_OPEN, breaker.getState(tool));
        assertTrue("First HALF_OPEN probe must be allowed", breaker.tryAcquire(tool));
        assertFalse("Second concurrent HALF_OPEN call must be blocked", breaker.tryAcquire(tool));

        // 探测失败 -> 回到 OPEN 且冷却翻倍至 60s -> 120s -> 240s -> 300s (上限 5min)
        breaker.recordFailure(tool);
        assertEquals(ToolCircuitState.OPEN, breaker.getState(tool));
        assertEquals(60_000L, breaker.remainingCooldownMs(tool));

        now.addAndGet(60_000L);
        assertTrue(breaker.tryAcquire(tool));
        breaker.recordFailure(tool);
        assertEquals(120_000L, breaker.remainingCooldownMs(tool));

        now.addAndGet(120_000L);
        assertTrue(breaker.tryAcquire(tool));
        breaker.recordFailure(tool);
        assertEquals(240_000L, breaker.remainingCooldownMs(tool));

        now.addAndGet(240_000L);
        assertTrue(breaker.tryAcquire(tool));
        breaker.recordFailure(tool);
        assertEquals("Cooldown must be capped at 5 minutes (300_000ms)",
                300_000L, breaker.remainingCooldownMs(tool));

        // 冷却到期后探测成功 -> 恢复 CLOSED 并重置退避阶梯
        now.addAndGet(300_000L);
        assertEquals(ToolCircuitState.HALF_OPEN, breaker.getState(tool));
        assertTrue(breaker.tryAcquire(tool));
        breaker.recordSuccess(tool);
        assertEquals(ToolCircuitState.CLOSED, breaker.getState(tool));

        ToolHealthSnapshot snap = breaker.snapshot(tool);
        assertEquals(ToolCircuitState.CLOSED, snap.circuitState());
        assertEquals(0, snap.consecutiveFailures());
        assertEquals(8L, snap.totalCalls());
        assertEquals(7L, snap.totalFailures());

        // 再次连续失败 3 次时冷却重置回 30s
        breaker.recordFailure(tool);
        breaker.recordFailure(tool);
        breaker.recordFailure(tool);
        assertEquals(30_000L, breaker.remainingCooldownMs(tool));
    }

    @Test
    public void circuitBreakerTripsOnSlidingWindowFailureRateAndEvictsOldSamples() {
        AtomicLong now = new AtomicLong(500_000L);
        ToolCircuitBreaker breaker = new ToolCircuitBreaker(now::get);
        String tool = "search_web";

        // 非连续失败：F, S, F, S, F -> 60s 内 3/5 = 60% 触发跳闸
        breaker.recordFailure(tool);
        now.addAndGet(5_000L);
        breaker.recordSuccess(tool);
        now.addAndGet(5_000L);
        breaker.recordFailure(tool);
        now.addAndGet(5_000L);
        breaker.recordSuccess(tool);
        now.addAndGet(5_000L);
        assertEquals(ToolCircuitState.CLOSED, breaker.getState(tool));
        breaker.recordFailure(tool);
        assertEquals(ToolCircuitState.OPEN, breaker.getState(tool));

        // 另一工具：历史失败超过 60s 滑窗后自动过期，不触发失败率跳闸
        String tool2 = "fetch_doc";
        breaker.recordFailure(tool2);
        breaker.recordFailure(tool2);
        now.addAndGet(65_000L);
        breaker.recordSuccess(tool2);
        breaker.recordSuccess(tool2);
        breaker.recordFailure(tool2);
        assertEquals(ToolCircuitState.CLOSED, breaker.getState(tool2));
    }

    @Test
    public void rateLimiterEnforcesPerToolTokenBucketWithoutBlocking() {
        AtomicLong now = new AtomicLong(10_000L);
        ToolRateLimiter limiter = new ToolRateLimiter(now::get, 3, 2.0d);

        assertTrue(limiter.tryAcquire("tool_a"));
        assertTrue(limiter.tryAcquire("tool_a"));
        assertTrue(limiter.tryAcquire("tool_a"));
        assertFalse("4th immediate call exceeds capacity 3", limiter.tryAcquire("tool_a"));
        assertEquals(500L, limiter.retryAfterMs("tool_a"));

        // tool_b 拥有独立令牌桶，不受 tool_a 耗尽影响
        assertTrue(limiter.tryAcquire("tool_b"));

        // 推进 500ms -> 按 2 tokens/sec 补充 1 枚令牌
        now.addAndGet(500L);
        assertTrue(limiter.tryAcquire("tool_a"));
        assertFalse(limiter.tryAcquire("tool_a"));

        // 长时间空闲后令牌不超过桶上限 3
        now.addAndGet(10_000L);
        assertEquals(3.0d, limiter.availableTokens("tool_a"), 1e-6d);
    }
}
