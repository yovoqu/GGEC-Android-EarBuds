package com.ggec.iot.debug;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.ggec.iot.domain.diagnostics.AppLog;

/**
 * Debug-only ADB broadcast entry point to inject a 16kHz PCM16 WAV file directly into
 * the live Agent audio stream without playing audio through any speaker.
 *
 * <p>Usage: {@code adb shell am broadcast -n com.ggec.iot/.debug.DebugAudioInjectorReceiver
 * -a com.ggec.iot.debug.INJECT_AUDIO --es wav_path /sdcard/Download/test.wav [--es stream_id phone_mic]}</p>
 */
public final class DebugAudioInjectorReceiver extends BroadcastReceiver {

    public static final String ACTION_INJECT_AUDIO = "com.ggec.iot.debug.INJECT_AUDIO";
    public static final String EXTRA_WAV_PATH = "wav_path";
    public static final String EXTRA_STREAM_ID = "stream_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_INJECT_AUDIO.equals(intent.getAction())) {
            return;
        }
        String wavPath = intent.getStringExtra(EXTRA_WAV_PATH);
        if (wavPath == null || wavPath.isBlank()) {
            AppLog.w("DebugAudioInjector", "Missing wav_path extra");
            return;
        }
        String streamId = intent.getStringExtra(EXTRA_STREAM_ID);
        DebugMediaStreamHub.injectWavToActiveHub(
                wavPath.trim(),
                streamId != null && !streamId.isBlank() ? streamId.trim() : null);
    }
}
