package com.yovo.biz_agent.internal.android.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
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
 *   <li>仅在蓝牙设备确实已连接且具备授权时叠加 {@code connectedDevice}；</li>
 *   <li>仅在本地麦克风采集且具备录音授权时叠加 {@code microphone}；</li>
 *   <li>服务已在运行且无需升级 FGS 类型时，直接通过 {@link NotificationManager#notify} 更新通知。</li>
 * </ul>
 */
public final class AgentForegroundService extends Service {

    private static final String TAG = "AgentForegroundService";
    private static final String CHANNEL_ID = "yo_agent_runtime_channel";
    private static final int NOTIFICATION_ID = 41_901;
    private static final String EXTRA_STATUS = "status_summary";
    private static final String EXTRA_USES_MIC = "uses_local_mic";

    private static final AgentLogAdapter LOG = new AgentLogAdapter();

    private static volatile boolean running;
    private static volatile boolean activeUsesMic;
    @Nullable
    private static volatile Runnable onDestroyedCallback;

    public static void setOnDestroyedCallback(@Nullable Runnable callback) {
        onDestroyedCallback = callback;
    }

    public static void startOrUpdate(
            @NonNull Context context,
            @NonNull String statusSummary,
            boolean usesLocalMicrophone) {
        Context appContext = context.getApplicationContext();
        if (running && (!usesLocalMicrophone || activeUsesMic)) {
            NotificationManager nm = appContext.getSystemService(NotificationManager.class);
            if (nm != null) {
                ensureChannel(nm);
                nm.notify(NOTIFICATION_ID, buildNotification(appContext, statusSummary));
                return;
            }
        }
        Intent intent = new Intent(appContext, AgentForegroundService.class);
        intent.putExtra(EXTRA_STATUS, statusSummary);
        intent.putExtra(EXTRA_USES_MIC, usesLocalMicrophone);
        try {
            ContextCompat.startForegroundService(appContext, intent);
        } catch (RuntimeException ex) {
            LOG.w(TAG, "startForegroundService rejected by OS: " + ex.getClass().getSimpleName()
                    + " - " + ex.getMessage());
        }
    }

    public static void stop(@NonNull Context context) {
        running = false;
        activeUsesMic = false;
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
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            ensureChannel(nm);
        }
        Notification notification = buildNotification(this, summary != null ? summary : "AI Agent Active");

        int fgsType = resolvePermittedServiceTypes(usesMic);
        try {
            startForeground(NOTIFICATION_ID, notification, fgsType);
            running = true;
            activeUsesMic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    && (fgsType & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0;
        } catch (RuntimeException primaryEx) {
            LOG.w(TAG, "startForeground failed for type=" + fgsType + ", falling back to MEDIA_PLAYBACK: "
                    + primaryEx.getMessage());
            try {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                running = true;
                activeUsesMic = false;
            } catch (RuntimeException fallbackEx) {
                LOG.e(TAG, "startForeground fallback failed", fallbackEx);
                running = false;
                activeUsesMic = false;
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        activeUsesMic = false;
        Runnable cb = onDestroyedCallback;
        if (cb != null) {
            cb.run();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private int resolvePermittedServiceTypes(boolean usesLocalMicrophone) {
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        if (hasBluetoothConnectPermission() && hasConnectedBluetoothDevice()) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && usesLocalMicrophone && hasRecordAudioPermission()) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        return type;
    }

    private boolean hasConnectedBluetoothDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        try {
            BluetoothManager bm = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                return false;
            }
            if (adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothAdapter.STATE_CONNECTED
                    || adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && adapter.getProfileConnectionState(BluetoothProfile.LE_AUDIO) == BluetoothAdapter.STATE_CONNECTED) {
                return true;
            }
            return false;
        } catch (SecurityException ex) {
            LOG.w(TAG, "Bluetooth state query denied: " + ex.getMessage());
            return false;
        } catch (RuntimeException ex) {
            LOG.w(TAG, "Bluetooth state query failed: " + ex.getMessage());
            return false;
        }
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

    @NonNull
    private static Notification buildNotification(@NonNull Context context, @NonNull String summary) {
        return new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("AI Agent")
                .setContentText(summary)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private static void ensureChannel(@NonNull NotificationManager nm) {
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "AI Agent Runtime", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }
}
