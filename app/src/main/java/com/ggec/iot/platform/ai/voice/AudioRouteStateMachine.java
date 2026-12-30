package com.ggec.iot.platform.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 双向通信音频路由纯状态机：输入 {@code (Model, Event)}，输出 {@code (Model, Actions)}。
 *
 * <p>统一采用标准通信模式（{@code MODE_IN_COMMUNICATION + USAGE_VOICE_COMMUNICATION}），
 * 所有物理路径（蓝牙通话耳机 / 扬声器 / 听筒）同时驱动麦克风输入与音频输出：</p>
 * <ul>
 *   <li>蓝牙耳机接入时自动成为默认双向通话设备，拔出/断开时自动回退扬声器；</li>
 *   <li>用户手动切到扬声器或听筒时记录 {@code userPinnedNonBluetooth}，避免无关设备回调强抢回蓝牙，
 *       直到下次蓝牙重新连接或用户主动切回蓝牙；</li>
 *   <li>{@link AiAudioRoute#MUTED} 仅将下行播放音量置 0，保留当前底层物理设备，避免重配置硬件通道。</li>
 * </ul>
 */
public final class AudioRouteStateMachine {

    private AudioRouteStateMachine() {
    }

    /** 路由生命周期状态。 */
    public enum Lifecycle {
        /** 未占用系统音频模式（通话未开始或已结束）。 */
        RELEASED,
        /** 已进入系统通信模式并持有当前双向路由。 */
        ACTIVE
    }

    /** 底层通信物理设备档位。 */
    public enum CommunicationDevice {
        BLUETOOTH,
        SPEAKER,
        EARPIECE
    }

    /** 系统音频焦点状态。 */
    public enum FocusState {
        GAINED,
        DUCKED,
        TRANSIENT_LOSS,
        LOST
    }

    public record Model(
            @NonNull Lifecycle lifecycle,
            @NonNull CommunicationDevice activeDevice,
            boolean muted,
            boolean bluetoothAvailable,
            @Nullable String bluetoothDeviceName,
            boolean userPinnedNonBluetooth,
            @NonNull FocusState focusState) {

        public Model(
                @NonNull Lifecycle lifecycle,
                @NonNull CommunicationDevice activeDevice,
                boolean muted,
                boolean bluetoothAvailable,
                @Nullable String bluetoothDeviceName,
                boolean userPinnedNonBluetooth) {
            this(lifecycle, activeDevice, muted, bluetoothAvailable, bluetoothDeviceName,
                    userPinnedNonBluetooth, FocusState.GAINED);
        }

        public Model(
                @NonNull Lifecycle lifecycle,
                @NonNull CommunicationDevice activeDevice,
                boolean muted,
                boolean bluetoothAvailable,
                @Nullable String bluetoothDeviceName,
                boolean userPinnedNonBluetooth,
                @NonNull FocusState focusState) {
            this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
            this.activeDevice = Objects.requireNonNull(activeDevice, "activeDevice");
            this.muted = muted;
            this.bluetoothAvailable = bluetoothAvailable;
            this.bluetoothDeviceName = normalizeName(bluetoothAvailable, bluetoothDeviceName);
            this.userPinnedNonBluetooth = userPinnedNonBluetooth;
            this.focusState = Objects.requireNonNull(focusState, "focusState");
        }

        @NonNull
        public static Model initial() {
            return new Model(
                    Lifecycle.RELEASED,
                    CommunicationDevice.SPEAKER,
                    false,
                    false,
                    null,
                    false,
                    FocusState.GAINED);
        }

        public float volume() {
            if (muted) {
                return 0f;
            }
            return switch (focusState) {
                case GAINED -> 1f;
                case DUCKED -> 0.25f;
                case TRANSIENT_LOSS, LOST -> 0f;
            };
        }

        @NonNull
        public AiAudioRoute effectiveRoute() {
            if (muted) {
                return AiAudioRoute.MUTED;
            }
            return switch (activeDevice) {
                case BLUETOOTH -> AiAudioRoute.BLUETOOTH;
                case SPEAKER -> AiAudioRoute.SPEAKER;
                case EARPIECE -> AiAudioRoute.EARPIECE;
            };
        }

        @NonNull
        public AiAudioRouteSnapshot toSnapshot() {
            return new AiAudioRouteSnapshot(
                    effectiveRoute(), bluetoothAvailable, bluetoothDeviceName);
        }
    }

    public sealed interface Event {
        /** 激活通话路由：进入通信模式并锚定当前物理设备与音量。 */
        record Activate() implements Event {
        }

        /** 用户选择目标路由。 */
        record SelectRoute(@NonNull AiAudioRoute route) implements Event {
            public SelectRoute(@NonNull AiAudioRoute route) {
                this.route = Objects.requireNonNull(route, "route");
            }
        }

        /** 系统蓝牙通话设备（LE Audio / HFP SCO）可用性或名称发生变化。 */
        record BluetoothAvailabilityChanged(
                boolean available,
                @Nullable String deviceName) implements Event {
        }

        /** 运行期间系统实际通信设备发生非预期漂移，需要重新锚定当前设备。 */
        record CommunicationDeviceDrifted() implements Event {
        }

        /** 系统音频焦点变化（暂失、闪避或重新获取）。 */
        record AudioFocusChanged(@NonNull FocusState focusState) implements Event {
            public AudioFocusChanged(@NonNull FocusState focusState) {
                this.focusState = Objects.requireNonNull(focusState, "focusState");
            }
        }

        /** 释放系统音频模式与通信设备占用。 */
        record Release() implements Event {
        }
    }

    public sealed interface Action {
        /** 将系统设为通信模式并路由到指定物理设备。 */
        record ApplySystemRoute(@NonNull CommunicationDevice device) implements Action {
            public ApplySystemRoute(@NonNull CommunicationDevice device) {
                this.device = Objects.requireNonNull(device, "device");
            }
        }

        /** 更新下行播放音量（静音=0f，闪避=0.25f，正常=1f）。 */
        record SetVolume(float volume) implements Action {
        }

        /** 恢复系统默认音频模式与通信设备状态。 */
        record RestoreSystemRoute() implements Action {
        }
    }

    public record Transition(@NonNull Model model, @NonNull List<Action> actions) {
        public Transition(@NonNull Model model, @NonNull List<Action> actions) {
            this.model = Objects.requireNonNull(model, "model");
            this.actions = List.copyOf(actions);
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
            // 通话结束恢复默认有声状态，避免上一通通话的输出静音遗留到下一通。
            Model next = new Model(
                    Lifecycle.RELEASED,
                    current.activeDevice(),
                    false,
                    current.bluetoothAvailable(),
                    current.bluetoothDeviceName(),
                    current.userPinnedNonBluetooth(),
                    FocusState.GAINED);
            return new Transition(next, List.of(new Action.RestoreSystemRoute()));
        }

        if (event instanceof Event.Activate) {
            CommunicationDevice nextDevice = current.activeDevice();
            if (nextDevice == CommunicationDevice.BLUETOOTH && !current.bluetoothAvailable()) {
                nextDevice = CommunicationDevice.SPEAKER;
            }
            Model next = new Model(
                    Lifecycle.ACTIVE,
                    nextDevice,
                    current.muted(),
                    current.bluetoothAvailable(),
                    current.bluetoothDeviceName(),
                    current.userPinnedNonBluetooth(),
                    FocusState.GAINED);
            List<Action> actions = List.of(
                    new Action.ApplySystemRoute(nextDevice),
                    new Action.SetVolume(next.volume()));
            return new Transition(next, actions);
        }

        if (event instanceof Event.SelectRoute select) {
            AiAudioRoute route = select.route();
            if (route == AiAudioRoute.BLUETOOTH && !current.bluetoothAvailable()) {
                return new Transition(current, List.of());
            }
            if (route == AiAudioRoute.MUTED) {
                if (current.muted()) {
                    return new Transition(current, List.of());
                }
                Model next = new Model(
                        current.lifecycle(),
                        current.activeDevice(),
                        true,
                        current.bluetoothAvailable(),
                        current.bluetoothDeviceName(),
                        current.userPinnedNonBluetooth(),
                        current.focusState());
                List<Action> actions = current.lifecycle() == Lifecycle.ACTIVE
                        && Float.compare(next.volume(), current.volume()) != 0
                        ? List.of(new Action.SetVolume(next.volume()))
                        : List.of();
                return new Transition(next, actions);
            }

            CommunicationDevice nextDevice = toDevice(route);
            boolean nextPinned = nextDevice != CommunicationDevice.BLUETOOTH
                    && current.bluetoothAvailable();
            Model next = new Model(
                    current.lifecycle(),
                    nextDevice,
                    false,
                    current.bluetoothAvailable(),
                    current.bluetoothDeviceName(),
                    nextPinned,
                    current.focusState());

            if (current.lifecycle() == Lifecycle.RELEASED) {
                return new Transition(next, List.of());
            }

            List<Action> actions = new ArrayList<>(2);
            if (current.activeDevice() != nextDevice || current.muted()) {
                actions.add(new Action.ApplySystemRoute(nextDevice));
            }
            if (Float.compare(next.volume(), current.volume()) != 0) {
                actions.add(new Action.SetVolume(next.volume()));
            }
            return new Transition(next, actions);
        }

        if (event instanceof Event.BluetoothAvailabilityChanged btChanged) {
            boolean available = btChanged.available();
            String nextName = normalizeName(available, btChanged.deviceName());

            if (!current.bluetoothAvailable() && !available) {
                return new Transition(current, List.of());
            }

            if (!current.bluetoothAvailable() && available) {
                // 蓝牙新连入：默认接管为当前通话双向设备（包含释放用户之前的临时固定）。
                Model next = new Model(
                        current.lifecycle(),
                        CommunicationDevice.BLUETOOTH,
                        current.muted(),
                        true,
                        nextName,
                        false,
                        current.focusState());
                List<Action> actions = current.lifecycle() == Lifecycle.ACTIVE
                        ? List.of(new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH))
                        : List.of();
                return new Transition(next, actions);
            }

            if (current.bluetoothAvailable() && !available) {
                CommunicationDevice nextDevice = current.activeDevice() == CommunicationDevice.BLUETOOTH
                        ? CommunicationDevice.SPEAKER
                        : current.activeDevice();
                Model next = new Model(
                        current.lifecycle(),
                        nextDevice,
                        current.muted(),
                        false,
                        null,
                        false,
                        current.focusState());
                List<Action> actions = current.lifecycle() == Lifecycle.ACTIVE
                        && current.activeDevice() == CommunicationDevice.BLUETOOTH
                        ? List.of(new Action.ApplySystemRoute(CommunicationDevice.SPEAKER))
                        : List.of();
                return new Transition(next, actions);
            }

            // 蓝牙持续可用：更新设备名称，尊重用户已手动选择的扬声器/听筒。
            boolean nameChanged = !Objects.equals(current.bluetoothDeviceName(), nextName);
            if (!nameChanged) {
                return new Transition(current, List.of());
            }
            Model next = new Model(
                    current.lifecycle(),
                    current.activeDevice(),
                    current.muted(),
                    true,
                    nextName,
                    current.userPinnedNonBluetooth(),
                    current.focusState());
            List<Action> actions = current.lifecycle() == Lifecycle.ACTIVE
                    && current.activeDevice() == CommunicationDevice.BLUETOOTH
                    ? List.of(new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH))
                    : List.of();
            return new Transition(next, actions);
        }

        if (event instanceof Event.AudioFocusChanged focusChanged) {
            FocusState nextFocus = focusChanged.focusState();
            if (current.focusState() == nextFocus) {
                return new Transition(current, List.of());
            }
            Model next = new Model(
                    current.lifecycle(),
                    current.activeDevice(),
                    current.muted(),
                    current.bluetoothAvailable(),
                    current.bluetoothDeviceName(),
                    current.userPinnedNonBluetooth(),
                    nextFocus);
            List<Action> actions = new ArrayList<>(2);
            boolean regainedAfterLoss = current.lifecycle() == Lifecycle.ACTIVE
                    && nextFocus == FocusState.GAINED
                    && (current.focusState() == FocusState.TRANSIENT_LOSS
                    || current.focusState() == FocusState.LOST);
            if (regainedAfterLoss) {
                actions.add(new Action.ApplySystemRoute(next.activeDevice()));
            }
            if (Float.compare(next.volume(), current.volume()) != 0) {
                actions.add(new Action.SetVolume(next.volume()));
            }
            return new Transition(next, actions);
        }

        if (event instanceof Event.CommunicationDeviceDrifted) {
            if (current.lifecycle() != Lifecycle.ACTIVE
                    || current.focusState() == FocusState.TRANSIENT_LOSS
                    || current.focusState() == FocusState.LOST) {
                return new Transition(current, List.of());
            }
            return new Transition(
                    current,
                    List.of(new Action.ApplySystemRoute(current.activeDevice())));
        }

        return new Transition(current, List.of());
    }

    @NonNull
    private static CommunicationDevice toDevice(@NonNull AiAudioRoute route) {
        return switch (route) {
            case BLUETOOTH -> CommunicationDevice.BLUETOOTH;
            case SPEAKER -> CommunicationDevice.SPEAKER;
            case EARPIECE -> CommunicationDevice.EARPIECE;
            case MUTED -> throw new IllegalArgumentException("MUTED has no physical device");
        };
    }

    @Nullable
    private static String normalizeName(boolean available, @Nullable String deviceName) {
        if (!available || deviceName == null) {
            return null;
        }
        String trimmed = deviceName.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
