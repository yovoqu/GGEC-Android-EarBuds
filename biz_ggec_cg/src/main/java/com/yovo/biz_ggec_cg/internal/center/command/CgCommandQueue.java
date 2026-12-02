package com.yovo.biz_ggec_cg.internal.center.command;

import com.yovo.biz_ggec_cg.api.CgControl.ResultCode;
import com.yovo.biz_ggec_cg.internal.center.port.CgScheduler;
import com.yovo.biz_ggec_cg.internal.center.port.CgTransportPort;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfCodec;
import com.yovo.biz_ggec_cg.internal.center.protocol.CgErrorCode;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Single-flight command queue: one command on the wire at a time, explicit timeout token and
 * response matching by bizCmd. Replaces the legacy CommandQueueCenter but fixes its defects
 * (no {@code removeCallbacksAndMessages(null)}; single source of "executing" state).
 */
public final class CgCommandQueue {

    public static final long DEFAULT_INTERVAL_MS = 500L;
    private static final long NO_RESPONSE_DELAY_MS = 50L;

    private final CgTransportPort transport;
    private final CgScheduler scheduler;
    private final long intervalMs;
    private final Deque<CgCommand> queue = new ArrayDeque<>();

    private CgCommand current;
    private boolean executing;
    private boolean ready;
    private CgScheduler.Cancellable timeoutToken;
    private CgScheduler.Cancellable pumpToken;

    public CgCommandQueue(CgTransportPort transport, CgScheduler scheduler) {
        this(transport, scheduler, DEFAULT_INTERVAL_MS);
    }

    public CgCommandQueue(CgTransportPort transport, CgScheduler scheduler, long intervalMs) {
        this.transport = transport;
        this.scheduler = scheduler;
        this.intervalMs = intervalMs;
    }

    public synchronized void setReady(boolean value) {
        if (this.ready == value) {
            return;
        }
        this.ready = value;
        if (!value) {
            clearAll();
        } else {
            pump();
        }
    }

    public synchronized boolean isReady() {
        return ready;
    }

    public synchronized boolean isExecuting() {
        return executing;
    }

    public synchronized int pendingCount() {
        return queue.size() + (current != null ? 1 : 0);
    }

    /** Enqueue a command. Ignored when not ready (legacy semantics). */
    public synchronized void enqueue(CgCommand command) {
        if (command == null || !ready) {
            return;
        }
        queue.offer(command);
        if (!executing && current == null) {
            pump();
        }
    }

    /** Feed an inbound ACK frame; returns true if it matched the in-flight command by bizCmd and sid. */
    public synchronized boolean onInbound(int bizCmd, int sid, Object parsed) {
        if (current == null || !current.matches(bizCmd, sid)) {
            return false;
        }
        CgCommand command = current;
        command.state(CgCommand.State.RECEIVING);
        finish(command, ResultCode.SUCCESS, parsed, "", CgCommand.State.DONE);
        return true;
    }

    /** Feed an inbound NCK; returns true if it matched the in-flight command by bizCmd and sid. */
    public synchronized boolean onNck(int bizCmd, int sid, int errorCode) {
        if (current == null || !current.matches(bizCmd, sid)) {
            return false;
        }
        CgCommand command = current;
        finish(command, ResultCode.FAILED, null, CgErrorCode.symbol(errorCode), CgCommand.State.FAILED);
        return true;
    }

    public synchronized void release() {
        clearAll();
        ready = false;
    }

    private synchronized void pump() {
        if (executing || current != null || !ready) {
            return;
        }
        CgCommand command = queue.poll();
        if (command == null) {
            return;
        }
        current = command;
        executing = true;
        command.state(CgCommand.State.SENDING);
        boolean sent = transport.send(BfCodec.encode(command.frame()));
        if (!sent) {
            finish(command, ResultCode.FAILED, null, "send failed", CgCommand.State.FAILED);
            return;
        }
        if (command.isNeedResponse()) {
            command.state(CgCommand.State.SENT);
            timeoutToken = scheduler.postDelayed(() -> onTimeout(command), command.timeoutMs());
        } else {
            pumpToken = scheduler.postDelayed(() -> onNoResponse(command), NO_RESPONSE_DELAY_MS);
        }
    }

    private synchronized void onTimeout(CgCommand command) {
        if (current != command || command.state() != CgCommand.State.SENT) {
            return;
        }
        finish(command, ResultCode.TIMEOUT, null, "timeout", CgCommand.State.FAILED);
    }

    private synchronized void onNoResponse(CgCommand command) {
        if (current != command) {
            return;
        }
        finish(command, ResultCode.SUCCESS, null, "", CgCommand.State.DONE);
    }

    private void finish(CgCommand command, ResultCode code, Object data, String message,
                        CgCommand.State endState) {
        cancelTimeout();
        cancelPump();
        command.state(endState);
        if (command.callback() != null) {
            try {
                command.callback().onCompleted(code, data, message);
            } catch (RuntimeException callbackFailure) {
                // A faulty callback must not wedge the queue; it is dropped here by design.
            }
        }
        if (current == command) {
            current = null;
        }
        executing = false;
        schedulePump();
    }

    private void schedulePump() {
        cancelPump();
        pumpToken = scheduler.postDelayed(this::pump, intervalMs);
    }

    private void cancelTimeout() {
        if (timeoutToken != null) {
            timeoutToken.cancel();
            timeoutToken = null;
        }
    }

    private void cancelPump() {
        if (pumpToken != null) {
            pumpToken.cancel();
            pumpToken = null;
        }
    }

    private void clearAll() {
        cancelTimeout();
        cancelPump();
        queue.clear();
        current = null;
        executing = false;
    }
}
