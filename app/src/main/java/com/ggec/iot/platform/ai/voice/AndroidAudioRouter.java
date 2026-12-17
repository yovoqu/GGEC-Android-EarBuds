package com.ggec.iot.platform.ai.voice;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioOutputRoute;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Action;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Event;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Lifecycle;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Model;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.PlaybackProfile;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Transition;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * Android 音频输出路由器：执行 {@link AudioRouteStateMachine} 计算出的动作，
 * 负责 {@link AudioManager} 模式/通信设备锁定、系统设备热插拔重锚定与通话结束后的彻底释放。
 *
 * <p>严格单一职责：不管理 {@link android.media.AudioTrack} 队列与播放线程，
 * 仅通过 {@link TrackBridge} 向播放器下发「更新设备 / 重建轨道 / 调音量」指令。</p>
 */
final class AndroidAudioRouter {

    /** 路由器对播放器的最小回调接口。 */
    interface TrackBridge {
        void onUpdatePreferredDevice(@Nullable AudioDeviceInfo device);

        void onRebuildTrack(@NonNull PlaybackProfile profile);

        void onSetVolume(float volume);
    }

    private final Context context;
    private final TrackBridge trackBridge;
    private final Object lock = new Object();

    private Model model = Model.initial();
    @Nullable
    private Handler mainHandler;
    @Nullable
    private AudioManager audioManager;
    private boolean listenersRegistered;
    @Nullable
    private Object commDeviceListener;

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            onSystemDevicesChanged();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            onSystemDevicesChanged();
        }
    };

    AndroidAudioRouter(@NonNull Context context, @NonNull TrackBridge trackBridge) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
        this.trackBridge = Objects.requireNonNull(trackBridge, "trackBridge");
    }

    /** 激活路由并同步系统音频模式（可在通话开始或播放启动时调用，幂等）。 */
    void activate(@NonNull AiAudioOutputRoute route) {
        Objects.requireNonNull(route, "route");
        applyEvent(new Event.Activate(route));
    }

    /**
     * 按当前生命周期统一下发路由意图：
     * 未激活时触发 {@link Event.Activate}，已激活时触发 {@link Event.SelectRoute}。
     */
    void applyRoute(@NonNull AiAudioOutputRoute route) {
        Objects.requireNonNull(route, "route");
        boolean isActive;
        synchronized (lock) {
            isActive = model.lifecycle() == Lifecycle.ACTIVE;
        }
        applyEvent(isActive ? new Event.SelectRoute(route) : new Event.Activate(route));
    }

    /** 切换期望输出路由；若尚未激活仅记录意图，若已激活则立即驱动系统与轨道迁移。 */
    void selectRoute(@NonNull AiAudioOutputRoute route) {
        Objects.requireNonNull(route, "route");
        applyEvent(new Event.SelectRoute(route));
    }

    /** 释放系统音频模式与设备监听器，恢复系统默认路由。 */
    void release() {
        applyEvent(new Event.Release());
    }

    @NonNull
    PlaybackProfile activeProfile() {
        synchronized (lock) {
            return model.activeProfile();
        }
    }

    @NonNull
    AiAudioOutputRoute desiredRoute() {
        synchronized (lock) {
            return model.desiredRoute();
        }
    }

    float currentVolume() {
        synchronized (lock) {
            return model.volume();
        }
    }

    /** 根据当前档位构造匹配路由策略的 {@link AudioAttributes}。 */
    @NonNull
    static AudioAttributes buildAudioAttributes(@NonNull PlaybackProfile profile) {
        int usage = profile.usesCommunicationMode()
                ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                : AudioAttributes.USAGE_MEDIA;
        return new AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
    }

    /** 为指定档位解析当前最优的系统输出设备（供 AudioTrack 在 play() 前绑定）。 */
    @Nullable
    AudioDeviceInfo resolvePreferredOutputDevice(@NonNull PlaybackProfile profile) {
        AudioManager manager = manager();
        if (manager == null) {
            return null;
        }
        try {
            return switch (profile) {
                case COMMUNICATION_SPEAKER ->
                        findOutputDevice(manager, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
                case COMMUNICATION_EARPIECE ->
                        findOutputDevice(manager, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE);
                case MEDIA_BLUETOOTH -> findBluetoothOutputDevice(manager);
            };
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void onSystemDevicesChanged() {
        applyEvent(new Event.SystemDevicesChanged());
    }

    private void applyEvent(@NonNull Event event) {
        Transition transition;
        synchronized (lock) {
            transition = AudioRouteStateMachine.reduce(model, event);
            model = transition.model();
        }
        for (Action action : transition.actions()) {
            executeAction(action);
        }
    }

    private void executeAction(@NonNull Action action) {
        if (action instanceof Action.ApplySystemRoute apply) {
            ensureListenersRegistered();
            applySystemRoute(apply.profile());
        } else if (action instanceof Action.UpdateTrackDevice update) {
            trackBridge.onUpdatePreferredDevice(resolvePreferredOutputDevice(update.profile()));
        } else if (action instanceof Action.RebuildTrack rebuild) {
            trackBridge.onRebuildTrack(rebuild.profile());
        } else if (action instanceof Action.SetVolume volume) {
            trackBridge.onSetVolume(volume.volume());
        } else if (action instanceof Action.RestoreSystemRoute) {
            unregisterListeners();
            restoreSystemAudio();
        }
    }

    private void applySystemRoute(@NonNull PlaybackProfile profile) {
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        try {
            if (profile.usesCommunicationMode()) {
                if (manager.getMode() != AudioManager.MODE_IN_COMMUNICATION) {
                    manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    int targetType = expectedCommunicationDeviceType(profile);
                    AudioDeviceInfo current = manager.getCommunicationDevice();
                    if (current == null || current.getType() != targetType) {
                        AudioDeviceInfo target = findCommunicationDevice(manager, targetType);
                        if (target != null) {
                            manager.setCommunicationDevice(target);
                        }
                    }
                } else {
                    disableLegacyBluetoothSco(manager);
                    manager.setSpeakerphoneOn(profile == PlaybackProfile.COMMUNICATION_SPEAKER);
                }
            } else {
                // MEDIA_BLUETOOTH：退出通信模式，释放通信设备，避免触发经典蓝牙 HFP/SCO 占用。
                clearCommunicationRouting(manager);
                if (manager.getMode() != AudioManager.MODE_NORMAL) {
                    manager.setMode(AudioManager.MODE_NORMAL);
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void restoreSystemAudio() {
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        try {
            clearCommunicationRouting(manager);
            if (manager.getMode() != AudioManager.MODE_NORMAL) {
                manager.setMode(AudioManager.MODE_NORMAL);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void clearCommunicationRouting(@NonNull AudioManager manager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.clearCommunicationDevice();
        } else {
            disableLegacyBluetoothSco(manager);
            manager.setSpeakerphoneOn(false);
        }
    }

    @SuppressWarnings("deprecation")
    private static void disableLegacyBluetoothSco(@NonNull AudioManager manager) {
        if (manager.isBluetoothScoOn()) {
            manager.setBluetoothScoOn(false);
            manager.stopBluetoothSco();
        }
    }

    private void ensureListenersRegistered() {
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        synchronized (lock) {
            if (listenersRegistered || model.lifecycle() != Lifecycle.ACTIVE) {
                return;
            }
            listenersRegistered = true;
        }
        try {
            Handler handler = mainHandler();
            manager.registerAudioDeviceCallback(deviceCallback, handler);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioManager.OnCommunicationDeviceChangedListener listener =
                        this::onCommunicationDeviceChanged;
                commDeviceListener = listener;
                Executor executor = handler::post;
                manager.addOnCommunicationDeviceChangedListener(executor, listener);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void unregisterListeners() {
        Object activeCommListener;
        synchronized (lock) {
            if (!listenersRegistered) {
                return;
            }
            listenersRegistered = false;
            activeCommListener = commDeviceListener;
            commDeviceListener = null;
        }
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        try {
            manager.unregisterAudioDeviceCallback(deviceCallback);
        } catch (RuntimeException ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && activeCommListener instanceof AudioManager.OnCommunicationDeviceChangedListener listener) {
            try {
                manager.removeOnCommunicationDeviceChangedListener(listener);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void onCommunicationDeviceChanged(@Nullable AudioDeviceInfo device) {
        PlaybackProfile profile;
        synchronized (lock) {
            if (model.lifecycle() != Lifecycle.ACTIVE) {
                return;
            }
            profile = model.activeProfile();
        }
        if (!profile.usesCommunicationMode()) {
            return;
        }
        int expectedType = expectedCommunicationDeviceType(profile);
        if (device != null && device.getType() == expectedType) {
            return;
        }
        onSystemDevicesChanged();
    }

    private static int expectedCommunicationDeviceType(@NonNull PlaybackProfile profile) {
        return switch (profile) {
            case COMMUNICATION_SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            case COMMUNICATION_EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
            case MEDIA_BLUETOOTH -> AudioDeviceInfo.TYPE_UNKNOWN;
        };
    }

    @NonNull
    private Handler mainHandler() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }

    @Nullable
    private AudioManager manager() {
        if (audioManager == null) {
            audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }
        return audioManager;
    }

    @Nullable
    private static AudioDeviceInfo findCommunicationDevice(
            @NonNull AudioManager manager, int targetType) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        List<AudioDeviceInfo> devices = manager.getAvailableCommunicationDevices();
        for (AudioDeviceInfo device : devices) {
            if (device.getType() == targetType) {
                return device;
            }
        }
        return null;
    }

    @Nullable
    private static AudioDeviceInfo findBluetoothOutputDevice(@NonNull AudioManager manager) {
        AudioDeviceInfo a2dp = findOutputDevice(manager, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        if (a2dp != null) {
            return a2dp;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioDeviceInfo bleHeadset = findOutputDevice(manager, AudioDeviceInfo.TYPE_BLE_HEADSET);
            if (bleHeadset != null) {
                return bleHeadset;
            }
            AudioDeviceInfo bleSpeaker = findOutputDevice(manager, AudioDeviceInfo.TYPE_BLE_SPEAKER);
            if (bleSpeaker != null) {
                return bleSpeaker;
            }
        }
        return findOutputDevice(manager, AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
    }

    @Nullable
    private static AudioDeviceInfo findOutputDevice(@NonNull AudioManager manager, int targetType) {
        AudioDeviceInfo[] outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        for (AudioDeviceInfo device : outputs) {
            if (device.getType() == targetType) {
                return device;
            }
        }
        return null;
    }
}
