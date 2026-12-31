package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import java.util.function.Consumer;

/**
 * 实时语音通话与悬浮球专用领域端口（ISP 窄端口：不含文本会话、历史或外设桥接方法）。
 */
public interface AgentRealtimePort {

    void openOrAttachVoiceCall(@NonNull VoiceTurnPolicy turnPolicy);

    void releaseVoiceCallUi();

    void hangUpVoiceCall();

    void setVoiceMuted(boolean muted);

    /** 暂停或恢复陪伴逻辑会话（与仅静音麦克风正交，保留上下文与续传句柄）。 */
    default void setVoicePaused(boolean paused) {
    }

    void setVoiceTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy);

    /** 热切换当前活跃实时会话的 AI 消息触发时机（触摸时 / 主动陪伴 / 实时对话），零断连生效。 */
    default void setMessageTiming(@NonNull AiMessageTiming timing) {
    }

    void interruptVoice();

    void commitVoiceTurn();

    /** AI 流运行期间，用户按压 AI 形象开始采集强制打断即时消息。 */
    default void beginInstantMessage() {
    }

    /** 用户松手提交当前采集的即时消息并要求必答。 */
    default void commitInstantMessage() {
    }

    /** 用户上滑取消当前采集的即时消息（不触发云端回复）。 */
    default void cancelInstantMessage() {
    }

    void sendVoiceText(@NonNull String text);

    void setAudioInputSource(@NonNull AiAudioInputSource source);

    /** 通话中热切换已配置的语音模型并持久化默认选择。 */
    default void switchVoiceModel(@NonNull AiVoiceModel model) {
    }

    boolean canUseExternalDeviceAudio();

    @NonNull
    AgentRealtimeSnapshot realtimeSnapshot();

    @NonNull
    Subscription observeRealtime(@NonNull Consumer<AgentRealtimeSnapshot> observer);
}
