package com.yovo.lib_device_skill;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public final class DeviceSkillContractTest {

    @Test
    public void contentHashIsDeterministicAndSensitiveToEveryField() {
        DeviceSkillDescriptor base = baseDescriptor(
                "skill-a",
                "earbuds",
                "Demo",
                "M1",
                "Summary",
                List.of("h1", "h2"),
                List.of("g1"),
                List.of(DeviceSkillOperation.get("op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA)));

        DeviceSkillDescriptor identical = baseDescriptor(
                "skill-a",
                "earbuds",
                "Demo",
                "M1",
                "Summary",
                List.of("h1", "h2"),
                List.of("g1"),
                List.of(DeviceSkillOperation.get("op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA)));

        String hash = base.contentHash();
        assertEquals(64, hash.length());
        assertEquals(hash, identical.contentHash());
        assertEquals(hash, base.contentHash());

        assertNotEquals(hash, baseDescriptor(
                "skill-b", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), base.operations()).contentHash());
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "wearable", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), base.operations()).contentHash());
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo2", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), base.operations()).contentHash());
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M2", "Summary",
                List.of("h1", "h2"), List.of("g1"), base.operations()).contentHash());
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary changed",
                List.of("h1", "h2"), List.of("g1"), base.operations()).contentHash());
        // Prefix-length framing prevents boundary collision between ["ab","c"] and ["a","bc"]
        assertNotEquals(
                baseDescriptor("skill-a", "earbuds", "Demo", "M1", "Summary",
                        List.of("ab", "c"), List.of("g1"), base.operations()).contentHash(),
                baseDescriptor("skill-a", "earbuds", "Demo", "M1", "Summary",
                        List.of("a", "bc"), List.of("g1"), base.operations()).contentHash());
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g2"), base.operations()).contentHash());

        DeviceSkillOperation alteredTimeout = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, 9_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredTimeout)).contentHash());

        DeviceSkillOperation alteredRisk = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                DeviceSkillKind.GET, DeviceSkillRisk.HIGH_RISK, true, false, 6_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredRisk)).contentHash());
    }

    @Test
    public void actionFactoryBuildsExpectedDefaultsAndOverrides() {
        DeviceSkillOperation defaultAction = DeviceSkillOperation.action(
                "device_reboot",
                "Reboot",
                "Reboot the device",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA);
        assertEquals(DeviceSkillKind.ACTION, defaultAction.kind());
        assertEquals(DeviceSkillRisk.STATE_MUTATING, defaultAction.risk());
        assertFalse(defaultAction.idempotent());
        assertFalse(defaultAction.requiresVision());
        assertEquals(10_000L, defaultAction.timeoutMs());

        DeviceSkillOperation highRiskAction = DeviceSkillOperation.action(
                "factory_reset",
                "Factory reset",
                "Reset device to factory defaults",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                DeviceSkillRisk.HIGH_RISK,
                true,
                15_000L);
        assertEquals(DeviceSkillKind.ACTION, highRiskAction.kind());
        assertEquals(DeviceSkillRisk.HIGH_RISK, highRiskAction.risk());
        assertTrue(highRiskAction.idempotent());
        assertFalse(highRiskAction.requiresVision());
        assertEquals(15_000L, highRiskAction.timeoutMs());
    }

    @Test
    public void executionGuardSuppressesDuplicateAndLateCallbacks() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            DeviceSkillExecutionGuard guard = new DeviceSkillExecutionGuard(scheduler);
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<DeviceSkillResult> received = new AtomicReference<>();

            guard.run("test_op", 5_000L, result -> {
                calls.incrementAndGet();
                received.set(result);
            }, cb -> {
                cb.accept(DeviceSkillResult.ok("{\"first\":true}"));
                cb.accept(DeviceSkillResult.ok("{\"second\":true}"));
                cb.accept(DeviceSkillResult.error("LATE", "should be ignored"));
            });

            assertEquals(1, calls.get());
            assertTrue(received.get().ok());
            assertEquals("{\"first\":true}", received.get().outputJson());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void executionGuardTimesOutAndSuppressesSubsequentCallback() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            DeviceSkillExecutionGuard guard = new DeviceSkillExecutionGuard(scheduler);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<DeviceSkillResult> received = new AtomicReference<>();
            AtomicReference<java.util.function.Consumer<DeviceSkillResult>> leakedCb = new AtomicReference<>();

            guard.run("hang_op", 80L, result -> {
                calls.incrementAndGet();
                received.set(result);
                latch.countDown();
            }, leakedCb::set);

            assertTrue("Timeout callback must fire", latch.await(2L, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
            assertFalse(received.get().ok());
            assertEquals(DeviceSkillExecutionGuard.ERROR_TIMEOUT, received.get().errorCode());

            // Late callback after timeout must be dropped
            leakedCb.get().accept(DeviceSkillResult.ok("{\"late\":true}"));
            assertEquals(1, calls.get());
            assertEquals(DeviceSkillExecutionGuard.ERROR_TIMEOUT, received.get().errorCode());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void executionGuardConvertsSynchronousRuntimeExceptionToErrorOnce() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            DeviceSkillExecutionGuard guard = new DeviceSkillExecutionGuard(scheduler);
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<DeviceSkillResult> received = new AtomicReference<>();

            guard.run("boom_op", 5_000L, result -> {
                calls.incrementAndGet();
                received.set(result);
            }, cb -> {
                throw new IllegalStateException("boom");
            });

            assertEquals(1, calls.get());
            assertFalse(received.get().ok());
            assertEquals(DeviceSkillExecutionGuard.ERROR_EXECUTION, received.get().errorCode());
            assertEquals("boom", received.get().errorMessage());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void executionGuardNormalizesNullResultAndResolvesOperationTimeout() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            DeviceSkillExecutionGuard guard = new DeviceSkillExecutionGuard(scheduler);
            AtomicReference<DeviceSkillResult> received = new AtomicReference<>();
            guard.run("null_op", 5_000L, received::set, cb -> cb.accept(null));
            assertFalse(received.get().ok());
            assertEquals(DeviceSkillExecutionGuard.ERROR_EMPTY_RESULT, received.get().errorCode());

            List<DeviceSkillOperation> ops = List.of(
                    DeviceSkillOperation.mediaCapture("cam", "Cam", "desc",
                            DeviceSkillOperation.EMPTY_OBJECT_SCHEMA, true, 12_345L));
            assertEquals(12_345L, DeviceSkillExecutionGuard.resolveTimeoutMs(ops, "cam", 5_000L));
            assertEquals(5_000L, DeviceSkillExecutionGuard.resolveTimeoutMs(ops, "missing", 5_000L));
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    public void resultSupportsZeroCopyByteLengthAndContentEquality() {
        byte[] img = new byte[]{1, 2, 3, 4};
        DeviceSkillResult a = DeviceSkillResult.okWithImage("{}", img, "image/jpeg");
        DeviceSkillResult b = DeviceSkillResult.okWithImage("{}", new byte[]{1, 2, 3, 4}, "image/jpeg");
        img[0] = 99;

        assertEquals(4, a.mediaByteLength());
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, a.mediaBytes());
        assertTrue(a.toString().contains("mediaByteLength=4"));
    }

    private static DeviceSkillDescriptor baseDescriptor(
            String skillId,
            String category,
            String displayName,
            String modelId,
            String summary,
            List<String> highlights,
            List<String> guidelines,
            List<DeviceSkillOperation> operations) {
        return new DeviceSkillDescriptor(
                skillId, category, displayName, modelId, summary, highlights, guidelines, operations);
    }
}
