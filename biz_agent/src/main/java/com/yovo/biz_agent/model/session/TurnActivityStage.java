package com.yovo.biz_agent.model.session;

/**
 * 会话回合的强类型细粒度中间执行阶段（与粗粒度 {@link AgentTurnState} 协同，覆盖快慢脑全链路过程态）：
 * <ul>
 *   <li>快脑感知与上行：{@link #IDLE} / {@link #LISTENING} / {@link #UPLOADING_MEDIA} / {@link #TRANSCRIBING} / {@link #ARBITRATING}；</li>
 *   <li>上下文与推理：{@link #PREPARING_CONTEXT} / {@link #THINKING_FAST} / {@link #REASONING_DEEP}；</li>
 *   <li>工具、审批与资源：{@link #EXECUTING_TOOL} / {@link #AWAITING_APPROVAL} / {@link #READING_RESOURCE}；</li>
 *   <li>委派与切换：{@link #DELEGATING} / {@link #HANDING_OFF}；</li>
 *   <li>输出与排空：{@link #STREAMING_TEXT} / {@link #SPEAKING} / {@link #DRAINING_PLAYBACK}。</li>
 * </ul>
 */
public enum TurnActivityStage {
    IDLE,
    LISTENING,
    UPLOADING_MEDIA,
    TRANSCRIBING,
    ARBITRATING,
    PREPARING_CONTEXT,
    THINKING_FAST,
    REASONING_DEEP,
    EXECUTING_TOOL,
    AWAITING_APPROVAL,
    READING_RESOURCE,
    DELEGATING,
    HANDING_OFF,
    STREAMING_TEXT,
    SPEAKING,
    DRAINING_PLAYBACK;

    /** 是否属于需要保持思考/处理态的活跃中间阶段（非空闲且非纯收音/纯播报）。 */
    public boolean isProcessingStage() {
        return switch (this) {
            case UPLOADING_MEDIA, TRANSCRIBING, ARBITRATING, PREPARING_CONTEXT,
                    THINKING_FAST, REASONING_DEEP, EXECUTING_TOOL, AWAITING_APPROVAL,
                    READING_RESOURCE, DELEGATING, HANDING_OFF -> true;
            case IDLE, LISTENING, STREAMING_TEXT, SPEAKING, DRAINING_PLAYBACK -> false;
        };
    }

    /** 是否处于输出展示/播报阶段。 */
    public boolean isOutputStage() {
        return this == STREAMING_TEXT || this == SPEAKING || this == DRAINING_PLAYBACK;
    }
}
