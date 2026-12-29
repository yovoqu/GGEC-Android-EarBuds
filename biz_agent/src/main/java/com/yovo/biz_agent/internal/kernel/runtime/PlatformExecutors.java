package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentFaultPort;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 平台物理隔离线程池集合（彻底消除单 pool 饥饿死锁）：
 * <ul>
 *   <li>{@code actorExecutor}：单线程串行 Actor（仅状态推进，严禁阻塞 I/O）；</li>
 *   <li>{@code netIoExecutor}：有界弹性网络 I/O 池（4–12 线程）；</li>
 *   <li>{@code mcpSseExecutor}：MCP 长连 GET SSE 专用池（{@code readTimeout=0}，绝不挤占普通 HTTP 池）；</li>
 *   <li>{@code toolExecutor}：工具治理与执行池（4–8 线程）；</li>
 *   <li>{@code orchestrationExecutor}：RunCoordinator / Sub-Agent / Superstep 工作流编排池（4–8 线程）；</li>
 *   <li>{@code backgroundExecutor}：低优先级后台任务与快照落盘池（2 线程）；</li>
 *   <li>{@code timerExecutor}：轻量定时派发池（2 线程，只投递不执行业务逻辑）。</li>
 * </ul>
 */
public final class PlatformExecutors implements AutoCloseable {

    private final Executor actorExecutor;
    private final Executor netIoExecutor;
    private final Executor mcpSseExecutor;
    private final Executor toolExecutor;
    private final Executor orchestrationExecutor;
    private final Executor backgroundExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final boolean ownsPools;

    private PlatformExecutors(
            @NonNull Executor actorExecutor,
            @NonNull Executor netIoExecutor,
            @NonNull Executor mcpSseExecutor,
            @NonNull Executor toolExecutor,
            @NonNull Executor orchestrationExecutor,
            @NonNull Executor backgroundExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            boolean ownsPools) {
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.netIoExecutor = Objects.requireNonNull(netIoExecutor, "netIoExecutor");
        this.mcpSseExecutor = Objects.requireNonNull(mcpSseExecutor, "mcpSseExecutor");
        this.toolExecutor = Objects.requireNonNull(toolExecutor, "toolExecutor");
        this.orchestrationExecutor = Objects.requireNonNull(orchestrationExecutor, "orchestrationExecutor");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.ownsPools = ownsPools;
    }

    /** 创建生产级 7 池物理隔离执行器集合。 */
    @NonNull
    public static PlatformExecutors createDefault() {
        return createDefault(AgentFaultPort.NO_OP);
    }

