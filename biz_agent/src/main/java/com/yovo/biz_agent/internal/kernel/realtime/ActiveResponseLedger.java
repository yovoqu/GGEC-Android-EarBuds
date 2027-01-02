package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 实时通道活跃响应账本、工具续播围栏与过期围栏：
 * <ul>
 *   <li>以显式 {@link ResponseDisposition} 区分正常活跃、等待工具续播、环境静默、工具静默、用户打断、暂停取消与看门狗过期；</li>
 *   <li>精确跟踪 Response #1 的 {@code serverResponseOpen} / {@code responseDoneForToolBatch} /
 *       {@code pendingToolContinuationAfterResponseDone}，消除工具快速失败先于 {@code response.done} 到达的续播丢失竞态；</li>
 *   <li>看门狗超时后仅建立有界时间与回合围栏（默认 15s），一旦新用户输入或新回合开始立即清除围栏，彻底杜绝误杀下一轮正常 Server-VAD 响应。</li>
 * </ul>
 */
final class ActiveResponseLedger {

    private static final long ORPHAN_FENCE_WINDOW_MS = 15_000L;
    /** 原生全双工通道不支持服务端 response.cancel 时，手动打断后的本地在途音频丢弃静默窗口。 */
    static final long LIVE_INTERRUPT_SUPPRESS_WINDOW_MS = 1_800L;
    /** 原生全双工通道无 response.done 时，环境陪伴被主动性策略抑制的有界静默窗口（防永久锁死）。 */
    static final long LIVE_AMBIENT_SUPPRESS_WINDOW_MS = 2_000L;

    enum ResponseDisposition {
        NONE,
        ACTIVE,
        AWAITING_TOOL_FOLLOWUP,
        SUPPRESSED_AMBIENT,
        SILENCED_BY_TOOL,
        CANCELLED_BY_USER,
        CANCELLED_BY_PAUSE,
        EXPIRED_WATCHDOG
    }

    private long responseEpoch = -1L;
    @Nullable
    private String responseId;
    @Nullable
    private String itemId;
    private int contentIndex;
    @NonNull
    private ResponseDisposition disposition = ResponseDisposition.NONE;

    private boolean serverResponseOpen;
    private boolean toolCallEmitted;
    private boolean responseDoneForToolBatch;
    private boolean pendingToolContinuationAfterResponseDone;
    private int pendingUnsolicitedCancelDones;

    private long orphanFenceUntilMs;
    private long orphanFenceTurnSeq = -1L;
    private long liveInterruptMuteUntilMs;
    private long liveAmbientSuppressUntilMs;

    long responseEpoch() {
        return responseEpoch;
    }

    @Nullable
    String responseId() {
        return responseId;
    }

    @Nullable
    String itemId() {
        return itemId;
    }

    int contentIndex() {
        return contentIndex;
    }

    @NonNull
    ResponseDisposition disposition() {
        return disposition;
    }

    boolean isSuppressedOrSilenced() {
        return disposition == ResponseDisposition.SUPPRESSED_AMBIENT
                || disposition == ResponseDisposition.SILENCED_BY_TOOL
                || disposition == ResponseDisposition.CANCELLED_BY_USER
                || disposition == ResponseDisposition.CANCELLED_BY_PAUSE
                || disposition == ResponseDisposition.EXPIRED_WATCHDOG;
    }

    boolean hasActiveResponse() {
        return (disposition == ResponseDisposition.ACTIVE
                || disposition == ResponseDisposition.AWAITING_TOOL_FOLLOWUP)
                && responseEpoch >= 0L;
    }

    boolean hasOpenServerResponse() {
        return serverResponseOpen;
    }

    boolean isToolCallEmitted() {
        return toolCallEmitted;
    }

    boolean isResponseDoneForToolBatch() {
        return responseDoneForToolBatch || !serverResponseOpen;
    }

    boolean hasPendingToolContinuationAfterResponseDone() {
        return pendingToolContinuationAfterResponseDone;
    }

    /** 标记在途工具/委派或播放排空期间取消了一条非预期响应（不污染既有工具批次状态）。 */
    void markUnsolicitedResponseCancelled() {
        this.pendingUnsolicitedCancelDones++;
    }

