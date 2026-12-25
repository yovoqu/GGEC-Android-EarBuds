package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.function.Consumer;

/**
 * 实时语音通话与悬浮球专用领域端口（ISP 窄端口：不含文本会话、历史或外设桥接方法）。
 */
public interface AgentRealtimePort {

    void openOrAttachVoiceCall(@NonNull VoiceDuplex duplex);

    void releaseVoiceCallUi();

    void hangUpVoiceCall();

    void setVoiceMuted(boolean muted);

    void setVoiceDuplex(@NonNull VoiceDuplex duplex);

    void interruptVoice();

    void commitVoiceTurn();

    void sendVoiceText(@NonNull String text);

    void setAudioInputSource(@NonNull AiAudioInputSource source);

    boolean canUseExternalDeviceAudio();

    @NonNull
    AgentRealtimeSnapshot realtimeSnapshot();

    @NonNull
    Subscription observeRealtime(@NonNull Consumer<AgentRealtimeSnapshot> observer);
}
