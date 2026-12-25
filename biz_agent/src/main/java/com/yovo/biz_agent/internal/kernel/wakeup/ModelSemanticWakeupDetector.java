package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.WakeupDetector;

/**
 * 内置 L2 检测器：云端模型语义唤醒直通实现（当未装配端侧 KWS 唤醒词引擎时作为默认 L2 实现）。
 * 只要 L1 物理/端侧 VAD 判定人声达到最小持续时长与能量门限，即放行交由多模态模型判定意图。
 */
public final class ModelSemanticWakeupDetector implements WakeupDetector {

    public static final String ID = "wakeup.model_semantic";
    private static final float MIN_ENERGY = 0.04f;
    private static final int MIN_PCM_BYTES = 3_200; // >= 100ms @ 16kHz mono PCM16

    @NonNull
    @Override
    public String id() {
        return ID;
    }

    @NonNull
    @Override
    public Verdict evaluate(@NonNull AudioSegmentWithPreRoll segment, @NonNull WakeupContext context) {
        if (context.physicalVadTriggered() && segment.pcm16Mono().length >= MIN_PCM_BYTES) {
            return new Verdict.Accept(null, 0.85f);
        }
        if (segment.pcm16Mono().length < MIN_PCM_BYTES) {
            return Verdict.Continue.INSTANCE;
        }
        if (segment.peakEnergy() < MIN_ENERGY) {
            return new Verdict.Reject("low_energy");
        }
        return new Verdict.Accept(null, Math.min(1f, 0.5f + segment.peakEnergy() * 0.5f));
    }
}