    boolean isDiscardingUnsolicitedResponse() {
        return this.pendingUnsolicitedCancelDones > 0;
    }

    /** 消费一条已被取消的非预期响应的 {@code response.done}，仅递减该计数而不影响工具在途态。 */
    boolean consumeCancelledUnsolicitedResponseDone() {
        if (this.pendingUnsolicitedCancelDones <= 0) {
            return false;
        }
        this.pendingUnsolicitedCancelDones--;
        return true;
    }

    void beginActive(long epoch, @Nullable String responseId) {
        this.responseEpoch = epoch;
        this.responseId = responseId;
        this.itemId = null;
        this.contentIndex = 0;
        this.disposition = ResponseDisposition.ACTIVE;
        this.serverResponseOpen = true;
        this.toolCallEmitted = false;
        this.responseDoneForToolBatch = false;
        this.pendingToolContinuationAfterResponseDone = false;
        this.pendingUnsolicitedCancelDones = 0;
        clearExpirationFence();
    }

    void adoptLiveStreamIfUnbound(long epoch) {
        if (this.responseEpoch == -1L || this.disposition == ResponseDisposition.NONE) {
            this.responseEpoch = epoch;
            this.disposition = ResponseDisposition.ACTIVE;
            clearExpirationFence();
        }
    }

    void markToolCallEmitted(long epoch) {
        adoptLiveStreamIfUnbound(epoch);
        this.toolCallEmitted = true;
    }

    void markToolBatchResponseDone() {
        this.serverResponseOpen = false;
        this.responseDoneForToolBatch = true;
        this.responseId = null;
    }

    void markPendingToolContinuationAfterResponseDone() {
        this.pendingToolContinuationAfterResponseDone = true;
    }

    boolean consumePendingToolContinuationAfterResponseDone() {
        if (!this.pendingToolContinuationAfterResponseDone) {
            return false;
        }
        this.pendingToolContinuationAfterResponseDone = false;
        this.serverResponseOpen = false;
        this.responseDoneForToolBatch = true;
        this.responseId = null;
        this.disposition = ResponseDisposition.AWAITING_TOOL_FOLLOWUP;
        return true;
    }

    void transitionToAwaitingToolFollowup(long epoch) {
        this.responseEpoch = epoch;
        this.responseId = null;
        this.serverResponseOpen = false;
        this.pendingToolContinuationAfterResponseDone = false;
        this.disposition = ResponseDisposition.AWAITING_TOOL_FOLLOWUP;
        clearExpirationFence();
    }

    void attachAudioItem(@NonNull String itemId, int contentIndex) {
        this.itemId = itemId;
        this.contentIndex = contentIndex;
    }

    void clearResponseIdOnly() {
        this.responseId = null;
    }

    void markDisposed(@NonNull ResponseDisposition nextDisposition) {
        this.disposition = nextDisposition;
        this.responseId = null;
        this.responseEpoch = -1L;
        clearToolBatchFlags();
    }

    void clearActive() {
        this.responseId = null;
        this.itemId = null;
        this.contentIndex = 0;
        this.responseEpoch = -1L;
        clearToolBatchFlags();
        if (this.disposition == ResponseDisposition.ACTIVE
                || this.disposition == ResponseDisposition.AWAITING_TOOL_FOLLOWUP) {
            this.disposition = ResponseDisposition.NONE;
        }
    }

    /** 消费完被静默/抑制/取消响应的 {@code response.done} 后复位一次性处置态，避免陈旧抑制残留到后续回合。 */
    void clearAfterResponseDone() {
        this.responseId = null;
        this.itemId = null;
        this.contentIndex = 0;
        this.responseEpoch = -1L;
        clearToolBatchFlags();
        if (this.disposition == ResponseDisposition.ACTIVE
                || this.disposition == ResponseDisposition.AWAITING_TOOL_FOLLOWUP
                || this.disposition == ResponseDisposition.SILENCED_BY_TOOL
                || this.disposition == ResponseDisposition.SUPPRESSED_AMBIENT
                || this.disposition == ResponseDisposition.CANCELLED_BY_USER
                || this.disposition == ResponseDisposition.EXPIRED_WATCHDOG) {
            this.disposition = ResponseDisposition.NONE;
        }
    }

