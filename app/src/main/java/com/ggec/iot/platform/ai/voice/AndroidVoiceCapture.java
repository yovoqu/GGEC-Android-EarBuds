package com.ggec.iot.platform.ai.voice;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android 标准语音通话采集器：使用 {@link MediaRecorder.AudioSource#VOICE_COMMUNICATION}
 * 与硬件/系统 {@link AcousticEchoCanceler} 采集 PCM16 单声道音频流。
 *
 * <p>严格单一职责：只负责打开录音、按硬件支持的最佳采样率读取 PCM16 帧并回调真实采样率；
 * 不触碰 {@link android.media.AudioManager}、不调用 SCO API、不绑定固定输入设备——
 * 蓝牙耳机与手机内置麦之间的输入切换完全由 {@link AndroidAudioRouter} 通过系统通信路由统一驱动。</p>
 */
public final class AndroidVoiceCapture implements AiAudioCapture {

    private static final String TAG = "AndroidVoiceCapture";
    private static final int[] CANDIDATE_RATES_HZ = {16_000, 48_000, 8_000};
    private static final int FRAME_MS = 20;
    private static final long STOP_JOIN_MILLIS = 400L;
    private static final long RELEASE_WAIT_EXTRA_MILLIS = 600L;

    private final Context context;
    private final Object lock = new Object();

    private volatile boolean running;
    @Nullable
    private AudioRecord activeRecord;
    @Nullable
    private Thread readerThread;
    @Nullable
    private Thread releasingThread;

    public AndroidVoiceCapture(@NonNull Context context) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
    }

    @Override
    public void start(@NonNull Listener listener) {
        Objects.requireNonNull(listener, "listener");
        stop();

        if (!awaitPreviousHardwareRelease()) {
            AppLog.w(TAG, "Previous AudioRecord reader thread did not finish releasing hardware in time");
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_RECORD_RELEASE_TIMEOUT", TAG,
                    "Previous AudioRecord hardware release timed out", true, null);
            listener.onFailure(AiFailureKind.UNKNOWN, "AudioRecord hardware busy");
            return;
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            listener.onFailure(AiFailureKind.PERMISSION, "RECORD_AUDIO permission not granted");
            return;
        }

        AudioRecord created = null;
        int chosenRate = 0;

        try {
            for (int rate : CANDIDATE_RATES_HZ) {
                AudioRecord candidate = tryOpenRecord(rate);
                if (candidate != null) {
                    created = candidate;
                    chosenRate = rate;
                    break;
                }
            }
        } catch (SecurityException denied) {
            AppLog.w(TAG, "AudioRecord open denied by permission", denied);
            listener.onFailure(AiFailureKind.PERMISSION, detailOf(denied));
            return;
        } catch (RuntimeException broken) {
            AppLog.w(TAG, "AudioRecord open failed", broken);
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_RECORD_OPEN_FAILED", TAG,
                    "AudioRecord open failed: " + detailOf(broken), true, broken);
            listener.onFailure(AiFailureKind.UNKNOWN, detailOf(broken));
            return;
        }

        if (created == null) {
            AppLog.w(TAG, "AudioRecord initialization failed for all candidate rates");
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_RECORD_INIT_FAILED", TAG,
                    "AudioRecord initialization failed", true, null);
            listener.onFailure(AiFailureKind.UNKNOWN, "AudioRecord initialization failed");
            return;
        }

        final AudioRecord recorder = created;
        final int actualRateHz = chosenRate;

        synchronized (lock) {
            this.activeRecord = recorder;
            this.running = true;
            Thread worker = new Thread(
                    () -> readLoop(recorder, actualRateHz, listener),
                    "ai-voice-capture");
            worker.setDaemon(true);
            this.readerThread = worker;
            this.releasingThread = worker;
            worker.start();
        }
    }

    @Override
    public void stop() {
        AudioRecord toStop;
        Thread toJoin;
        synchronized (lock) {
            running = false;
            toStop = activeRecord;
            activeRecord = null;
            toJoin = readerThread;
            readerThread = null;
        }
        if (toStop != null) {
            try {
                if (toStop.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    toStop.stop();
                }
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "AudioRecord.stop failed during stop()", ex);
            }
        }
        if (toJoin != null && toJoin != Thread.currentThread()) {
            try {
                toJoin.join(STOP_JOIN_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean awaitPreviousHardwareRelease() {
        Thread pending;
        synchronized (lock) {
            pending = releasingThread;
        }
        if (pending == null || pending == Thread.currentThread() || !pending.isAlive()) {
            return true;
        }
        try {
            pending.join(RELEASE_WAIT_EXTRA_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        return !pending.isAlive();
    }

    private void readLoop(
            @NonNull AudioRecord recorder,
            int sampleRateHz,
            @NonNull Listener listener) {
        AcousticEchoCanceler aec = null;
        NoiseSuppressor ns = null;
        AutomaticGainControl agc = null;
        AtomicBoolean failureSent = new AtomicBoolean();
        try {
            int sessionId = recorder.getAudioSessionId();
            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    aec = AcousticEchoCanceler.create(sessionId);
                    if (aec != null) {
                        aec.setEnabled(true);
                    }
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to attach AcousticEchoCanceler", ex);
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                try {
                    ns = NoiseSuppressor.create(sessionId);
                    if (ns != null) {
                        ns.setEnabled(true);
                    }
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to attach NoiseSuppressor", ex);
                }
            }
            if (AutomaticGainControl.isAvailable()) {
                try {
                    agc = AutomaticGainControl.create(sessionId);
                    if (agc != null) {
                        agc.setEnabled(true);
                    }
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to attach AutomaticGainControl", ex);
                }
            }

            recorder.startRecording();
            int frameBytes = Math.max(2, (sampleRateHz * FRAME_MS / 1_000) * 2);
            byte[] buffer = new byte[frameBytes];
            while (running) {
                int read = recorder.read(buffer, 0, buffer.length);
                if (!running) {
                    break;
                }
                if (read > 0) {
                    int evenBytes = read & ~1;
                    if (evenBytes >= 2) {
                        byte[] frame = evenBytes == buffer.length
                                ? buffer.clone()
                                : Arrays.copyOf(buffer, evenBytes);
                        listener.onPcm(frame, sampleRateHz);
                    }
                } else if (read < 0 && running && failureSent.compareAndSet(false, true)) {
                    AppLog.w(TAG, "AudioRecord.read error=" + read);
                    listener.onFailure(AiFailureKind.UNKNOWN, "AudioRecord read error: " + read);
                    break;
                }
            }
        } catch (SecurityException denied) {
            AppLog.w(TAG, "AudioRecord readLoop SecurityException", denied);
            if (running && failureSent.compareAndSet(false, true)) {
                listener.onFailure(AiFailureKind.PERMISSION, detailOf(denied));
            }
        } catch (RuntimeException broken) {
            AppLog.w(TAG, "AudioRecord readLoop RuntimeException", broken);
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_RECORD_READ_FAILED", TAG,
                    "AudioRecord read failed: " + detailOf(broken), true, broken);
            if (running && failureSent.compareAndSet(false, true)) {
                listener.onFailure(AiFailureKind.UNKNOWN, detailOf(broken));
            }
        } finally {
            if (aec != null) {
                try {
                    aec.release();
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to release AcousticEchoCanceler", ex);
                }
            }
            if (ns != null) {
                try {
                    ns.release();
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to release NoiseSuppressor", ex);
                }
            }
            if (agc != null) {
                try {
                    agc.release();
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Failed to release AutomaticGainControl", ex);
                }
            }
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop();
                }
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "Failed to stop AudioRecord in finally", ex);
            }
            try {
                recorder.release();
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "Failed to release AudioRecord in finally", ex);
            }
            synchronized (lock) {
                if (activeRecord == recorder) {
                    activeRecord = null;
                }
                if (readerThread == Thread.currentThread()) {
                    readerThread = null;
                }
                if (releasingThread == Thread.currentThread()) {
                    releasingThread = null;
                }
            }
        }
    }

    @Nullable
    private AudioRecord tryOpenRecord(int sampleRateHz) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        int minBytes = AudioRecord.getMinBufferSize(
                sampleRateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBytes <= 0) {
            return null;
        }
        int frameBytes = Math.max(2, (sampleRateHz * FRAME_MS / 1_000) * 2);
        int bufferBytes = Math.max(minBytes * 2, frameBytes * 4);
        AudioRecord record = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes);
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            return null;
        }
        return record;
    }

    @NonNull
    private static String detailOf(@NonNull Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName()
                : message;
    }
}
