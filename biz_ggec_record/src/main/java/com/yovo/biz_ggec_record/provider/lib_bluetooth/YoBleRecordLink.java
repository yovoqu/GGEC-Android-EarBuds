package com.yovo.biz_ggec_record.provider.lib_bluetooth;

import android.content.Context;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleConfig;
import com.yovo.lib_bluetooth.model.ble.BleConnectionConfig;
import com.yovo.lib_bluetooth.model.ble.BleConnectionObserver;
import com.yovo.lib_bluetooth.model.ble.BleConnectionPriority;
import com.yovo.lib_bluetooth.model.ble.BleConnectionSnapshot;
import com.yovo.lib_bluetooth.model.ble.BleConnectionState;
import com.yovo.lib_bluetooth.model.ble.BleDeviceId;
import com.yovo.lib_bluetooth.model.ble.BleFailure;
import com.yovo.lib_bluetooth.model.ble.BleGattCharacteristicInfo;
import com.yovo.lib_bluetooth.model.ble.BleGattDatabaseSnapshot;
import com.yovo.lib_bluetooth.model.ble.BleGattObserver;
import com.yovo.lib_bluetooth.model.ble.BleGattServiceInfo;
import com.yovo.lib_bluetooth.model.ble.BleGattTarget;
import com.yovo.lib_bluetooth.model.ble.BleNotificationObserver;
import com.yovo.lib_bluetooth.model.ble.BleNotificationSetupMode;
import com.yovo.lib_bluetooth.model.ble.BleOperationHandle;
import com.yovo.lib_bluetooth.model.ble.BlePhyConfig;
import com.yovo.lib_bluetooth.model.ble.BleWriteType;
import com.yovo.lib_bluetooth.model.common.Result;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Record 音视频 BLE 链路适配。
 * UUID 与 GATT 细节只允许出现在本包；会话层只拿到字节流与就绪状态。
 * <p>
 * 连接后由 {@link BleConnectionConfig} 协商 HIGH priority / MTU 517 / 2M PHY 并自动服务发现；
 * 就绪后<strong>串行</strong>订阅视频 TX、音频 TX，全部完成才 {@link Listener#onReady()}。
 */
public final class YoBleRecordLink {

    private static final String TAG = "YoBleRecordLink";

    public static final UUID SERVICE_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5450");
    public static final UUID RX_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5401");
    public static final UUID VIDEO_TX_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5402");
    public static final UUID AUDIO_TX_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5403");
    public static final UUID CONTROL_TX_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5404");

    private static final BleGattTarget VIDEO_TX =
            BleGattTarget.characteristic(SERVICE_UUID, VIDEO_TX_UUID);
    private static final BleGattTarget AUDIO_TX =
            BleGattTarget.characteristic(SERVICE_UUID, AUDIO_TX_UUID);
    private static final BleGattTarget CONTROL_TX =
            BleGattTarget.characteristic(SERVICE_UUID, CONTROL_TX_UUID);
    private static final BleGattTarget RX =
            BleGattTarget.characteristic(SERVICE_UUID, RX_UUID);

    /** Ambiq 部分固件缺 CCCD 时仍可本地开 notify；有 CCCD 时行为与 DEFAULT 一致。 */
    private static final BleNotificationSetupMode TX_SETUP = BleNotificationSetupMode.COMPAT;

    private static final BleConnectionConfig CONNECTION = BleConnectionConfig.builder()
            .autoConnect(false)
            .requestMtu(517)
            .preferredPhy(BlePhyConfig.le2m())
            .preferredConnectionPriority(BleConnectionPriority.HIGH)
            .autoDiscoverServices(true)
            .maxRetryCount(3)
            .retryInitialDelayMillis(1_000L)
            .retryMaxDelayMillis(15_000L)
            .build();

    public interface Listener {
        void onConnected();

        void onReady();

        void onDisconnected();

        void onFailed(@NonNull String message);

        void onVideoBytes(@NonNull byte[] payload);

        void onAudioBytes(@NonNull byte[] payload);

        void onControlText(@NonNull String text);
    }

    private final YoBleClient client;
    private final Object lock = new Object();
    private final AtomicLong videoRxBytes = new AtomicLong();
    private final AtomicLong audioRxBytes = new AtomicLong();

    private int generation;
    @Nullable
    private BleDeviceId deviceId;
    @Nullable
    private BleOperationHandle connection;
    @Nullable
    private BleOperationHandle videoSubscription;
    @Nullable
    private BleOperationHandle audioSubscription;
    @Nullable
    private BleOperationHandle controlSubscription;
    private boolean controlSubscribeAttempted;
    private boolean ready;
    private boolean released;
    private boolean videoSubscribed;
    private boolean audioSubscribed;
    private boolean videoSubscribeAttempted;
    private boolean audioSubscribeAttempted;
    @Nullable
    private String videoSubscribeError;
    @Nullable
    private String audioSubscribeError;
    @Nullable
    private volatile Listener listener;

    public YoBleRecordLink(@NonNull YoBleClient client) {
        this.client = client;
    }

    @NonNull
    public static YoBleRecordLink open(@NonNull Context context) {
        Context application = context.getApplicationContext();
        Context target = application == null ? context : application;
        BleConfig config = BleConfig.builder().callbackOnMainThread(false).build();
        return new YoBleRecordLink(YoBluetoothSDK.ble(target, config));
    }

    @NonNull
    public YoBleClient bleClient() {
        return client;
    }

    public long videoRxBytes() {
        return videoRxBytes.get();
    }

    public long audioRxBytes() {
        return audioRxBytes.get();
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void connect(@NonNull String macAddress) {
        if (!BleDeviceId.isValid(macAddress)) {
            notifyFailed("无效的设备地址: " + macAddress);
            return;
        }
        Retired retired;
        int currentGeneration;
        BleDeviceId target = new BleDeviceId(macAddress);
        synchronized (lock) {
            if (released) {
                notifyFailed("Record 蓝牙链路已释放");
                return;
            }
            retired = retireLocked();
            currentGeneration = generation;
            deviceId = target;
            videoRxBytes.set(0L);
            audioRxBytes.set(0L);
        }
        retired.cancel(client);
        BleOperationHandle handle = client.connect(
                target, CONNECTION, new ConnectionWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            connection = handle;
        }
    }

    public void disconnect() {
        Retired retired;
        synchronized (lock) {
            retired = retireLocked();
        }
        retired.cancel(client);
        Listener current = listener;
        if (current != null) {
            current.onDisconnected();
        }
    }

    public boolean isReady() {
        synchronized (lock) {
            return ready && !released;
        }
    }

    public void writeRxText(@NonNull String text) {
        BleDeviceId target;
        int currentGeneration;
        synchronized (lock) {
            if (!ready || deviceId == null || released) {
                return;
            }
            target = deviceId;
            currentGeneration = generation;
        }
        byte[] payload = text.getBytes(StandardCharsets.US_ASCII);
        if (payload.length == 0) {
            return;
        }
        client.write(target, RX, payload, BleWriteType.WITH_RESPONSE, new BleGattObserver() {
            @Override
            public void onFailed(@NonNull BleFailure failure) {
                if (isCurrent(currentGeneration)) {
                    notifyFailed("RX 写入失败: " + failure.message());
                }
            }
        });
    }

    public void close() {
        synchronized (lock) {
            if (released) {
                return;
            }
            released = true;
        }
        disconnect();
        client.release();
    }

    private void beginSubscriptions(int currentGeneration) {
        BleDeviceId target;
        synchronized (lock) {
            if (currentGeneration != generation || deviceId == null || released) {
                return;
            }
            if (videoSubscribeAttempted || audioSubscribeAttempted) {
                return;
            }
            target = deviceId;
            videoSubscribeAttempted = true;
            videoSubscribeError = null;
            audioSubscribeError = null;
        }
        String precheck = precheckAmbiqGatt(target);
        if (precheck != null) {
            markNotReady(currentGeneration, precheck);
            return;
        }
        subscribeVideo(currentGeneration, target);
    }

    /**
     * 就绪后先核对 Ambiq 服务/TX 是否在已发现 GATT 里，避免笼统的“订阅失败”。
     *
     * @return 失败原因；通过返回 null
     */
    @Nullable
    private String precheckAmbiqGatt(@NonNull BleDeviceId target) {
        Result<BleGattDatabaseSnapshot> result = client.getServices(target);
        if (!result.isSuccess() || result.getValue() == null) {
            String detail = result.getFailure() == null ? "无 GATT 快照" : result.getFailure().message();
            RecordLog.w(TAG, "getServices failed: " + detail);
            return "GATT 服务未就绪: " + detail;
        }
        BleGattDatabaseSnapshot database = result.getValue();
        RecordLog.i(TAG, summarizeGatt(database));
        BleGattServiceInfo service = database.findService(SERVICE_UUID);
        if (service == null) {
            return "设备 GATT 中未找到 Ambiq 服务 " + shortUuid(SERVICE_UUID)
                    + "。已发现: " + listServiceUuids(database)
                    + "。请确认连接的是眼镜/录像设备（广播名常含 dabaicai）";
        }
        boolean hasVideo = service.findCharacteristic(VIDEO_TX_UUID) != null;
        boolean hasAudio = service.findCharacteristic(AUDIO_TX_UUID) != null;
        if (!hasVideo && !hasAudio) {
            return "Ambiq 服务存在，但未找到视频/音频 TX 特征。chars="
                    + listCharacteristicUuids(service);
        }
        return null;
    }

    private void subscribeVideo(int currentGeneration, @NonNull BleDeviceId target) {
        BleOperationHandle handle = client.subscribe(
                target, VIDEO_TX, TX_SETUP,
                new NotifyWatcher(currentGeneration, true));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            videoSubscription = handle;
        }
    }

    private void subscribeAudio(int currentGeneration, @NonNull BleDeviceId target) {
        synchronized (lock) {
            if (currentGeneration != generation || released || audioSubscribeAttempted) {
                return;
            }
            audioSubscribeAttempted = true;
        }
        BleOperationHandle handle = client.subscribe(
                target, AUDIO_TX, TX_SETUP,
                new NotifyWatcher(currentGeneration, false));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            audioSubscription = handle;
        }
    }

    private void onSubscribeFinished(int currentGeneration,
                                     boolean videoChannel,
                                     boolean success,
                                     @Nullable String errorDetail) {
        BleDeviceId target;
        boolean shouldSubscribeAudio = false;
        boolean shouldMarkReady = false;
        boolean shouldFail = false;
        String failMessage = null;
        synchronized (lock) {
            if (currentGeneration != generation || released) {
                return;
            }
            if (videoChannel) {
                videoSubscribed = success;
                if (!success) {
                    videoSubscribeError = errorDetail;
                }
                if (!audioSubscribeAttempted) {
                    shouldSubscribeAudio = true;
                    target = deviceId;
                } else {
                    target = deviceId;
                    shouldMarkReady = videoSubscribed || audioSubscribed;
                    shouldFail = !shouldMarkReady;
                }
            } else {
                audioSubscribed = success;
                if (!success) {
                    audioSubscribeError = errorDetail;
                }
                target = deviceId;
                shouldMarkReady = videoSubscribed || audioSubscribed;
                shouldFail = !shouldMarkReady;
            }
            if (shouldFail) {
                failMessage = buildSubscribeFailureMessageLocked();
            }
        }
        if (shouldSubscribeAudio && target != null) {
            subscribeAudio(currentGeneration, target);
            return;
        }
        if (shouldFail) {
            markNotReady(currentGeneration, failMessage != null
                    ? failMessage
                    : "未找到可用的视频/音频 TX 特征或订阅失败");
            return;
        }
        if (shouldMarkReady) {
            markReady(currentGeneration);
        }
    }

    @NonNull
    private String buildSubscribeFailureMessageLocked() {
        StringBuilder sb = new StringBuilder("视频/音频 TX 订阅失败");
        if (videoSubscribeError != null) {
            sb.append("; video=").append(videoSubscribeError);
        }
        if (audioSubscribeError != null) {
            sb.append("; audio=").append(audioSubscribeError);
        }
        return sb.toString();
    }

    @NonNull
    private static String summarizeGatt(@NonNull BleGattDatabaseSnapshot database) {
        StringBuilder sb = new StringBuilder("GATT services=");
        sb.append(database.services().size());
        for (BleGattServiceInfo service : database.services()) {
            sb.append("\n  ").append(service.uuid())
                    .append(" primary=").append(service.isPrimary())
                    .append(" chars=");
            List<String> chars = new ArrayList<>();
            for (BleGattCharacteristicInfo c : service.characteristics()) {
                chars.add(shortUuid(c.uuid()));
            }
            sb.append(chars);
        }
        return sb.toString();
    }

    @NonNull
    private static String listServiceUuids(@NonNull BleGattDatabaseSnapshot database) {
        List<String> ids = new ArrayList<>();
        for (BleGattServiceInfo service : database.services()) {
            ids.add(shortUuid(service.uuid()));
        }
        return ids.isEmpty() ? "(无)" : ids.toString();
    }

    @NonNull
    private static String listCharacteristicUuids(@NonNull BleGattServiceInfo service) {
        List<String> ids = new ArrayList<>();
        for (BleGattCharacteristicInfo c : service.characteristics()) {
            ids.add(shortUuid(c.uuid()));
        }
        return ids.isEmpty() ? "(无)" : ids.toString();
    }

    @NonNull
    private static String shortUuid(@NonNull UUID uuid) {
        String s = uuid.toString().toLowerCase(Locale.US);
        if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb") && s.length() >= 8) {
            return "0x" + s.substring(4, 8);
        }
        if (s.length() >= 8) {
            return s.substring(0, 8);
        }
        return s;
    }

    private void markReady(int currentGeneration) {
        synchronized (lock) {
            if (currentGeneration != generation || deviceId == null || released) {
                return;
            }
            ready = true;
        }
        Listener current = listener;
        if (current != null) {
            current.onReady();
        }
        subscribeControlBestEffort(currentGeneration);
    }

    /** 不影响 READY：缺特征或订阅失败仅记录日志。 */
    private void subscribeControlBestEffort(int currentGeneration) {
        BleDeviceId target;
        synchronized (lock) {
            if (currentGeneration != generation || deviceId == null || released
                    || controlSubscribeAttempted) {
                return;
            }
            controlSubscribeAttempted = true;
            target = deviceId;
        }
        Result<BleGattDatabaseSnapshot> result = client.getServices(target);
        if (!result.isSuccess() || result.getValue() == null) {
            RecordLog.w(TAG, "Control TX: GATT 不可用，跳过订阅");
            return;
        }
        BleGattServiceInfo service = result.getValue().findService(SERVICE_UUID);
        if (service == null || service.findCharacteristic(CONTROL_TX_UUID) == null) {
            RecordLog.i(TAG, "Control TX 特征不存在，跳过订阅");
            return;
        }
        BleOperationHandle handle = client.subscribe(
                target, CONTROL_TX, TX_SETUP,
                new ControlNotifyWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            controlSubscription = handle;
        }
    }

    private void markNotReady(int currentGeneration, @Nullable String error) {
        BleOperationHandle videoHandle;
        BleOperationHandle audioHandle;
        BleOperationHandle controlHandle;
        boolean wasReady;
        synchronized (lock) {
            if (currentGeneration != generation) {
                return;
            }
            wasReady = ready;
            ready = false;
            videoHandle = videoSubscription;
            audioHandle = audioSubscription;
            controlHandle = controlSubscription;
            videoSubscription = null;
            audioSubscription = null;
            controlSubscription = null;
            videoSubscribed = false;
            audioSubscribed = false;
            videoSubscribeAttempted = false;
            audioSubscribeAttempted = false;
            controlSubscribeAttempted = false;
            videoSubscribeError = null;
            audioSubscribeError = null;
        }
        if (videoHandle != null) {
            videoHandle.cancel();
        }
        if (audioHandle != null) {
            audioHandle.cancel();
        }
        if (controlHandle != null) {
            controlHandle.cancel();
        }
        if (error != null) {
            notifyFailed(error);
        } else if (wasReady) {
            Listener current = listener;
            if (current != null) {
                current.onDisconnected();
            }
        }
    }

    private void notifyFailed(@NonNull String message) {
        Listener current = listener;
        if (current != null) {
            current.onFailed(message);
        }
    }

    private boolean isCurrent(int currentGeneration) {
        synchronized (lock) {
            return currentGeneration == generation && !released;
        }
    }

    @NonNull
    private Retired retireLocked() {
        generation++;
        ready = false;
        videoSubscribed = false;
        audioSubscribed = false;
        videoSubscribeAttempted = false;
        audioSubscribeAttempted = false;
        videoSubscribeError = null;
        audioSubscribeError = null;
        Retired retired = new Retired(deviceId, connection, videoSubscription, audioSubscription,
                controlSubscription);
        deviceId = null;
        connection = null;
        videoSubscription = null;
        audioSubscription = null;
        controlSubscription = null;
        controlSubscribeAttempted = false;
        return retired;
    }

    private final class ConnectionWatcher implements BleConnectionObserver {
        private final int currentGeneration;

        private ConnectionWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onConnectionStateChanged(@NonNull BleConnectionSnapshot snapshot) {
            if (!isCurrent(currentGeneration)) {
                return;
            }
            if (snapshot.isReady()) {
                Listener current = listener;
                if (current != null) {
                    current.onConnected();
                }
                beginSubscriptions(currentGeneration);
                return;
            }
            BleConnectionState state = snapshot.state();
            if (state == BleConnectionState.DISCONNECTED
                    || state == BleConnectionState.DISCONNECTING
                    || state == BleConnectionState.FAILED
                    || state == BleConnectionState.IDLE) {
                markNotReady(currentGeneration, null);
            }
        }

        @Override
        public void onConnectionFailed(@NonNull BleFailure failure) {
            markNotReady(currentGeneration, failure.message());
        }
    }

    private final class ControlNotifyWatcher implements BleNotificationObserver {
        private final int currentGeneration;

        private ControlNotifyWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onNotificationEnabled(@NonNull BleDeviceId deviceId, @NonNull BleGattTarget target) {
            RecordLog.i(TAG, "Control TX notify enabled");
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId deviceId,
                                              @NonNull BleGattTarget target,
                                              @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            String text = new String(value, StandardCharsets.US_ASCII).trim();
            if (text.isEmpty()) {
                return;
            }
            Listener current = listener;
            if (current != null) {
                current.onControlText(text);
            }
        }

        @Override
        public void onNotificationFailed(@NonNull BleFailure failure) {
            RecordLog.w(TAG, "Control TX subscribe failed: "
                    + failure.errorCode() + ": " + failure.message());
        }
    }

    private final class NotifyWatcher implements BleNotificationObserver {
        private final int currentGeneration;
        private final boolean videoChannel;

        private NotifyWatcher(int currentGeneration, boolean videoChannel) {
            this.currentGeneration = currentGeneration;
            this.videoChannel = videoChannel;
        }

        @Override
        public void onNotificationEnabled(@NonNull BleDeviceId deviceId, @NonNull BleGattTarget target) {
            onSubscribeFinished(currentGeneration, videoChannel, true, null);
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId deviceId,
                                            @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            Listener current = listener;
            if (current == null) {
                return;
            }
            if (videoChannel) {
                videoRxBytes.addAndGet(value.length);
                current.onVideoBytes(value);
            } else {
                audioRxBytes.addAndGet(value.length);
                current.onAudioBytes(value);
            }
        }

        @Override
        public void onNotificationFailed(@NonNull BleFailure failure) {
            String detail = failure.errorCode() + ": " + failure.message();
            RecordLog.w(TAG, (videoChannel ? "video" : "audio") + " TX subscribe failed: " + detail);
            // 缺特征时仍尝试另一路；两路都失败才整体失败。
            onSubscribeFinished(currentGeneration, videoChannel, false, detail);
        }
    }

    private static final class Retired {
        @Nullable
        private final BleDeviceId deviceId;
        @Nullable
        private final BleOperationHandle connection;
        @Nullable
        private final BleOperationHandle videoSubscription;
        @Nullable
        private final BleOperationHandle audioSubscription;
        @Nullable
        private final BleOperationHandle controlSubscription;

        private Retired(@Nullable BleDeviceId deviceId,
                        @Nullable BleOperationHandle connection,
                        @Nullable BleOperationHandle videoSubscription,
                        @Nullable BleOperationHandle audioSubscription,
                        @Nullable BleOperationHandle controlSubscription) {
            this.deviceId = deviceId;
            this.connection = connection;
            this.videoSubscription = videoSubscription;
            this.audioSubscription = audioSubscription;
            this.controlSubscription = controlSubscription;
        }

        private void cancel(@NonNull YoBleClient client) {
            if (videoSubscription != null) {
                videoSubscription.cancel();
            }
            if (audioSubscription != null) {
                audioSubscription.cancel();
            }
            if (controlSubscription != null) {
                controlSubscription.cancel();
            }
            if (connection != null) {
                connection.cancel();
            }
            if (deviceId != null) {
                client.disconnect(deviceId);
            }
        }
    }
}
