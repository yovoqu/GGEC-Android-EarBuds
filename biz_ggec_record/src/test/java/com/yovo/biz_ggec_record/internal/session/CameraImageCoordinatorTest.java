package com.yovo.biz_ggec_record.internal.session;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.internal.media.PendantMediaRecorder;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CameraImageCoordinatorTest {

    private static YoRecordClient.CameraImageCallback stubCallback() {
        return new YoRecordClient.CameraImageCallback() {
            @Override
            public void onImage(
                    @NonNull byte[] jpegBytes,
                    long capturedAtMs,
                    long frameAgeMs,
                    @NonNull YoRecordClient.CameraImageSource source) {
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
            }
        };
    }

    @Test
    public void coalescesOverlappingTransientAndWarmRequestsWithoutOverwritingTransientOwnership() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        YoRecordClient.CameraImageCallback first = stubCallback();
        YoRecordClient.CameraImageCallback second = stubCallback();
        YoRecordClient.CameraImageCallback third = stubCallback();

        // Caller 1 starts transient AV in IDLE state
        CameraImageCoordinator.ArmResult arm1 = coordinator.armWaiter(
                first, false, true, 0L, 1_000L, 9_500L);
        assertTrue(arm1.startTransientAv());
        assertTrue(coordinator.isTransientPhotoAvActive());
        assertEquals(1, coordinator.pendingWaiterCount());

        // Caller 2 arrives before AvStatus=1 (also requests transient AV) -> coalesces without duplicate AVStart
        CameraImageCoordinator.ArmResult arm2 = coordinator.armWaiter(
                second, false, true, 0L, 1_050L, 9_500L);
        assertFalse(arm2.startTransientAv());
        assertTrue(coordinator.isTransientPhotoAvActive());
        assertEquals(2, coordinator.pendingWaiterCount());

        // Caller 3 arrives after AvStatus=1 (warm wait path, requestTransientAv=false) -> coalesces and keeps transient=true
        CameraImageCoordinator.ArmResult arm3 = coordinator.armWaiter(
                third, false, false, 0L, 1_500L, 9_000L);
        assertFalse(arm3.startTransientAv());
        assertTrue("Warm waiter must NOT overwrite transientPhotoAvActive",
                coordinator.isTransientPhotoAvActive());
        assertEquals(3, coordinator.pendingWaiterCount());

        // Frame #1 arrives -> all 3 callers satisfied atomically, transient AV stopped once queue empties
        CameraImageCoordinator.FrameArrivalResult arrival =
                coordinator.onValidJpegArrived(1L, false, 2_000L);
        assertEquals(1L, arrival.frameSeq());
        assertTrue(arrival.suppressStreamTap());
        assertEquals(3, arrival.delivered().size());
        assertTrue(arrival.delivered().contains(first));
        assertTrue(arrival.delivered().contains(second));
        assertTrue(arrival.delivered().contains(third));
        assertTrue(arrival.stopTransientAv());
        assertFalse(coordinator.isTransientPhotoAvActive());
        assertEquals(0, coordinator.pendingWaiterCount());
        assertEquals(-1L, arrival.nextTimeoutDelayMs());
    }

    @Test
    public void freshCaptureMinFrameSeqRejectsAlreadyQueuedFrameOnTapExecutor() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        // Prior frame #1 already delivered
        coordinator.onValidJpegArrived(1L, true, 1_000L);
        assertEquals(1L, coordinator.currentJpegFrameSeq());

        // Frame #2 was already assembled in PendantMediaRecorder (latestAssembledSeq=2),
        // still sitting in mediaTapImageExecutor queue before onJpegFrame runs.
        YoRecordClient.CameraImageCallback preferRecentWaiter = stubCallback();
        YoRecordClient.CameraImageCallback freshCaptureWaiter = stubCallback();

        coordinator.armWaiter(preferRecentWaiter, false, true, 2L, 2_000L, 9_000L);
        coordinator.armWaiter(freshCaptureWaiter, true, false, 2L, 2_010L, 9_000L);

        // Now queued frame #2 executes on mediaTapImageExecutor
        CameraImageCoordinator.FrameArrivalResult queuedArrival =
                coordinator.onValidJpegArrived(2L, false, 2_020L);
        assertEquals(2L, queuedArrival.frameSeq());
        assertEquals(1, queuedArrival.delivered().size());
        assertTrue(queuedArrival.delivered().contains(preferRecentWaiter));
        assertFalse("Already-queued frame #2 must NOT satisfy FRESH_CAPTURE",
                queuedArrival.delivered().contains(freshCaptureWaiter));
        assertFalse("Must NOT stop transient AV while FRESH_CAPTURE waiter is still pending",
                queuedArrival.stopTransientAv());
        assertTrue(coordinator.isTransientPhotoAvActive());
        assertEquals(1, coordinator.pendingWaiterCount());

        // Next genuinely fresh frame #3 arrives
        CameraImageCoordinator.FrameArrivalResult freshArrival =
                coordinator.onValidJpegArrived(3L, false, 3_000L);
        assertEquals(3L, freshArrival.frameSeq());
        assertEquals(1, freshArrival.delivered().size());
        assertTrue(freshArrival.delivered().contains(freshCaptureWaiter));
        assertTrue(freshArrival.stopTransientAv());
        assertEquals(0, coordinator.pendingWaiterCount());
    }

    @Test
    public void monotonicFreshnessCheckRequiresActiveAvAndElapsedWindow() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, (byte) 0xFF, (byte) 0xD9};
        PendantMediaRecorder.LatestJpegFrame fresh =
                new PendantMediaRecorder.LatestJpegFrame(jpeg, 1_700_000_000_000L, 10_000L, true);

        // Active AV + within boundedMaxAgeMs -> hit
        assertTrue(CameraImageCoordinator.isFreshCacheHit(true, fresh, 12_500L, 3_000L));
        assertEquals(2_500L, CameraImageCoordinator.computeFrameAgeMs(fresh, 12_500L));

        // Active AV + exactly at boundary -> hit
        assertTrue(CameraImageCoordinator.isFreshCacheHit(true, fresh, 13_000L, 3_000L));

        // Active AV + stale beyond maxAge -> miss
        assertFalse(CameraImageCoordinator.isFreshCacheHit(true, fresh, 13_001L, 3_000L));

        // AV not active -> miss even when frame timestamp looks recent
        assertFalse(CameraImageCoordinator.isFreshCacheHit(false, fresh, 10_100L, 3_000L));

        // Null or CRC-failed frame -> miss
        assertFalse(CameraImageCoordinator.isFreshCacheHit(true, null, 10_100L, 3_000L));
        PendantMediaRecorder.LatestJpegFrame badCrc =
                new PendantMediaRecorder.LatestJpegFrame(jpeg, 1_700_000_000_000L, 10_000L, false);
        assertFalse(CameraImageCoordinator.isFreshCacheHit(true, badCrc, 10_100L, 3_000L));
    }

    @Test
    public void hostStreamHandoffPreventsTransientFinishFromKillingVoiceSession() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        YoRecordClient.CameraImageCallback waiter = stubCallback();
        coordinator.armWaiter(waiter, false, true, 0L, 1_000L, 9_500L);
        assertTrue(coordinator.isTransientPhotoAvActive());

        // Host calls startAppAiStream() while transient photo AV is active
        AtomicBoolean avStreamRequestedByHost = new AtomicBoolean(false);
        CameraImageCoordinator.HostHandoffResult handoff =
                coordinator.handoffTransientToHostStream(() -> avStreamRequestedByHost.set(true));
        assertTrue(handoff.handedOffFromTransient());
        assertTrue(avStreamRequestedByHost.get());
        assertFalse(coordinator.isTransientPhotoAvActive());

        // JPEG arrives -> still delivers to photo waiter, does NOT suppress stream tap, does NOT stop AV
        CameraImageCoordinator.FrameArrivalResult arrival =
                coordinator.onValidJpegArrived(1L, avStreamRequestedByHost.get(), 1_800L);
        assertFalse(arrival.suppressStreamTap());
        assertEquals(1, arrival.delivered().size());
        assertFalse(arrival.stopTransientAv());

        // Even if finishTransientPhotoAvCapture() was already posted before handoff, it must abort
        assertFalse(coordinator.beginTransientStopIfStillIdle(avStreamRequestedByHost.get()));
        assertFalse(coordinator.isTransientPhotoStopping());
    }

    @Test
    public void transientStopTimeoutAbortsWhenNewCaptureStarts() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        assertTrue(coordinator.beginTransientStopIfStillIdle(false));
        assertTrue(coordinator.isTransientPhotoStopping());

        // New capture starts before stop timeout fires -> clears transientPhotoStopping atomically
        CameraImageCoordinator.ArmResult rearmed = coordinator.armWaiter(
                stubCallback(), false, true, 0L, 5_000L, 9_500L);
        assertTrue(rearmed.startTransientAv());
        assertTrue(rearmed.cancelStopTimeout());
        assertFalse(coordinator.isTransientPhotoStopping());
        assertTrue(coordinator.isTransientPhotoAvActive());

        // Stale stop timeout callback must abort cleanup
        assertFalse(coordinator.consumeTransientStopTimeout());
        assertTrue(coordinator.isTransientPhotoAvActive());
        assertEquals(1, coordinator.pendingWaiterCount());
    }

    @Test
    public void staggeredTimeoutsExpireOnlyElapsedWaiters() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        YoRecordClient.CameraImageCallback first = stubCallback();
        YoRecordClient.CameraImageCallback second = stubCallback();

        coordinator.armWaiter(first, false, true, 0L, 1_000L, 9_500L);   // deadline 10_500
        coordinator.armWaiter(second, false, false, 0L, 5_000L, 9_000L); // deadline 14_000

        // At t=10_500 only first waiter expires; second keeps waiting and transient AV stays active
        CameraImageCoordinator.FailureResult firstTimeout = coordinator.expireTimedOut(10_500L, false);
        assertEquals(1, firstTimeout.failed().size());
        assertTrue(firstTimeout.failed().contains(first));
        assertFalse(firstTimeout.stopTransientAv());
        assertEquals(3_500L, firstTimeout.nextTimeoutDelayMs());
        assertTrue(coordinator.isTransientPhotoAvActive());

        // At t=14_000 second waiter expires and transient AV stops
        CameraImageCoordinator.FailureResult secondTimeout = coordinator.expireTimedOut(14_000L, false);
        assertEquals(1, secondTimeout.failed().size());
        assertTrue(secondTimeout.failed().contains(second));
        assertTrue(secondTimeout.stopTransientAv());
        assertEquals(-1L, secondTimeout.nextTimeoutDelayMs());
        assertFalse(coordinator.isTransientPhotoAvActive());
        assertTrue("Stopping suppression must engage atomically without gap",
                coordinator.isTransientPhotoStopping());
        assertTrue(coordinator.isTransientSuppressingStream());
    }

    @Test
    public void transientSuppressionHasZeroGapBetweenFrameArrivalAndStopCompletion() {
        CameraImageCoordinator coordinator = new CameraImageCoordinator();
        assertFalse(coordinator.isTransientSuppressingStream());

        coordinator.armWaiter(stubCallback(), false, true, 0L, 1_000L, 9_500L);
        assertTrue(coordinator.isTransientPhotoAvActive());
        assertTrue(coordinator.isTransientSuppressingStream());

        // Frame arrives: transientPhotoAvActive flips false while transientPhotoStopping flips true atomically
        CameraImageCoordinator.FrameArrivalResult arrival =
                coordinator.onValidJpegArrived(1L, false, 1_500L);
        assertTrue(arrival.suppressStreamTap());
        assertTrue(arrival.stopTransientAv());
        assertFalse(coordinator.isTransientPhotoAvActive());
        assertTrue(coordinator.isTransientPhotoStopping());
        assertTrue("No gap in transient suppression between worker arrival and mainHandler stop",
                coordinator.isTransientSuppressingStream());

        // beginTransientStopIfStillIdle remains true and keeps suppression active
        assertTrue(coordinator.beginTransientStopIfStillIdle(false));
        assertTrue(coordinator.isTransientSuppressingStream());

        // Once AVStatus(0) arrives, suppression clears cleanly
        assertTrue(coordinator.clearTransientPhotoStopping());
        assertFalse(coordinator.isTransientSuppressingStream());
    }
}
