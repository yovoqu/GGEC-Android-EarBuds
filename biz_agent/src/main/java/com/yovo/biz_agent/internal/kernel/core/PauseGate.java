package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;

import java.util.Objects;

/**
 * Agent Run 协作式暂停/恢复闸门（纯 Java 21，与 {@link CancellationScope} 级联解阻）。
 */
public final class PauseGate {

    private final Object lock = new Object();
    private boolean pauseRequested;
    @Nullable
    private String pauseReason;
    @Nullable
    private String pendingResumeNote;
    private boolean cancelled;

    /** 请求在下一个安全边界暂停 Run；若已取消或已处于暂停请求态则返回 {@code false}。 */
    public boolean requestPause(@Nullable String reason) {
        synchronized (lock) {
            if (cancelled || pauseRequested) {
                return false;
            }
            pauseRequested = true;
            pauseReason = (reason == null || reason.isBlank()) ? "Paused by caller" : reason.trim();
            return true;
        }
    }

    /** 恢复处于暂停态的 Run，并可选注入恢复备注。 */
    public boolean resume(@Nullable String resumeNote) {
        synchronized (lock) {
            if (cancelled || !pauseRequested) {
                return false;
            }
            pauseRequested = false;
            pauseReason = null;
            if (resumeNote != null && !resumeNote.isBlank()) {
                pendingResumeNote = resumeNote.trim();
            }
            lock.notifyAll();
            return true;
        }
    }

    /** 取消闸门并立即唤醒任何阻塞在 {@link #awaitResume(CancellationScope)} 的线程。 */
    public void cancel() {
        synchronized (lock) {
            cancelled = true;
            pauseRequested = false;
            lock.notifyAll();
        }
    }

    public boolean isPauseRequested() {
        synchronized (lock) {
            return pauseRequested && !cancelled;
        }
    }

    @Nullable
    public String pauseReason() {
        synchronized (lock) {
            return pauseReason;
        }
    }

    /**
     * 阻塞等待外部调用 {@link #resume(String)} 或 {@link CancellationScope} 被取消。
     *
     * @return 若恢复时携带了备注则返回该备注文本，否则返回 {@code null}
     */
    @Nullable
    public String awaitResume(@NonNull CancellationScope scope) throws InterruptedException {
        Objects.requireNonNull(scope, "scope");
        AgentSubscription cancelHook = scope.registerCancelable(this::cancel);
        try {
            synchronized (lock) {
                while (pauseRequested && !cancelled && !scope.isCancelled()) {
                    lock.wait();
                }
                String note = pendingResumeNote;
                pendingResumeNote = null;
                return note;
            }
        } finally {
            cancelHook.cancel();
        }
    }
}
