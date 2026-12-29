package com.yovo.biz_agent.internal.android.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AudioFocusPort;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** 系统音频焦点守卫（实现 {@link AudioFocusPort}）：来电或强音频抢占时通知监听器暂停/恢复。 */
public final class AndroidAudioFocusGuard implements AudioFocusPort {

    @Nullable
    private final AudioManager audioManager;
    private final CopyOnWriteArrayList<Consumer<Boolean>> listeners = new CopyOnWriteArrayList<>();
    @Nullable
    private AudioFocusRequest focusRequest;

    public AndroidAudioFocusGuard(@NonNull Context context) {
        this.audioManager = (AudioManager) Objects.requireNonNull(context, "context")
                .getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
    }

    public AndroidAudioFocusGuard(@NonNull Context context, @NonNull Consumer<Boolean> onFocusChanged) {
        this(context);
        observeFocusChanges(onFocusChanged);
    }

    @Override
    public void observeFocusChanges(@NonNull Consumer<Boolean> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
    }

    @Override
    public synchronized boolean requestFocus() {
        if (audioManager == null) {
            return true;
        }
        if (focusRequest == null) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change == AudioManager.AUDIOFOCUS_LOSS
                                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            notifyFocusChanged(false);
                        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                            notifyFocusChanged(true);
                        }
                    })
                    .build();
        }
        int res = audioManager.requestAudioFocus(focusRequest);
        return res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    @Override
    public synchronized void abandonFocus() {
        if (audioManager != null && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest);
        }
    }

    private void notifyFocusChanged(boolean focused) {
        for (Consumer<Boolean> listener : listeners) {
            listener.accept(focused);
        }
    }
}
