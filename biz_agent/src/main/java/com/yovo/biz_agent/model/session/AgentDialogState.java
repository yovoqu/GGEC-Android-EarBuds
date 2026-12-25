package com.yovo.biz_agent.model.session;

/**
 * Agent 认知交互状态（与 {@link CloudStreamState} 彻底正交）：
 * 仅描述云端流运行期内的统一交互相位，不掺杂底层连接/唤醒状态，也不衍生“录音”伪状态。
 *
 * <p>说明：用户即时消息（{@code InstantMessageSignal}，无论是 UI 按住还是设备物理 VAD 触发）
 * 属于输入事件原语；一旦触发即进入统一的 {@link #LISTENING}（正在聆听）。</p>
 */
public enum AgentDialogState {
    /** 空闲未交互（对应云端流 STOPPED / CONNECTING / RECONNECTING / ERROR）。 */
    IDLE,
    /** 云端已接通热备待命（如半双工已接通但音频上行关闸，等待按住或物理 VAD 触发即时消息）。 */
    CONNECTED_READY,
    /** 主动陪伴静默聆听（结合 visualStreamActive 投影为视觉感知态）。 */
    SILENT_LISTENING,
    /** 正在聆听（全双工自由对话、UI 按住发即时消息、设备物理 VAD 发即时消息均统一归入此态）。 */
    LISTENING,
    /** 理解与思考生成中（含工具调用）。 */
    THINKING,
    /** 语音播报中。 */
    SPEAKING,
    /** 麦克风静音。 */
    MUTED,
    /** 会话已正常结束（区别于错误态）。 */
    ENDED
}
