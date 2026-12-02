package com.yovo.biz_ggec_cg.internal.center.command;

import com.yovo.biz_ggec_cg.api.CgControl.CommandCallback;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;

/** One queued command: frame + callback + timeout + lifecycle state. */
public final class CgCommand {

    public enum State {
        QUEUED, SENDING, SENT, RECEIVING, DONE, FAILED
    }

    private final BfFrame frame;
    private final CommandCallback callback;
    private boolean needResponse = true;
    private long timeoutMs = 2000L;
    private State state = State.QUEUED;

    public CgCommand(BfFrame frame, CommandCallback callback) {
        this.frame = frame;
        this.callback = callback;
    }

    public BfFrame frame() {
        return frame;
    }

    public CommandCallback callback() {
        return callback;
    }

    public boolean isNeedResponse() {
        return needResponse;
    }

    public CgCommand needResponse(boolean value) {
        this.needResponse = value;
        return this;
    }

    public long timeoutMs() {
        return timeoutMs;
    }

    public CgCommand timeoutMs(long value) {
        this.timeoutMs = value;
        return this;
    }

    public State state() {
        return state;
    }

    public void state(State value) {
        this.state = value;
    }

    public int bizCmd() {
        return frame.bizCmd();
    }

    public int sid() {
        return frame.sid();
    }

    public boolean matches(int inboundBizCmd, int inboundSid) {
        return frame.bizCmd() == inboundBizCmd && frame.sid() == inboundSid;
    }
}