    /** 创建接入 {@link AgentFaultPort} 异常上报的 7 池物理隔离执行器集合。 */
    @NonNull
    public static PlatformExecutors createDefault(@NonNull AgentFaultPort faultPort) {
        Objects.requireNonNull(faultPort, "faultPort");
        ExecutorService actor = new SafePool(faultPort, "yo-agent-actor", 1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), daemonFactory("yo-agent-actor", Thread.NORM_PRIORITY, faultPort),
                new ThreadPoolExecutor.AbortPolicy());
        ExecutorService net = boundedElasticPool(4, 12, 60L, "yo-agent-net", Thread.NORM_PRIORITY, faultPort);
        ExecutorService mcpSse = new SafePool(faultPort, "yo-agent-mcp-sse", 0, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS,
                new SynchronousQueue<>(), daemonFactory("yo-agent-mcp-sse", Thread.NORM_PRIORITY, faultPort),
                new ThreadPoolExecutor.AbortPolicy());
        ExecutorService tool = boundedPool(4, 8, 60L, 128, "yo-agent-tool", Thread.NORM_PRIORITY, faultPort);
        ExecutorService orch = boundedPool(4, 8, 60L, 128, "yo-agent-orch", Thread.NORM_PRIORITY, faultPort);
        ExecutorService bg = boundedPool(2, 2, 60L, 256, "yo-agent-bg", Thread.MIN_PRIORITY + 1, faultPort);
        ScheduledExecutorService timer = new SafeScheduledPool(
                faultPort, "yo-agent-timer", 2, daemonFactory("yo-agent-timer", Thread.NORM_PRIORITY, faultPort));
        return new PlatformExecutors(actor, net, mcpSse, tool, orch, bg, timer, true);
    }

    /** 适配已有执行器集合（供纯 JVM 单测注入确定性/直接执行器）。 */
    @NonNull
    public static PlatformExecutors wrapShared(
            @NonNull Executor actorExecutor,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        return new PlatformExecutors(
                actorExecutor, ioExecutor, ioExecutor, ioExecutor, ioExecutor, ioExecutor, timerExecutor, false);
    }

    /** 适配独立编排工作线程的执行器集合（用于单测验证 HITL 审批挂起与恢复而不阻塞 Actor 线程）。 */
    @NonNull
    public static PlatformExecutors wrapWithOrchestration(
            @NonNull Executor actorExecutor,
            @NonNull Executor ioExecutor,
            @NonNull Executor orchestrationExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        return new PlatformExecutors(
                actorExecutor, ioExecutor, ioExecutor, ioExecutor, orchestrationExecutor, ioExecutor, timerExecutor, false);
    }

    @NonNull
    public Executor actorExecutor() {
        return actorExecutor;
    }

    @NonNull
    public Executor netIoExecutor() {
        return netIoExecutor;
    }

    @NonNull
    public Executor mcpSseExecutor() {
        return mcpSseExecutor;
    }

    @NonNull
    public Executor toolExecutor() {
        return toolExecutor;
    }

    @NonNull
    public Executor orchestrationExecutor() {
        return orchestrationExecutor;
    }

    @NonNull
    public Executor backgroundExecutor() {
        return backgroundExecutor;
    }

    @NonNull
    public ScheduledExecutorService timerExecutor() {
        return timerExecutor;
    }

    /** 有序关闭所有自持线程池。 */
    public void shutdownAll() {
        if (!ownsPools) {
            return;
        }
        shutdownNowIfService(timerExecutor);
        shutdownNowIfService(backgroundExecutor);
        shutdownNowIfService(orchestrationExecutor);
        shutdownNowIfService(toolExecutor);
        shutdownNowIfService(mcpSseExecutor);
        shutdownNowIfService(netIoExecutor);
        shutdownNowIfService(actorExecutor);
    }

    @Override
    public void close() {
        shutdownAll();
    }

    private static void shutdownNowIfService(@NonNull Executor executor) {
        if (executor instanceof ExecutorService es && !es.isShutdown()) {
            es.shutdownNow();
        }
    }

    private static ThreadFactory daemonFactory(
            @NonNull String prefix,
            int priority,
            @NonNull AgentFaultPort faultPort) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, priority)));
            t.setUncaughtExceptionHandler((thread, ex) -> {
                if (ex != null) {
                    faultPort.report(
                            AgentFaultPort.Severity.ERROR,
                            AgentFaultPort.Domain.AGENT,
                            "WORKER_UNCAUGHT",
                            thread.getName() != null ? thread.getName() : prefix,
                            ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                            false,
                            null,
                            null,
                            ex);
                }
            });
            return t;
        };
    }

    private static ExecutorService boundedElasticPool(
            int core,
            int max,
            long keepAliveSec,
            @NonNull String prefix,
            int priority,
            @NonNull AgentFaultPort faultPort) {
        SafePool pool = new SafePool(
                faultPort,
                prefix,
                core,
                max,
                keepAliveSec,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                daemonFactory(prefix, priority, faultPort),
                new ThreadPoolExecutor.CallerRunsPolicy());
        pool.allowCoreThreadTimeOut(false);
        return pool;
    }

    private static ExecutorService boundedPool(
            int core,
            int max,
            long keepAliveSec,
            int queueCapacity,
            @NonNull String prefix,
            int priority,
            @NonNull AgentFaultPort faultPort) {
        return new SafePool(
                faultPort,
                prefix,
                core,
                max,
                keepAliveSec,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(queueCapacity),
                daemonFactory(prefix, priority, faultPort),
                new ThreadPoolExecutor.AbortPolicy());
    }

    private static void reportFutureFailure(
            @NonNull AgentFaultPort faultPort,
            @NonNull String poolName,
            Runnable runnable,
            Throwable thrown) {
        if (thrown != null) {
            return;
        }
        if (runnable instanceof Future<?> future && future.isDone()) {
            try {
                future.get();
            } catch (CancellationException ignored) {
                return;
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                faultPort.report(
                        AgentFaultPort.Severity.ERROR,
                        AgentFaultPort.Domain.AGENT,
                        "WORKER_FUTURE_FAILURE",
                        poolName,
                        cause.getClass().getSimpleName() + ": " + cause.getMessage(),
                        false,
                        null,
                        null,
                        cause);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class SafePool extends ThreadPoolExecutor {
        private final AgentFaultPort faultPort;
        private final String poolName;

        SafePool(AgentFaultPort faultPort, String poolName, int core, int max, long keepAlive,
                 TimeUnit unit, BlockingQueue<Runnable> queue, ThreadFactory factory,
                 RejectedExecutionHandler handler) {
            super(core, max, keepAlive, unit, queue, factory, handler);
            this.faultPort = faultPort;
            this.poolName = poolName;
        }

        @Override
        protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            reportFutureFailure(faultPort, poolName, r, t);
        }
    }

    private static final class SafeScheduledPool extends ScheduledThreadPoolExecutor {
        private final AgentFaultPort faultPort;
        private final String poolName;

        SafeScheduledPool(AgentFaultPort faultPort, String poolName, int core, ThreadFactory factory) {
            super(core, factory);
            this.faultPort = faultPort;
            this.poolName = poolName;
        }

        @Override
        protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            reportFutureFailure(faultPort, poolName, r, t);
        }
    }
}
