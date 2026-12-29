package com.yovo.biz_agent.internal.kernel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentLogger;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 验证 {@link SessionLaneQueue} 单写者串行及 INTERRUPT / STEER / FOLLOWUP 策略。 */
public final class SessionLaneQueueTest {

    @Test
    public void followupExecutesStrictlyInFifoOrderAndRetiresEmptyLane() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            SessionLaneQueue queue = new SessionLaneQueue(pool, AgentLogger.SILENT);
            List<Integer> order = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch allDone = new CountDownLatch(5);
            for (int i = 0; i < 5; i++) {
                final int idx = i;
                queue.enqueue("sess-1", SessionLaneQueue.LanePolicy.FOLLOWUP, new SessionLaneQueue.LaneTask() {
                    @Override
                    public void run() {
                        order.add(idx);
                        allDone.countDown();
                    }

                    @Override
                    public void cancel(@NonNull String reason) {
                        allDone.countDown();
                    }
                }, null);
            }
            assertTrue(allDone.await(3, TimeUnit.SECONDS));
            assertEquals(List.of(0, 1, 2, 3, 4), order);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (System.nanoTime() < deadline && queue.activeLaneCount() > 0) {
                Thread.sleep(10L);
            }
            assertEquals(0, queue.activeLaneCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void interruptCancelsActiveAndDropsPendingTasks() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SessionLaneQueue queue = new SessionLaneQueue(pool, AgentLogger.SILENT);
            CountDownLatch firstStarted = new CountDownLatch(1);
            AtomicBoolean firstCancelled = new AtomicBoolean(false);
            AtomicBoolean secondCancelled = new AtomicBoolean(false);
            CountDownLatch thirdDone = new CountDownLatch(1);

            queue.enqueue("sess-2", SessionLaneQueue.LanePolicy.FOLLOWUP, new SessionLaneQueue.LaneTask() {
                @Override
                public void run() {
                    firstStarted.countDown();
                    try {
                        Thread.sleep(2_000L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }

                @Override
                public void cancel(@NonNull String reason) {
                    firstCancelled.set(true);
                }
            }, null);

            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

            queue.enqueue("sess-2", SessionLaneQueue.LanePolicy.FOLLOWUP, new SessionLaneQueue.LaneTask() {
                @Override
                public void run() {
                }

                @Override
                public void cancel(@NonNull String reason) {
                    secondCancelled.set(true);
                }
            }, null);

            queue.enqueue("sess-2", SessionLaneQueue.LanePolicy.INTERRUPT, new SessionLaneQueue.LaneTask() {
                @Override
                public void run() {
                    thirdDone.countDown();
                }

                @Override
                public void cancel(@NonNull String reason) {
                }
            }, null);

            assertTrue(firstCancelled.get());
            assertTrue(secondCancelled.get());
            assertTrue(thirdDone.await(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void steerInjectsInstructionIntoActiveTaskWithoutEnqueueing() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SessionLaneQueue queue = new SessionLaneQueue(pool, AgentLogger.SILENT);
            CountDownLatch activeReady = new CountDownLatch(1);
            CountDownLatch releaseActive = new CountDownLatch(1);
            AtomicReference<String> receivedSteer = new AtomicReference<>();

            queue.enqueue("sess-3", SessionLaneQueue.LanePolicy.FOLLOWUP, new SessionLaneQueue.LaneTask() {
                @Override
                public void run() {
                    activeReady.countDown();
                    try {
                        releaseActive.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }

                @Override
                public void cancel(@NonNull String reason) {
                }

                @Override
                public boolean steer(@NonNull String steeringInstruction) {
                    receivedSteer.set(steeringInstruction);
                    return true;
                }
            }, null);

            assertTrue(activeReady.await(2, TimeUnit.SECONDS));
            boolean enqueued = queue.enqueue("sess-3", SessionLaneQueue.LanePolicy.STEER,
                    new SessionLaneQueue.LaneTask() {
                        @Override
                        public void run() {
                        }

                        @Override
                        public void cancel(@NonNull String reason) {
                        }
                    }, "keep reply brief");

            assertFalse("Steer consumed by active task must not enqueue a new task", enqueued);
            assertEquals("keep reply brief", receivedSteer.get());
            releaseActive.countDown();
        } finally {
            pool.shutdownNow();
        }
    }
}
