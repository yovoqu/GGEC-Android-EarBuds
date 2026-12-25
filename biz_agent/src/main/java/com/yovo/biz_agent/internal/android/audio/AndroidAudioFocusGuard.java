package com.yovo.biz_agent.internal.android.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.function.Consumer;

/** 系统音频焦点守卫：来电或强音频抢占时自动通知 AgentRuntime 暂停/恢复，避免与电话叠音。 */
public final class AndroidAudioFocusGuard {

    private final AudioManager audioManager;
    private final Consumer<Boolean> onFocusChanged;
    @Nullable
    private AudioFocusRequest focusRequest;

    public AndroidAudioFocusGuard(@NonNull Context context, @NonNull Consumer<Boolean> onFocusChanged) {
        this.audioManager = (AudioManager) Objects.requireNonNull(context, "context")
                .getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        this.onFocusChanged = Objects.requireNonNull(onFocusChanged, "onFocusChanged");
    }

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
                            onFocusChanged.accept(false);
                        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                            onFocusChanged.accept(true);
                        }
                    })
                    .build();
        }
        int res = audioManager.requestAudioFocus(focusRequest);
        return res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    public synchronized void abandonFocus() {
        if (audioManager != null && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest);
        }
    }
}
