package com.ggec.iot.platform.ai.voice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioFocusPort;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Action;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.CommunicationDevice;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Event;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.FocusState;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Lifecycle;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Model;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Transition;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Android 双向语音通信音频路由器（进程内唯一持有 {@link AudioManager} 通信模式的组件）：
 * <ul>
 *   <li>同一把 {@link #routerLock} 串行执行状态归约与系统 {@link AudioManager} 副作用，
 *       消除“状态更新后释放锁再改系统状态”造成的跨线程乱序与模式泄漏；</li>
 *   <li>{@link #snapshot()} 与 {@link #currentVolume()} 通过 {@code volatile} 快照无锁读取，
 *       观察者通知在释放 {@link #routerLock} 后按单调递增版本号 {@link #notifyLock} 串行派发；</li>
 *   <li>监听系统音频焦点变化（{@link AudioManager.OnAudioFocusChangeListener}），来电或闹钟抢占
 *       焦点时主动静音并在重新获焦后恢复双向通信路由；</li>
 *   <li>Android 12+（API 31+）使用 {@link AudioManager#setCommunicationDevice(AudioDeviceInfo)}，
 *       优先选择 {@code TYPE_BLE_HEADSET}（LE Audio），回退到 {@code TYPE_BLUETOOTH_SCO}；</li>
 *   <li>Android 10–11（API 29–30）兼容使用 {@code startBluetoothSco / setSpeakerphoneOn} 并监听 SCO 状态。</li>
 * </ul>
 */
public final class AndroidAudioRouter implements AiAudioRoutePort, AiAudioFocusPort {

    interface VolumeListener {
        void onVolumeChanged(float volume);
    }

    private static final String TAG = "AndroidAudioRouter";
    private static final int MAX_DRIFT_RETRIES = 2;

    private final Context context;
    /** 串行保护状态归约与全部 AudioManager / VolumeListener 副作用，绝不持此锁回调外部观察者。 */
    private final Object routerLock = new Object();
    /** 释放 routerLock 后按版本号顺序串行派发观察者快照，避免旧快照反超新快照或死锁。 */
    private final Object notifyLock = new Object();
    private final CopyOnWriteArraySet<Observer> observers = new CopyOnWriteArraySet<>();
    private final CopyOnWriteArrayList<VolumeListener> volumeListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<Boolean>> focusObservers = new CopyOnWriteArrayList<>();

    private volatile AiAudioRouteSnapshot latestSnapshot = AiAudioRouteSnapshot.speaker();
    private volatile float latestVolume = 1f;
    private volatile boolean latestFocused;

    private Model model = Model.initial();
    private long snapshotVersion;
    private long notifiedVersion;
    private int driftRetries;
    private int activeLeaseCount;
    @Nullable
    private Handler mainHandler;
    @Nullable
    private AudioManager audioManager;
    @Nullable
    private AudioFocusRequest audioFocusRequest;
    private boolean deviceCallbackRegistered;
    private boolean activeListenersRegistered;
    @Nullable
    private Object commDeviceListener;
    @Nullable
    private BroadcastReceiver scoStateReceiver;

    private final AudioManager.OnAudioFocusChangeListener focusChangeListener =
            this::onAudioFocusChange;

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            refreshBluetoothAvailability();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            refreshBluetoothAvailability();
        }
    };

    public AndroidAudioRouter(@NonNull Context context) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
    }

    @NonNull
    @Override
    public AiAudioRouteSnapshot snapshot() {
        return latestSnapshot;
    }

    @Override
    public void activate() {
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            activeLeaseCount++;
            ensureDeviceCallbackRegisteredLocked();
            boolean changed = applyEventLocked(queryBluetoothEvent());
            if (activeLeaseCount == 1 || model.lifecycle() != Lifecycle.ACTIVE) {
                changed |= applyEventLocked(new Event.Activate());
            }
            if (changed) {
                versionToNotify = snapshotVersion;
                snapshotToNotify = latestSnapshot;
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    @Override
    public void selectRoute(@NonNull AiAudioRoute route) {
        Objects.requireNonNull(route, "route");
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            boolean changed = applyEventLocked(queryBluetoothEvent());
            changed |= applyEventLocked(new Event.SelectRoute(route));
            if (changed) {
                versionToNotify = snapshotVersion;
                snapshotToNotify = latestSnapshot;
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    @Override
    public void release() {
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            if (activeLeaseCount > 0) {
                activeLeaseCount--;
            }
            if (activeLeaseCount > 0) {
                return;
            }
            if (applyEventLocked(new Event.Release())) {
                versionToNotify = snapshotVersion;
                snapshotToNotify = latestSnapshot;
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    /** 进程退出或装配根释放时彻底解绑全部系统监听与音频焦点。 */
    public void close() {
        synchronized (routerLock) {
            activeLeaseCount = 0;
            applyEventLocked(new Event.Release());
            abandonVoiceAudioFocusLocked();
            unregisterActiveListenersLocked();
            unregisterDeviceCallbackLocked();
        }
        observers.clear();
        volumeListeners.clear();
        focusObservers.clear();
    }

    @Override
    public void addObserver(@NonNull Observer observer) {
        Objects.requireNonNull(observer, "observer");
        observers.add(observer);
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            ensureDeviceCallbackRegisteredLocked();
            if (applyEventLocked(queryBluetoothEvent())) {
                versionToNotify = snapshotVersion;
                snapshotToNotify = latestSnapshot;
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    @Override
    public void removeObserver(@NonNull Observer observer) {
        Objects.requireNonNull(observer, "observer");
        observers.remove(observer);
        synchronized (routerLock) {
            if (observers.isEmpty() && model.lifecycle() == Lifecycle.RELEASED) {
                unregisterDeviceCallbackLocked();
            }
        }
    }

    void addVolumeListener(@NonNull VolumeListener listener) {
        Objects.requireNonNull(listener, "listener");
        volumeListeners.addIfAbsent(listener);
        listener.onVolumeChanged(latestVolume);
    }

    void removeVolumeListener(@NonNull VolumeListener listener) {
        Objects.requireNonNull(listener, "listener");
        volumeListeners.remove(listener);
    }

    @Override
    public boolean requestFocus() {
        boolean granted;
        synchronized (routerLock) {
            granted = requestVoiceAudioFocusLocked();
            if (granted) {
                applyEventLocked(new Event.AudioFocusChanged(FocusState.GAINED));
            }
        }
        notifyFocusIfChanged(granted);
        return granted;
    }

    @Override
    public void abandonFocus() {
        synchronized (routerLock) {
            abandonVoiceAudioFocusLocked();
            if (model.lifecycle() == Lifecycle.RELEASED) {
                applyEventLocked(new Event.AudioFocusChanged(FocusState.GAINED));
            }
        }
        notifyFocusIfChanged(false);
    }

    @NonNull
    @Override
    public Subscription observeFocusChanges(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        focusObservers.addIfAbsent(listener);
        listener.accept(latestFocused);
        return () -> focusObservers.remove(listener);
    }

    private void notifyFocusIfChanged(boolean focused) {
        boolean changed;
        synchronized (notifyLock) {
            changed = (latestFocused != focused);
            latestFocused = focused;
        }
        if (changed) {
            for (Consumer<Boolean> observer : focusObservers) {
                try {
                    observer.accept(focused);
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Focus observer threw exception", ex);
                }
            }
        }
    }

    float currentVolume() {
        return latestVolume;
    }

    @NonNull
    static AudioAttributes buildVoiceAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
    }

    private void refreshBluetoothAvailability() {
        applyEvent(queryBluetoothEvent());
    }

    @NonNull
    private Event.BluetoothAvailabilityChanged queryBluetoothEvent() {
        BluetoothHeadsetInfo info = queryBluetoothHeadset();
        return new Event.BluetoothAvailabilityChanged(info.available(), info.name());
    }

    private void applyEvent(@NonNull Event event) {
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            if (applyEventLocked(event)) {
                versionToNotify = snapshotVersion;
                snapshotToNotify = latestSnapshot;
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    /** 必须在 {@link #routerLock} 内调用：同步归约并按序执行系统副作用。 */
    private boolean applyEventLocked(@NonNull Event event) {
        AiAudioRouteSnapshot beforeSnapshot = model.toSnapshot();
        if (event instanceof Event.Activate
                || event instanceof Event.SelectRoute
                || event instanceof Event.BluetoothAvailabilityChanged) {
            driftRetries = 0;
        }
        Transition transition = AudioRouteStateMachine.reduce(model, event);
        model = transition.model();
        AiAudioRouteSnapshot afterSnapshot = model.toSnapshot();
        latestSnapshot = afterSnapshot;
        latestVolume = model.volume();
        for (Action action : transition.actions()) {
            executeActionLocked(action);
        }
        if (!Objects.equals(beforeSnapshot, afterSnapshot)) {
            snapshotVersion++;
            return true;
        }
        return false;
    }

    private void executeActionLocked(@NonNull Action action) {
        if (action instanceof Action.ApplySystemRoute apply) {
            ensureDeviceCallbackRegisteredLocked();
            ensureActiveListenersRegisteredLocked();
            requestVoiceAudioFocusLocked();
            applySystemRouteLocked(apply.device());
        } else if (action instanceof Action.SetVolume volume) {
            float targetVolume = volume.volume();
            for (VolumeListener listener : volumeListeners) {
                listener.onVolumeChanged(targetVolume);
            }
        } else if (action instanceof Action.RestoreSystemRoute) {
            unregisterActiveListenersLocked();
            restoreSystemAudioLocked();
            abandonVoiceAudioFocusLocked();
            if (observers.isEmpty()) {
                unregisterDeviceCallbackLocked();
            }
        }
    }

    private void applySystemRouteLocked(@NonNull CommunicationDevice device) {
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        try {
            if (manager.getMode() != AudioManager.MODE_IN_COMMUNICATION) {
                manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo current = manager.getCommunicationDevice();
                if (!matchesCommunicationDevice(current, device)) {
                    AudioDeviceInfo target = findCommunicationDevice(manager, device);
                    if (target != null) {
                        manager.setCommunicationDevice(target);
                    }
                }
            } else {
                applyLegacyRoute(manager, device);
            }
        } catch (RuntimeException ex) {
            AppLog.w(TAG, "applySystemRouteLocked failed for device=" + device, ex);
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_ROUTE_APPLY_FAILED", TAG,
                    "applySystemRoute failed: " + ex.getMessage(), true, ex);
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyLegacyRoute(
            @NonNull AudioManager manager,
            @NonNull CommunicationDevice device) {
        switch (device) {
            case BLUETOOTH -> {
                manager.setSpeakerphoneOn(false);
                if (!manager.isBluetoothScoOn()) {
                    manager.startBluetoothSco();
                }
                manager.setBluetoothScoOn(true);
            }
            case SPEAKER -> {
                stopLegacyScoIfOn(manager);
                manager.setSpeakerphoneOn(true);
            }
            case EARPIECE -> {
                stopLegacyScoIfOn(manager);
                manager.setSpeakerphoneOn(false);
            }
        }
    }

    private void restoreSystemAudioLocked() {
        AudioManager manager = manager();
        if (manager == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice();
            } else {
                stopLegacyScoIfOn(manager);
                manager.setSpeakerphoneOn(false);
            }
            if (manager.getMode() != AudioManager.MODE_NORMAL) {
                manager.setMode(AudioManager.MODE_NORMAL);
            }
        } catch (RuntimeException ex) {
            AppLog.w(TAG, "restoreSystemAudioLocked failed", ex);
        }
    }

    @SuppressWarnings("deprecation")
    private static void stopLegacyScoIfOn(@NonNull AudioManager manager) {
        if (manager.isBluetoothScoOn()) {
            manager.setBluetoothScoOn(false);
            manager.stopBluetoothSco();
        }
    }

    private boolean requestVoiceAudioFocusLocked() {
        AudioManager manager = manager();
        if (manager == null) {
            return false;
        }
        if (audioFocusRequest != null) {
            return latestFocused;
        }
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(buildVoiceAudioAttributes())
                .setOnAudioFocusChangeListener(focusChangeListener, mainHandler())
                .build();
        audioFocusRequest = request;
        try {
            int result = manager.requestAudioFocus(request);
            boolean granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!granted) {
                audioFocusRequest = null;
            }
            latestFocused = granted;
            return granted;
        } catch (RuntimeException ex) {
            audioFocusRequest = null;
            latestFocused = false;
            AppLog.w(TAG, "requestAudioFocus failed", ex);
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_FOCUS_REQUEST_FAILED", TAG,
                    "requestAudioFocus failed: " + ex.getMessage(), true, ex);
            return false;
        }
    }

    private void abandonVoiceAudioFocusLocked() {
        AudioFocusRequest request = audioFocusRequest;
        audioFocusRequest = null;
        latestFocused = false;
        AudioManager manager = manager();
        if (manager != null && request != null) {
            try {
                manager.abandonAudioFocusRequest(request);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "abandonAudioFocusRequest failed", ex);
            }
        }
    }

    private void ensureDeviceCallbackRegisteredLocked() {
        AudioManager manager = manager();
        if (manager == null || deviceCallbackRegistered) {
            return;
        }
        deviceCallbackRegistered = true;
        try {
            manager.registerAudioDeviceCallback(deviceCallback, mainHandler());
        } catch (RuntimeException ex) {
            deviceCallbackRegistered = false;
            AppLog.w(TAG, "registerAudioDeviceCallback failed", ex);
        }
    }

    private void unregisterDeviceCallbackLocked() {
        if (!deviceCallbackRegistered) {
            return;
        }
        deviceCallbackRegistered = false;
        AudioManager manager = manager();
        if (manager != null) {
            try {
                manager.unregisterAudioDeviceCallback(deviceCallback);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "unregisterAudioDeviceCallback failed", ex);
            }
        }
    }

    private void ensureActiveListenersRegisteredLocked() {
        AudioManager manager = manager();
        if (manager == null || activeListenersRegistered || model.lifecycle() != Lifecycle.ACTIVE) {
            return;
        }
        activeListenersRegistered = true;
        try {
            Handler handler = mainHandler();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioManager.OnCommunicationDeviceChangedListener listener =
                        this::onCommunicationDeviceChanged;
                commDeviceListener = listener;
                Executor executor = handler::post;
                manager.addOnCommunicationDeviceChangedListener(executor, listener);
            } else {
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context ctx, Intent intent) {
                        onLegacyScoStateChanged(intent);
                    }
                };
                scoStateReceiver = receiver;
                IntentFilter filter = new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
                registerInternalReceiver(receiver, filter);
            }
        } catch (RuntimeException ex) {
            activeListenersRegistered = false;
            AppLog.w(TAG, "ensureActiveListenersRegisteredLocked failed", ex);
        }
    }

    private void registerInternalReceiver(
            @NonNull BroadcastReceiver receiver,
            @NonNull IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
    }

    private void unregisterActiveListenersLocked() {
        if (!activeListenersRegistered) {
            return;
        }
        activeListenersRegistered = false;
        Object activeCommListener = commDeviceListener;
        commDeviceListener = null;
        BroadcastReceiver receiver = scoStateReceiver;
        scoStateReceiver = null;
        AudioManager manager = manager();
        if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && activeCommListener instanceof AudioManager.OnCommunicationDeviceChangedListener listener) {
            try {
                manager.removeOnCommunicationDeviceChangedListener(listener);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "removeOnCommunicationDeviceChangedListener failed", ex);
            }
        }
        if (receiver != null) {
            try {
                context.unregisterReceiver(receiver);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "unregisterReceiver(scoStateReceiver) failed", ex);
            }
        }
    }

    private void onAudioFocusChange(int focusChange) {
        FocusState next = switch (focusChange) {
            case AudioManager.AUDIOFOCUS_GAIN,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> FocusState.GAINED;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusState.DUCKED;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> FocusState.TRANSIENT_LOSS;
            case AudioManager.AUDIOFOCUS_LOSS -> FocusState.LOST;
            default -> null;
        };
        if (next != null) {
            applyEvent(new Event.AudioFocusChanged(next));
            notifyFocusIfChanged(next == FocusState.GAINED);
        }
    }

    private void onCommunicationDeviceChanged(@Nullable AudioDeviceInfo device) {
        long versionToNotify = -1L;
        AiAudioRouteSnapshot snapshotToNotify = null;
        synchronized (routerLock) {
            if (model.lifecycle() != Lifecycle.ACTIVE) {
                return;
            }
            BluetoothHeadsetInfo info = queryBluetoothHeadset();
            if (info.available() != model.bluetoothAvailable()) {
                if (applyEventLocked(
                        new Event.BluetoothAvailabilityChanged(info.available(), info.name()))) {
                    versionToNotify = snapshotVersion;
                    snapshotToNotify = latestSnapshot;
                }
            } else if (matchesCommunicationDevice(device, model.activeDevice())) {
                driftRetries = 0;
            } else if (driftRetries < MAX_DRIFT_RETRIES) {
                driftRetries++;
                applyEventLocked(new Event.CommunicationDeviceDrifted());
            }
        }
        if (versionToNotify >= 0L) {
            notifyObserversIfNewer(versionToNotify, snapshotToNotify);
        }
    }

    @SuppressWarnings("deprecation")
    private void onLegacyScoStateChanged(@Nullable Intent intent) {
        if (intent == null) {
            return;
        }
        int scoState = intent.getIntExtra(
                AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR);
        if (scoState == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
            synchronized (routerLock) {
                AudioManager manager = manager();
                boolean wantBt = model.lifecycle() == Lifecycle.ACTIVE
                        && model.activeDevice() == CommunicationDevice.BLUETOOTH;
                if (manager != null && wantBt) {
                    try {
                        manager.setBluetoothScoOn(true);
                    } catch (RuntimeException ex) {
                        AppLog.w(TAG, "setBluetoothScoOn(true) failed on SCO connected", ex);
                    }
                }
            }
        } else if (scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED) {
            refreshBluetoothAvailability();
        }
    }

    @NonNull
    private BluetoothHeadsetInfo queryBluetoothHeadset() {
        AudioManager manager = manager();
        if (manager == null) {
            return new BluetoothHeadsetInfo(false, null);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo ble = findAvailableCommunicationDevice(
                        manager, AudioDeviceInfo.TYPE_BLE_HEADSET);
                if (ble != null) {
                    return new BluetoothHeadsetInfo(true, productNameOf(ble));
                }
                AudioDeviceInfo sco = findAvailableCommunicationDevice(
                        manager, AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
                if (sco != null) {
                    return new BluetoothHeadsetInfo(true, productNameOf(sco));
                }
                return new BluetoothHeadsetInfo(false, null);
            }
            AudioDeviceInfo[] outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo device : outputs) {
                if (device != null && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    return new BluetoothHeadsetInfo(true, productNameOf(device));
                }
            }
        } catch (RuntimeException ex) {
            AppLog.w(TAG, "queryBluetoothHeadset failed", ex);
        }
        return new BluetoothHeadsetInfo(false, null);
    }

    private static boolean matchesCommunicationDevice(
            @Nullable AudioDeviceInfo device,
            @NonNull CommunicationDevice expected) {
        if (device == null) {
            return false;
        }
        int type = device.getType();
        return switch (expected) {
            case BLUETOOTH -> type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && type == AudioDeviceInfo.TYPE_BLE_HEADSET);
            case SPEAKER -> type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            case EARPIECE -> type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
        };
    }

    @Nullable
    private static AudioDeviceInfo findCommunicationDevice(
            @NonNull AudioManager manager,
            @NonNull CommunicationDevice target) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        return switch (target) {
            case BLUETOOTH -> {
                AudioDeviceInfo ble = findAvailableCommunicationDevice(
                        manager, AudioDeviceInfo.TYPE_BLE_HEADSET);
                yield ble != null ? ble : findAvailableCommunicationDevice(
                        manager, AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
            }
            case SPEAKER -> findAvailableCommunicationDevice(
                    manager, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
            case EARPIECE -> findAvailableCommunicationDevice(
                    manager, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE);
        };
    }

    @Nullable
    private static AudioDeviceInfo findAvailableCommunicationDevice(
            @NonNull AudioManager manager,
            int targetType) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return null;
        }
        List<AudioDeviceInfo> devices = manager.getAvailableCommunicationDevices();
        for (AudioDeviceInfo device : devices) {
            if (device != null && device.getType() == targetType) {
                return device;
            }
        }
        return null;
    }

    @Nullable
    private static String productNameOf(@NonNull AudioDeviceInfo device) {
        CharSequence name = device.getProductName();
        if (name == null) {
            return null;
        }
        String trimmed = name.toString().strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void notifyObserversIfNewer(long version, @NonNull AiAudioRouteSnapshot snapshot) {
        synchronized (notifyLock) {
            if (version <= notifiedVersion) {
                return;
            }
            notifiedVersion = version;
            for (Observer observer : observers) {
                try {
                    observer.onRouteChanged(snapshot);
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Route observer threw exception", ex);
                }
            }
        }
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

    private record BluetoothHeadsetInfo(boolean available, @Nullable String name) {
    }
}
