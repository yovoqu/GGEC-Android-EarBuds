package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiFailureKind;

/**
 * 语音通话音频采集端口。
 *
 * <p>单一职责：按系统当前通信通道采集 PCM16 单声道小端音频帧并标注实际采样率，
 * 通过 {@link Listener#onPcm(byte[], int)} 推送给上行管线。输入设备随系统通信路由自动切换，
 * 本端口不直接操纵系统音频模式。</p>
 */
public interface AiAudioCapture {

    /** 启动音频采集。 */
    void start(@NonNull Listener listener);

    /** 停止音频采集。必须幂等，且返回后不再投递新帧。 */
    void stop();

    interface Listener {
        /**
         * 产出一帧 PCM16 单声道小端数据。
         *
         * @param pcm16        原始 PCM 字节块
         * @param sampleRateHz 这一帧真实的采集采样率（Hz）
         */
        void onPcm(@NonNull byte[] pcm16, int sampleRateHz);

        /**
         * 采集发生致命故障（例如权限失效或录音设备异常）。
         */
        void onFailure(@NonNull AiFailureKind kind, @NonNull String detail);
    }
}
