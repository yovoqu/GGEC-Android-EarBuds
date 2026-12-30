package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

/**
 * 实时回合上行提交权归属模型（显式取代散落的布尔判断）：
 * <ul>
 *   <li>{@link #CLIENT_MANUAL}：客户端显式持有提交权与回复触发权（{@code MANUAL_COMMIT}）；</li>
 *   <li>{@link #SERVER_VAD_NO_AUTO_REPLY}：服务端 VAD 自动断句提交，但禁止自动回复（{@code AMBIENT_SILENT_OBSERVE}），需客户端触发 {@code createResponse}；</li>
 *   <li>{@link #SERVER_VAD_AUTO_REPLY}：服务端 VAD/Semantic VAD 自动断句提交并自动生成回复；</li>
 *   <li>{@link #NATIVE_FULL_DUPLEX}：原生全双工流（如 OpenAI Live / Gemini Live），无手动 commit/createResponse 协议原语。</li>
 * </ul>
 */
enum TurnCommitOwnership {
    CLIENT_MANUAL,
    SERVER_VAD_NO_AUTO_REPLY,
    SERVER_VAD_AUTO_REPLY,
    NATIVE_FULL_DUPLEX;

    @NonNull
    static TurnCommitOwnership resolve(
            boolean supportsManualTurnControl,
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference turnDetection) {
        if (!supportsManualTurnControl) {
            return NATIVE_FULL_DUPLEX;
        }
        return switch (turnDetection) {
            case MANUAL_COMMIT -> CLIENT_MANUAL;
            case AMBIENT_SILENT_OBSERVE -> SERVER_VAD_NO_AUTO_REPLY;
            case SERVER_VAD_BARGE_IN,
                 SERVER_VAD_NO_BARGE_IN,
                 SEMANTIC_VAD_LOW_EAGERNESS,
                 SEMANTIC_VAD_BARGE_IN -> SERVER_VAD_AUTO_REPLY;
        };
    }
}
