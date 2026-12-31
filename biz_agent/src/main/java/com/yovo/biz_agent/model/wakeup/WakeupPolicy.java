package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/**
 * 终端级完全解耦的唤醒与云端流绑定策略：
 * <ul>
 *   <li>支持<b>单一模式</b>（纯显式 / 纯物理 VAD / 纯模型 VAD / 纯主动陪伴）；</li>
 *   <li>支持<b>正交组合</b>（如主动陪伴 + 物理 VAD、物理 VAD + 模型 VAD 级联）；</li>
 *   <li>将「云端 AI 流启停绑定 ({@link CloudStreamBinding})」与「VAD 路由 ({@link VadWakeupMode})」完全正交分离。</li>
 * </ul>
 */
public record WakeupPolicy(
        @NonNull Set<WakeupMode> enabledModes,
        @NonNull VadWakeupMode vadWakeupMode,
        @NonNull CloudStreamBinding streamBinding,
        boolean allowEphemeralOnPhysicalVad,
        int preRollMs,
        long standbyTimeoutMs,
        boolean allowPhysicalVadGate) {

    public static final int DEFAULT_PRE_ROLL_MS = 500;
    public static final long DEFAULT_STANDBY_TIMEOUT_MS = 15_000L;

    /** 单一模式：仅显式会话启停（如 AI Clip / 手机纯手动会话）。 */
    public static final WakeupPolicy EXPLICIT_ONLY = new WakeupPolicy(
            Set.of(WakeupMode.EXPLICIT_SESSION),
            VadWakeupMode.OFF,
            CloudStreamBinding.MANUAL_UI,
            false,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            false);

    /** 单一模式：纯物理 VAD 触发（跳过模型 VAD，直接提升为高优即时消息，未开流时可按需临时拉起）。 */
    public static final WakeupPolicy PHYSICAL_VAD_ONLY = new WakeupPolicy(
            Set.of(WakeupMode.HYBRID_VAD_WAKEUP),
            VadWakeupMode.PHYSICAL_ONLY,
            CloudStreamBinding.ON_DEMAND_EPHEMERAL,
            true,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            true);

    /** 单一模式：纯模型 VAD 自由对话（如实时打断自由语音会话）。 */
    public static final WakeupPolicy MODEL_VAD_ONLY = new WakeupPolicy(
            Set.of(WakeupMode.EXPLICIT_SESSION, WakeupMode.HYBRID_VAD_WAKEUP),
            VadWakeupMode.MODEL_ONLY,
            CloudStreamBinding.MANUAL_UI,
            false,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            false);

    /** 单一模式：纯主动陪伴（仅跟随持续媒体流，不启用物理 VAD）。 */
    public static final WakeupPolicy PROACTIVE_AMBIENT_ONLY = new WakeupPolicy(
            Set.of(WakeupMode.PROACTIVE_AMBIENT),
            VadWakeupMode.OFF,
            CloudStreamBinding.FOLLOW_MEDIA_STREAM,
            false,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            false);

    /** 正交组合：物理 VAD + 模型 VAD 两级级联唤醒。 */
    public static final WakeupPolicy HYBRID_VAD_DEFAULT = new WakeupPolicy(
            Set.of(WakeupMode.EXPLICIT_SESSION, WakeupMode.HYBRID_VAD_WAKEUP),
            VadWakeupMode.HYBRID_CASCADE,
            CloudStreamBinding.ON_DEMAND_EPHEMERAL,
            true,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            true);

    /**
     * 正交组合：主动陪伴（云端流跟随持续媒体流）+ 物理 VAD 直接触发高优即时消息
     * （持续流运行中直接穿透冷却与静默必答；空闲/未开流时按需临时拉起云端流，答完排空自动停流）。
     */
    public static final WakeupPolicy PROACTIVE_WITH_PHYSICAL_VAD = new WakeupPolicy(
            Set.of(WakeupMode.EXPLICIT_SESSION, WakeupMode.HYBRID_VAD_WAKEUP, WakeupMode.PROACTIVE_AMBIENT),
            VadWakeupMode.PHYSICAL_ONLY,
            CloudStreamBinding.FOLLOW_MEDIA_STREAM,
            true,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            true);

    /** 全能力正交组合：显式 + 两级级联 VAD + 主动陪伴。 */
    public static final WakeupPolicy PROACTIVE_FULL = new WakeupPolicy(
            Set.of(WakeupMode.EXPLICIT_SESSION, WakeupMode.HYBRID_VAD_WAKEUP, WakeupMode.PROACTIVE_AMBIENT),
            VadWakeupMode.HYBRID_CASCADE,
            CloudStreamBinding.FOLLOW_MEDIA_STREAM,
            true,
            DEFAULT_PRE_ROLL_MS,
            DEFAULT_STANDBY_TIMEOUT_MS,
            true);

    /** 兼容四参构造器：默认推导正交 VAD 与流绑定策略。 */
    public WakeupPolicy(
            @NonNull Set<WakeupMode> enabledModes,
            int preRollMs,
            long standbyTimeoutMs,
            boolean allowPhysicalVadGate) {
        this(enabledModes,
                inferVadMode(enabledModes, allowPhysicalVadGate),
                enabledModes.contains(WakeupMode.PROACTIVE_AMBIENT)
                        ? CloudStreamBinding.FOLLOW_MEDIA_STREAM
                        : (enabledModes.contains(WakeupMode.HYBRID_VAD_WAKEUP)
                                ? CloudStreamBinding.ON_DEMAND_EPHEMERAL
                                : CloudStreamBinding.MANUAL_UI),
                allowPhysicalVadGate,
                preRollMs,
                standbyTimeoutMs,
                allowPhysicalVadGate);
    }

    public WakeupPolicy {
        enabledModes = Set.copyOf(Objects.requireNonNull(enabledModes, "enabledModes"));
        Objects.requireNonNull(vadWakeupMode, "vadWakeupMode");
        Objects.requireNonNull(streamBinding, "streamBinding");
        if (preRollMs < 0 || preRollMs > 5_000) {
            throw new IllegalArgumentException("preRollMs must be within [0, 5000]");
        }
        if (standbyTimeoutMs < 1_000L) {
            throw new IllegalArgumentException("standbyTimeoutMs must be >= 1000ms");
        }
    }

    public boolean supports(@NonNull WakeupMode mode) {
        return enabledModes.contains(mode);
    }

    @NonNull
    private static VadWakeupMode inferVadMode(@NonNull Set<WakeupMode> modes, boolean physicalGate) {
        if (!modes.contains(WakeupMode.HYBRID_VAD_WAKEUP)) {
            return VadWakeupMode.OFF;
        }
        return physicalGate ? VadWakeupMode.HYBRID_CASCADE : VadWakeupMode.MODEL_ONLY;
    }
}