    boolean matchesEpoch(long currentEpoch) {
        return this.responseEpoch == currentEpoch
                && (this.disposition == ResponseDisposition.ACTIVE
                || this.disposition == ResponseDisposition.AWAITING_TOOL_FOLLOWUP);
    }

    boolean isStaleFrame(@Nullable String frameResponseId) {
        return frameResponseId != null
                && !frameResponseId.isBlank()
                && this.responseId != null
                && !this.responseId.equals(frameResponseId);
    }

    /** 看门狗超时时记录有界时间 + 回合序号围栏，防止迟到响应被误播，但不跨新用户输入生效。 */
    void armExpirationFence(long nowMs, long expiredTurnSeq) {
        this.orphanFenceUntilMs = nowMs + ORPHAN_FENCE_WINDOW_MS;
        this.orphanFenceTurnSeq = expiredTurnSeq;
        markDisposed(ResponseDisposition.EXPIRED_WATCHDOG);
    }

    /** 任意新用户发言或显式回合开始时立即清除过期围栏。 */
    void clearExpirationFence() {
        this.orphanFenceUntilMs = 0L;
        this.orphanFenceTurnSeq = -1L;
    }

    /** 判断某条无主 {@code response.created} 是否命中有效看门狗过期围栏（命中后自动消耗该围栏）。 */
    boolean consumeMatchingExpirationFence(long nowMs, long currentTurnSeq, boolean idleOrigin) {
        if (!idleOrigin || orphanFenceTurnSeq < 0L) {
            return false;
        }
        if (nowMs > orphanFenceUntilMs || currentTurnSeq != orphanFenceTurnSeq) {
            clearExpirationFence();
            return false;
        }
        clearExpirationFence();
        markDisposed(ResponseDisposition.EXPIRED_WATCHDOG);
        return true;
    }

    void resetForNewTurn() {
        this.disposition = ResponseDisposition.NONE;
        this.responseId = null;
        this.itemId = null;
        this.contentIndex = 0;
        this.responseEpoch = -1L;
        this.liveAmbientSuppressUntilMs = 0L;
        this.pendingUnsolicitedCancelDones = 0;
        clearToolBatchFlags();
    }

    void armLiveInterruptSuppression(long nowMs, long windowMs) {
        this.liveInterruptMuteUntilMs = nowMs + Math.max(200L, windowMs);
    }

    void clearLiveInterruptSuppression() {
        this.liveInterruptMuteUntilMs = 0L;
        if (this.disposition == ResponseDisposition.CANCELLED_BY_USER) {
            this.disposition = ResponseDisposition.NONE;
        }
    }

    boolean isLiveInterruptSuppressed(long nowMs) {
        if (this.liveInterruptMuteUntilMs <= 0L) {
            return false;
        }
        if (nowMs >= this.liveInterruptMuteUntilMs) {
            clearLiveInterruptSuppression();
            return false;
        }
        return true;
    }

    void armLiveAmbientSuppression(long nowMs, long windowMs) {
        this.liveAmbientSuppressUntilMs = nowMs + Math.max(200L, windowMs);
        this.responseId = null;
        this.responseEpoch = -1L;
        clearToolBatchFlags();
    }

    void clearLiveAmbientSuppression() {
        this.liveAmbientSuppressUntilMs = 0L;
        if (this.disposition == ResponseDisposition.SUPPRESSED_AMBIENT) {
            this.disposition = ResponseDisposition.NONE;
        }
    }

    boolean isLiveAmbientSuppressed(long nowMs) {
        if (this.liveAmbientSuppressUntilMs <= 0L) {
            return false;
        }
        if (nowMs >= this.liveAmbientSuppressUntilMs) {
            clearLiveAmbientSuppression();
            return false;
        }
        return true;
    }

    void resetAll() {
        resetForNewTurn();
        clearExpirationFence();
        clearLiveInterruptSuppression();
        clearLiveAmbientSuppression();
    }

    private void clearToolBatchFlags() {
        this.serverResponseOpen = false;
        this.toolCallEmitted = false;
        this.responseDoneForToolBatch = false;
        this.pendingToolContinuationAfterResponseDone = false;
    }
}
