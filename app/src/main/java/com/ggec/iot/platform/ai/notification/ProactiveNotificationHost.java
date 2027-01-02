package com.ggec.iot.platform.ai.notification;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AiProactiveNotification;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.port.ProactiveNotificationPort;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.ggec.iot.ui.ai.call.AiCallActivity;

import java.util.Objects;

/**
 * Android 主动陪伴系统通知宿主：
 * <ul>
 *   <li>注册 {@value #CHANNEL_PROACTIVE_NORMAL}（默认优先级）与 {@value #CHANNEL_PROACTIVE_URGENT}（高优先级安全提醒）双通道；</li>
 *   <li>Android 13+ 严格校验 {@link Manifest.permission#POST_NOTIFICATIONS}，无权限时静默跳过绝不抛出 {@link SecurityException}；</li>
 *   <li>点击通知通过 {@link AiCallActivity#intentFromDevice(Context)} 拉起或接管 AI 通话页。</li>
 * </ul>
 */
public final class ProactiveNotificationHost implements ProactiveNotificationPort {

    private static final String TAG = "ProactiveNotificationHost";

    public static final String CHANNEL_PROACTIVE_NORMAL = "proactive_normal";
    public static final String CHANNEL_PROACTIVE_URGENT = "proactive_urgent";
    private static final int URGENT_THRESHOLD = 8;
    private static final int NOTIFICATION_ID_PREFIX = 0x5000_0000;
    private static final int NOTIFICATION_ID_MASK = 0x0FFF_FFFF;

    private final Context appContext;
    private volatile boolean channelsCreated;

    public ProactiveNotificationHost(@NonNull Context context) {
        this.appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        ensureChannelsCreated();
    }

    @Override
    public void showProactiveNotification(@NonNull AiProactiveNotification notification) {
        Objects.requireNonNull(notification, "notification");
        if (!canPostNotifications()) {
            return;
        }
        ensureChannelsCreated();

        boolean urgent = isUrgent(notification);
        String channelId = urgent ? CHANNEL_PROACTIVE_URGENT : CHANNEL_PROACTIVE_NORMAL;
        String title = appContext.getString(titleResForDomain(notification.domain()));
        String body = !notification.message().isBlank()
                ? notification.message()
                : notification.summary();
        if (body.isBlank()) {
            return;
        }

        int notificationId = NOTIFICATION_ID_PREFIX | (notification.eventId().hashCode() & NOTIFICATION_ID_MASK);
        Intent launchIntent = AiCallActivity.intentFromDevice(appContext);
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent contentIntent = PendingIntent.getActivity(
                appContext,
                notificationId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_lucide_ai)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setCategory(urgent ? NotificationCompat.CATEGORY_ALARM : NotificationCompat.CATEGORY_RECOMMENDATION)
                .setPriority(urgent ? NotificationCompat.PRIORITY_HIGH : NotificationCompat.PRIORITY_DEFAULT)
                .setWhen(notification.createdAtMs() > 0L ? notification.createdAtMs() : System.currentTimeMillis())
                .setShowWhen(true);

        try {
            NotificationManagerCompat.from(appContext).notify(notificationId, builder.build());
        } catch (SecurityException ex) {
            AppLog.w(TAG, "POST_NOTIFICATIONS denied while posting proactive notification", ex);
        }
    }

    static boolean isUrgent(@NonNull AiProactiveNotification notification) {
        return notification.domain() == AiCompanionPreferences.HelpDomain.SAFETY_ERROR
                || notification.urgency() >= URGENT_THRESHOLD;
    }

    @StringRes
    static int titleResForDomain(@NonNull AiCompanionPreferences.HelpDomain domain) {
        return switch (domain) {
            case SAFETY_ERROR -> R.string.ai_proactive_title_safety;
            case ENVIRONMENT_OBJECT -> R.string.ai_proactive_title_environment;
            case LIFE_EFFICIENCY -> R.string.ai_proactive_title_life;
            case EMOTIONAL_COMPANION -> R.string.ai_proactive_title_companion;
        };
    }

    private boolean canPostNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled();
    }

    private void ensureChannelsCreated() {
        if (channelsCreated) {
            return;
        }
        NotificationManager manager = appContext.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel normal = new NotificationChannel(
                CHANNEL_PROACTIVE_NORMAL,
                appContext.getString(R.string.ai_proactive_channel_normal_name),
                NotificationManager.IMPORTANCE_DEFAULT);
        normal.setDescription(appContext.getString(R.string.ai_proactive_channel_normal_desc));

        NotificationChannel urgent = new NotificationChannel(
                CHANNEL_PROACTIVE_URGENT,
                appContext.getString(R.string.ai_proactive_channel_urgent_name),
                NotificationManager.IMPORTANCE_HIGH);
        urgent.setDescription(appContext.getString(R.string.ai_proactive_channel_urgent_desc));

        manager.createNotificationChannel(normal);
        manager.createNotificationChannel(urgent);
        channelsCreated = true;
    }
}
