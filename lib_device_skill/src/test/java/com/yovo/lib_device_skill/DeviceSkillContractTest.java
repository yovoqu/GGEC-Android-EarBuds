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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
                List.of(DeviceSkillOperation.get(
                        "op_get",
                        "Get",
                        "desc",
                        DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                        "{\"type\":\"object\"}",
                        "hint-1")));

        DeviceSkillDescriptor identical = baseDescriptor(
                "skill-a",
                "earbuds",
                "Demo",
                "M1",
                "Summary",
                List.of("h1", "h2"),
                List.of("g1"),
                List.of(DeviceSkillOperation.get(
                        "op_get",
                        "Get",
                        "desc",
                        DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                        "{\"type\":\"object\"}",
                        "hint-1")));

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
                "{\"type\":\"object\"}", "hint-1",
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, true, 9_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredTimeout)).contentHash());

        DeviceSkillOperation alteredRisk = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}", "hint-1",
                DeviceSkillKind.GET, DeviceSkillRisk.HIGH_RISK, true, false, true, 6_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredRisk)).contentHash());

        DeviceSkillOperation alteredOutputSchema = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\",\"additionalProperties\":false}", "hint-1",
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, true, 6_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredOutputSchema)).contentHash());

        DeviceSkillOperation alteredHint = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}", "hint-2",
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, true, 6_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredHint)).contentHash());

        DeviceSkillOperation alteredRetryable = new DeviceSkillOperation(
                "op_get", "Get", "desc", DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}", "hint-1",
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, false, 6_000L);
        assertNotEquals(hash, baseDescriptor(
                "skill-a", "earbuds", "Demo", "M1", "Summary",
                List.of("h1", "h2"), List.of("g1"), List.of(alteredRetryable)).contentHash());
    }

    @Test
    public void operationFactoriesSetExpectedDefaultsAndPolicies() {
        DeviceSkillOperation readOnly = DeviceSkillOperation.readOnly(
                "op_read", "Read", "Read state",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}",
                "read hint");
        assertEquals(DeviceSkillKind.GET, readOnly.kind());
        assertEquals(DeviceSkillRisk.READ_ONLY, readOnly.risk());
        assertTrue(readOnly.retryableOnTransient());
        assertEquals("read hint", readOnly.compactUsageHint());

        DeviceSkillOperation mutating = DeviceSkillOperation.stateMutating(
                "op_set", "Set", "Set state",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}",
                "set hint");
        assertEquals(DeviceSkillKind.SET, mutating.kind());
        assertEquals(DeviceSkillRisk.STATE_MUTATING, mutating.risk());
        assertFalse(mutating.retryableOnTransient());

        DeviceSkillOperation capture = DeviceSkillOperation.mediaCapture(
                "op_cam", "Cam", "Take photo",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA,
                "{\"type\":\"object\"}",
                "no gallery save",
                true,
                12_000L);
        assertEquals(DeviceSkillKind.MEDIA_CAPTURE, capture.kind());
        assertTrue(capture.requiresVision());
        assertFalse(capture.retryableOnTransient());

        DeviceSkillOperation defaultAction = DeviceSkillOperation.action(
                "device_reboot",
                "Reboot",
                "Reboot the device",
                DeviceSkillOperation.EMPTY_OBJECT_SCHEMA);
        assertEquals(DeviceSkillKind.ACTION, defaultAction.kind());
        assertEquals(DeviceSkillRisk.STATE_MUTATING, defaultAction.risk());
        assertFalse(defaultAction.idempotent());
        assertFalse(defaultAction.requiresVision());
        assertFalse(defaultAction.retryableOnTransient());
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
    public void structuredErrorNormalizationAndFactoriesWork() {
        DeviceSkillError normalized = new DeviceSkillError("  ", null, false, null, null);
        assertEquals("FAILED", normalized.code());
        assertEquals(DeviceSkillErrorCategory.INTERNAL, normalized.category());
        assertEquals("", normalized.message());
        assertEquals("", normalized.recoveryGuidance());

        DeviceSkillError covered = DeviceSkillError.precondition("CAMERA_COVERED", "cover closed", "ask user to slide open");
        assertEquals(DeviceSkillErrorCategory.PRECONDITION, covered.category());
        assertFalse(covered.retryable());

        DeviceSkillError busy = DeviceSkillError.deviceBusy("BUSY_MEETING_RECORD", "recording", "inform user");
        assertEquals(DeviceSkillErrorCategory.DEVICE_BUSY, busy.category());
        assertFalse(busy.retryable());

        DeviceSkillError disc = DeviceSkillError.disconnected("offline", "reconnect");
        assertEquals("DEVICE_NOT_CONNECTED", disc.code());
        assertEquals(DeviceSkillErrorCategory.DISCONNECTED, disc.category());
        assertFalse(disc.retryable());

        DeviceSkillError validation = DeviceSkillError.validation("bad json");
        assertEquals("INVALID_ARGUMENTS", validation.code());
        assertEquals(DeviceSkillErrorCategory.VALIDATION, validation.category());

        DeviceSkillError transientErr = DeviceSkillError.transientError("TIMEOUT", "timed out", "try again");
        assertEquals(DeviceSkillErrorCategory.TRANSIENT, transientErr.category());
        assertTrue(transientErr.retryable());

        DeviceSkillError unsupported = DeviceSkillError.unsupported("not supported");
        assertEquals("UNSUPPORTED_OPERATION", unsupported.code());
        assertEquals(DeviceSkillErrorCategory.UNSUPPORTED, unsupported.category());
    }

    @Test
    public void mediaAttachmentClonesBytesAndResultExposesUnifiedFields() {
        byte[] raw = new byte[]{1, 2, 3, 4};
        DeviceSkillMediaAttachment a = new DeviceSkillMediaAttachment("image/jpeg", raw, 999L, false, "live");
        DeviceSkillMediaAttachment b = new DeviceSkillMediaAttachment("image/jpeg", new byte[]{1, 2, 3, 4}, 999L, false, "live");
        raw[0] = 99;

        assertEquals(4, a.byteLength());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, a.bytes());
        assertNull(a.mediaRefId());
        byte[] leakedCopy = a.bytes();
        leakedCopy[1] = 88;
        assertArrayEquals(new byte[]{1, 2, 3, 4}, a.bytes());
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertFalse(a.persisted());

        DeviceSkillMediaAttachment withRef = new DeviceSkillMediaAttachment(
                "image/jpeg", new byte[]{1, 2, 3, 4}, 999L, false, "live", "  cam_999_1  ");
        DeviceSkillMediaAttachment withSameRef = new DeviceSkillMediaAttachment(
                "image/jpeg", new byte[]{1, 2, 3, 4}, 999L, false, "live", "cam_999_1");
        DeviceSkillMediaAttachment withBlankRef = new DeviceSkillMediaAttachment(
                "image/jpeg", new byte[]{1, 2, 3, 4}, 999L, false, "live", "   ");
        assertEquals("cam_999_1", withRef.mediaRefId());
        assertNull(withBlankRef.mediaRefId());
        assertEquals(withRef, withSameRef);
        assertEquals(withRef.hashCode(), withSameRef.hashCode());
        assertNotEquals(a, withRef);
        assertEquals(a, withBlankRef);
        assertTrue(withRef.toString().contains("mediaRefId=cam_999_1"));

        DeviceSkillResult res = DeviceSkillResult.okWithAttachments(
                "{\"capturedAtMs\":999}",
                List.of(a),
                "inspect directly",
                "captured snapshot");
        assertTrue(res.ok());
        assertTrue(res.hasMedia());
        assertEquals(1, res.mediaAttachments().size());
        assertEquals("image/jpeg", res.mediaMimeType());
        assertEquals(4, res.mediaByteLength());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, res.mediaBytes());
        assertEquals("inspect directly", res.modelGuidance());
        assertEquals("captured snapshot", res.displaySummary());
        assertNull(res.error());
        assertNull(res.errorCode());
        assertNull(res.errorMessage());

        DeviceSkillResult err = DeviceSkillResult.error(
                DeviceSkillError.precondition("CAMERA_COVERED", "closed", "open cover"));
        assertFalse(err.ok());
        assertEquals("", err.outputJson());
        assertNotNull(err.error());
        assertEquals("CAMERA_COVERED", err.errorCode());
        assertEquals("closed", err.errorMessage());
        assertNull(err.mediaBytes());
        assertNull(err.mediaMimeType());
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
            assertEquals(DeviceSkillErrorCategory.TRANSIENT, received.get().error().category());
            assertFalse(received.get().error().retryable());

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
