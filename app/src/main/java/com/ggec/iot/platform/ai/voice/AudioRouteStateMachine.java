package com.ggec.iot.platform.ai.voice;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.port.AiAudioOutputRoute;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 音频输出路由纯状态机：输入 {@code (Model, Event)}，输出 {@code (Model, Actions)}。
 *
 * <p>将「用户期望路由」与「Android 音频管线配置（AudioAttributes Usage + AudioManager Mode）」
 * 明确建模为有限状态机，彻底消除散落的布尔标志位与时序竞态：</p>
 * <ul>
 *   <li>{@link PlaybackProfile#COMMUNICATION_SPEAKER} / {@link PlaybackProfile#COMMUNICATION_EARPIECE}：
 *       使用 {@code USAGE_VOICE_COMMUNICATION + MODE_IN_COMMUNICATION} 并显式锁定内置扬声器或听筒，
 *       即使蓝牙 A2DP/BLE/HFP 已连接也能强制由手机发声，且不占用蓝牙 SCO 通道；</li>
 *   <li>{@link PlaybackProfile#MEDIA_BLUETOOTH}：
 *       使用 {@code USAGE_MEDIA + MODE_NORMAL} 走蓝牙高质量媒体通道，避免触发经典蓝牙 HFP/SCO 冲突；</li>
 *   <li>{@link AiAudioOutputRoute#MUTED}：
 *       保留当前底层 {@link PlaybackProfile} 仅将音量置 0，避免静音/取消静音时无谓重建 AudioTrack；</li>
 *   <li>当路由跨 Profile 组（通信模式 ↔ 媒体模式）切换时，自动发出 {@link Action.RebuildTrack}
 *       以按新 {@code AudioAttributes} 平滑重建播放轨道。</li>
 * </ul>
 */
public final class AudioRouteStateMachine {

    private AudioRouteStateMachine() {
    }

    /** 路由生命周期状态。 */
    public enum Lifecycle {
        /** 未占用系统音频路由（通话未开始或已结束）。 */
        RELEASED,
        /** 已激活并持有当前路由策略。 */
        ACTIVE
    }

    /** 底层音频播放配置档位：决定 AudioAttributes Usage 与 AudioManager Mode。 */
    public enum PlaybackProfile {
        COMMUNICATION_SPEAKER(true),
        COMMUNICATION_EARPIECE(true),
        MEDIA_BLUETOOTH(false);

        private final boolean communicationMode;

        PlaybackProfile(boolean communicationMode) {
            this.communicationMode = communicationMode;
        }

        /** 是否需要 {@code MODE_IN_COMMUNICATION} 与 {@code USAGE_VOICE_COMMUNICATION}。 */
        public boolean usesCommunicationMode() {
            return communicationMode;
        }
    }

    public record Model(
            @NonNull Lifecycle lifecycle,
            @NonNull AiAudioOutputRoute desiredRoute,
            @NonNull PlaybackProfile activeProfile,
            boolean muted) {

        public Model {
            Objects.requireNonNull(lifecycle, "lifecycle");
            Objects.requireNonNull(desiredRoute, "desiredRoute");
            Objects.requireNonNull(activeProfile, "activeProfile");
        }

        @NonNull
        public static Model initial() {
            return new Model(
                    Lifecycle.RELEASED,
                    AiAudioOutputRoute.SPEAKER,
                    PlaybackProfile.COMMUNICATION_SPEAKER,
                    false);
        }

        public float volume() {
            return muted ? 0f : 1f;
        }
    }

    public sealed interface Event {
        /** 激活路由（通话开始或播放启动）：确保系统音频模式与当前期望路由一致。 */
        record Activate(@NonNull AiAudioOutputRoute route) implements Event {
            public Activate {
                Objects.requireNonNull(route, "route");
            }
        }

        /** 用户或上层状态机切换输出路由。 */
        record SelectRoute(@NonNull AiAudioOutputRoute route) implements Event {
            public SelectRoute {
                Objects.requireNonNull(route, "route");
            }
        }

        /** 系统音频设备或通信设备发生变化（如蓝牙耳机中途连上/重连）。 */
        record SystemDevicesChanged() implements Event {
        }

        /** 释放路由（通话结束）：恢复系统默认音频模式。 */
        record Release() implements Event {
        }
    }

    public sealed interface Action {
        /** 将 AudioManager 模式与首选通信/输出设备同步到指定档位。 */
        record ApplySystemRoute(@NonNull PlaybackProfile profile) implements Action {
        }

        /** 仅更新运行中 AudioTrack 的 preferredDevice（同 Usage 组内切换，无需重建）。 */
        record UpdateTrackDevice(@NonNull PlaybackProfile profile) implements Action {
        }

        /** 跨 Usage 组切换（通信 ↔ 媒体）：按新档位重建运行中的 AudioTrack。 */
        record RebuildTrack(@NonNull PlaybackProfile profile) implements Action {
        }

        /** 更新运行中 AudioTrack 的音量（静音=0f，正常=1f）。 */
        record SetVolume(float volume) implements Action {
        }

        /** 释放系统音频模式占用与设备监听。 */
        record RestoreSystemRoute() implements Action {
        }
    }

    public record Transition(@NonNull Model model, @NonNull List<Action> actions) {
        public Transition {
            Objects.requireNonNull(model, "model");
            actions = List.copyOf(actions);
        }
    }

    @NonNull
    public static Transition reduce(@NonNull Model current, @NonNull Event event) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(event, "event");

        if (event instanceof Event.Release) {
            if (current.lifecycle() == Lifecycle.RELEASED) {
                return new Transition(current, List.of());
            }
            Model next = new Model(
                    Lifecycle.RELEASED,
                    current.desiredRoute(),
                    current.activeProfile(),
                    current.muted());
            return new Transition(next, List.of(new Action.RestoreSystemRoute()));
        }

        if (event instanceof Event.SystemDevicesChanged) {
            if (current.lifecycle() != Lifecycle.ACTIVE) {
                return new Transition(current, List.of());
            }
            // 系统设备热插拔（如蓝牙耳机连上）时重新锚定当前档位，防止系统静默劫持到蓝牙。
            List<Action> actions = List.of(
                    new Action.ApplySystemRoute(current.activeProfile()),
                    new Action.UpdateTrackDevice(current.activeProfile()));
            return new Transition(current, actions);
        }

        if (event instanceof Event.Activate activate) {
            AiAudioOutputRoute route = activate.route();
            PlaybackProfile nextProfile = resolveProfile(route, current.activeProfile());
            boolean nextMuted = route == AiAudioOutputRoute.MUTED;
            boolean wasActive = current.lifecycle() == Lifecycle.ACTIVE;
            boolean usageChanged = wasActive
                    && current.activeProfile().usesCommunicationMode() != nextProfile.usesCommunicationMode();

            Model next = new Model(Lifecycle.ACTIVE, route, nextProfile, nextMuted);
            List<Action> actions = new ArrayList<>(3);
            actions.add(new Action.ApplySystemRoute(nextProfile));
            if (usageChanged) {
                actions.add(new Action.RebuildTrack(nextProfile));
            } else {
                actions.add(new Action.UpdateTrackDevice(nextProfile));
            }
            actions.add(new Action.SetVolume(next.volume()));
            return new Transition(next, actions);
        }

        if (event instanceof Event.SelectRoute select) {
            AiAudioOutputRoute route = select.route();
            PlaybackProfile nextProfile = resolveProfile(route, current.activeProfile());
            boolean nextMuted = route == AiAudioOutputRoute.MUTED;
            Model next = new Model(current.lifecycle(), route, nextProfile, nextMuted);

            if (current.lifecycle() == Lifecycle.RELEASED) {
                // 尚未激活通话：只记录目标路由，待 Activate 时统一生效，避免提前抢占系统音频模式。
                return new Transition(next, List.of());
            }

            List<Action> actions = new ArrayList<>(3);
            boolean profileChanged = current.activeProfile() != nextProfile;
            boolean usageChanged = current.activeProfile().usesCommunicationMode()
                    != nextProfile.usesCommunicationMode();
            boolean muteChanged = current.muted() != nextMuted;

            if (profileChanged) {
                actions.add(new Action.ApplySystemRoute(nextProfile));
                if (usageChanged) {
                    actions.add(new Action.RebuildTrack(nextProfile));
                } else {
                    actions.add(new Action.UpdateTrackDevice(nextProfile));
                }
            } else if (!nextMuted && current.desiredRoute() == AiAudioOutputRoute.MUTED) {
                // 从静音恢复到同一档位：顺带再校准一次系统路由，确保中途热插拔后仍准确。
                actions.add(new Action.ApplySystemRoute(nextProfile));
                actions.add(new Action.UpdateTrackDevice(nextProfile));
            }

            if (muteChanged) {
                actions.add(new Action.SetVolume(next.volume()));
            }
            return new Transition(next, actions);
        }

        return new Transition(current, List.of());
    }

    @NonNull
    static PlaybackProfile resolveProfile(
            @NonNull AiAudioOutputRoute route,
            @NonNull PlaybackProfile fallback) {
        return switch (route) {
            case SPEAKER -> PlaybackProfile.COMMUNICATION_SPEAKER;
            case EARPIECE -> PlaybackProfile.COMMUNICATION_EARPIECE;
            case BLUETOOTH -> PlaybackProfile.MEDIA_BLUETOOTH;
            case MUTED -> fallback;
        };
    }
}
