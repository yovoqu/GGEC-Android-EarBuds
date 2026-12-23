package com.yovo.biz_ggec_record.model;

/**
 * AI 会话状态快照（CG01 AI 吊坠协议 v1.04 §3.8）。
 */
public final class RecordAiSessionState {

    public static final int UNKNOWN = -1;
    public static final int STATUS_IDLE = 0;
    public static final int STATUS_ACTIVE = 1;

    public static final int AV_TYPE_NEW_AUDIO = 0;
    public static final int AV_TYPE_REUSE_AV = 1;

    public static final int STOP_REASON_USER = 0;
    public static final int STOP_REASON_TIMEOUT = 1;
    public static final int STOP_REASON_LOW_BATTERY = 2;
    public static final int STOP_REASON_ERROR = 3;

    private final int status;
    private final int sessionId;
    private final int avType;
    private final int lastStopReason;
    private final int aiEnabled;

    public RecordAiSessionState(int status, int sessionId, int avType, int lastStopReason, int aiEnabled) {
        this.status = status;
        this.sessionId = sessionId;
        this.avType = avType;
        this.lastStopReason = lastStopReason;
        this.aiEnabled = aiEnabled;
    }

    public static RecordAiSessionState empty() {
        return new RecordAiSessionState(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);
    }

    public int status() {
        return status;
    }

    public boolean isInSession() {
        return status == STATUS_ACTIVE;
    }

    public int sessionId() {
        return sessionId;
    }

    public int avType() {
        return avType;
    }

    public int lastStopReason() {
        return lastStopReason;
    }

    /** -1=未知，0=关，1=开。 */
    public int aiEnabled() {
        return aiEnabled;
    }

    public RecordAiSessionState withStatus(int nextStatus) {
        return new RecordAiSessionState(nextStatus,
                nextStatus == STATUS_IDLE ? UNKNOWN : sessionId,
                nextStatus == STATUS_IDLE ? UNKNOWN : avType,
                lastStopReason,
                aiEnabled);
    }

    public RecordAiSessionState withSessionOpened(int nextSessionId, int nextAvType) {
        return new RecordAiSessionState(STATUS_ACTIVE, nextSessionId, nextAvType, lastStopReason, aiEnabled);
    }

    public RecordAiSessionState withSessionStopped(int reason) {
        return new RecordAiSessionState(STATUS_IDLE, UNKNOWN, UNKNOWN, reason, aiEnabled);
    }

    public RecordAiSessionState withAiEnabled(boolean enabled) {
        return new RecordAiSessionState(status, sessionId, avType, lastStopReason, enabled ? 1 : 0);
    }
}
