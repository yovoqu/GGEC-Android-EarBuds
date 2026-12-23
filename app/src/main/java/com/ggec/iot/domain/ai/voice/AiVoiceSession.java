package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioRoute;

/**
 * 一路语音会话。语音交流模式只有一种实现：一条实时链路直连全/多模态模型，
 * 音频收发统一走系统标准通话通道。
 */
public interface AiVoiceSession {

    /**
     * 开始一路通话。必须在主线程以外的执行器上做初始化（音频管线与网络都会阻塞）。
     * 缺模型或密钥时由实现方报成失败快照。
     */
    void start(@NonNull Listener listener);

    /** 本地输入静音开关控制（仅闭合上行闸门，绝不中断正在播放的回答与 AI 会话）。 */
    void setMicMuted(boolean micMuted);

    /** 设置双工通信方式（全双工/半双工）。严格单点控制。 */
    void setDuplex(@NonNull VoiceDuplex duplex);

    /** 切换双向音频路由（蓝牙耳机 / 听筒 / 扬声器 / 静音）。 */
    void setAudioRoute(@NonNull AiAudioRoute route);

    /** 切换上行音频流输入源（私有协议模式：蓝牙设备 / 手机麦克风 / 静音）。 */
    default void setInputSource(@NonNull AiAudioInputSource source) {
    }

    /** 用户插话：立刻停止正在生成的回答并回到聆听。 */
    void interrupt();

    /** 半双工 / 按住说话模式下显式提交当前发言并触发回复。 */
    default void commitTurn() {
    }

    /** 通话中注入一条文本消息并请求模型语音回复。 */
    default void sendText(@NonNull String text) {
    }

    /** 挂断：停止上行管线、取消请求、释放播放与系统音频路由。必须幂等。 */
    void stop();

    interface Listener {
        /** 状态、电平、路由信息与发言记录都从这里出来；实现要保证回调串行。 */
        void onSnapshot(@NonNull AiVoiceSnapshot snapshot);
    }
}
