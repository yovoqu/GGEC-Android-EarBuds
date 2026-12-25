package com.yovo.biz_agent.internal.android.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.yovo.biz_agent.internal.android.log.AgentLogAdapter;

/**
 * 通用多 Agent 前台保活服务（严格遵守 Android 14/15/16 FGS 类型与权限契约）：
 * <ul>
 *   <li>始终以 {@code mediaPlayback}（安装期普通权限，永不缺权）作为保底类型；</li>
 *   <li>按实际运行时授权动态叠加 {@code connectedDevice} 与 {@code microphone}，
 *       彻底杜绝 {@code ForegroundServiceDidNotStartInTimeException}。</li>
 * </ul>
 */
public final class AgentForegroundService extends Service {

    private static final String TAG = "AgentForegroundService";
    private static final String CHANNEL_ID = "yo_agent_runtime_channel";
    private static final int NOTIFICATION_ID = 41_901;
    private static final String EXTRA_STATUS = "status_summary";
    private static final String EXTRA_USES_MIC = "uses_local_mic";

    private static final AgentLogAdapter LOG = new AgentLogAdapter();

    public static void startOrUpdate(
            @NonNull Context context,
            @NonNull String statusSummary,
            boolean usesLocalMicrophone) {
        Intent intent = new Intent(context.getApplicationContext(), AgentForegroundService.class);
        intent.putExtra(EXTRA_STATUS, statusSummary);
        intent.putExtra(EXTRA_USES_MIC, usesLocalMicrophone);
        try {
            ContextCompat.startForegroundService(context.getApplicationContext(), intent);
        } catch (RuntimeException ex) {
            LOG.w(TAG, "startForegroundService rejected by OS: " + ex.getClass().getSimpleName()
                    + " - " + ex.getMessage());
        }
    }

    public static void stop(@NonNull Context context) {
        try {
            context.getApplicationContext().stopService(
                    new Intent(context.getApplicationContext(), AgentForegroundService.class));
        } catch (RuntimeException ex) {
            LOG.w(TAG, "stopService ignored: " + ex.getMessage());
        }
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String summary = intent != null && intent.hasExtra(EXTRA_STATUS)
                ? intent.getStringExtra(EXTRA_STATUS) : "AI Agent Active";
        boolean usesMic = intent != null && intent.getBooleanExtra(EXTRA_USES_MIC, false);
        ensureChannel();
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("AI Agent")
                .setContentText(summary != null ? summary : "AI Agent Active")
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int fgsType = resolvePermittedServiceTypes(usesMic);
            try {
                startForeground(NOTIFICATION_ID, notification, fgsType);
            } catch (RuntimeException primaryEx) {
                LOG.w(TAG, "startForeground failed for type=" + fgsType + ", falling back to MEDIA_PLAYBACK: "
                        + primaryEx.getMessage());
                try {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } catch (RuntimeException fallbackEx) {
                    LOG.e(TAG, "startForeground fallback failed", fallbackEx);
                    stopSelf();
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private int resolvePermittedServiceTypes(boolean usesLocalMicrophone) {
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        if (hasBluetoothConnectPermission()) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        }
        if (usesLocalMicrophone && hasRecordAudioPermission()) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        return type;
    }

    private boolean hasBluetoothConnectPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasRecordAudioPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void ensureChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "AI Agent Runtime", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }
}
