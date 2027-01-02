package com.yovo.biz_ggec_record.provider.lib_bluetooth;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.yovo.biz_ggec_record.internal.variant.RecordVariantBindings;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleBondState;
import com.yovo.lib_bluetooth.model.ble.BleConfig;
import com.yovo.lib_bluetooth.model.ble.BleConnectionConfig;
import com.yovo.lib_bluetooth.model.ble.BleConnectionObserver;
import com.yovo.lib_bluetooth.model.ble.BleConnectionPriority;
import com.yovo.lib_bluetooth.model.ble.BleConnectionSnapshot;
import com.yovo.lib_bluetooth.model.ble.BleConnectionState;
import com.yovo.lib_bluetooth.model.ble.BleDeviceId;
import com.yovo.lib_bluetooth.model.ble.BleDeviceSnapshot;
import com.yovo.lib_bluetooth.model.ble.BleErrorCode;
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
import com.yovo.lib_bluetooth.model.ble.BleTransferProgressObserver;
import com.yovo.lib_bluetooth.model.ble.BleValueObserver;
import com.yovo.lib_bluetooth.model.ble.BleWriteType;
import com.yovo.lib_bluetooth.model.common.Result;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Record 音视频 BLE 链路适配。
 * UUID 与 GATT 细节只允许出现在本包；会话层只拿到字节流与就绪状态。
 * <p>
 * 连接后由 {@link BleConnectionConfig} 协商 HIGH priority / 2M PHY 并自动服务发现；
 * 连接时不自动请求 MTU，改由 MTU 调试页手动请求。
 * 就绪后<strong>串行</strong>订阅视频 TX、音频 TX，全部完成才 {@link Listener#onReady()}。
 */
public final class YoBleRecordLink {

    private static final String TAG = "YoRecordBleLink";

    public static final UUID SERVICE_UUID =
            UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5450");
    public static final UUID CG01_SERVICE_UUID =
            UUID.fromString("04000400-0000-1000-8000-009078563412");
    public static final UUID BES_SERVICE_UUID =
            UUID.fromString("01000100-0000-1000-8000-009078563412");
    /** BES 服务的音视频流 NOTIFY 特征（控制走 02000200，音视频走这个 04000400）。 */
    public static final UUID BES_MEDIA_TX_UUID =
            UUID.fromString("04000400-0000-1000-8000-009278563412");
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
            // 连接时不自动请求 MTU：Builder 默认 requestMtu=512，必须显式 null 才跳过。
            // MTU 改由 MTU 调试页手动请求。
            .requestMtu(null)
            .preferredPhy(BlePhyConfig.le2m())
            .preferredConnectionPriority(BleConnectionPriority.HIGH)
            .autoDiscoverServices(true)
            .maxRetryCount(1)
            .retryInitialDelayMillis(1_000L)
            .retryMaxDelayMillis(5_000L)
            .build();

    public interface Listener {
        void onConnected();

        void onReady();

        void onDisconnected();

        void onFailed(@NonNull String message);

        void onVideoBytes(@NonNull byte[] payload);

        void onAudioBytes(@NonNull byte[] payload);

        void onControlText(@NonNull String text);

        default void onProtocolBytes(@NonNull byte[] payload) {
        }

        /** BES 音视频流特征(04000400) 的字节。 */
        default void onProtocolMediaBytes(@NonNull byte[] payload) {
        }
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
    @Nullable
    private BleOperationHandle protocolSubscription;
    @Nullable
    private BleOperationHandle protocolMediaSubscription;
    @Nullable
    private BleGattTarget protocolWriteTarget;
    private BleWriteType protocolWriteType = BleWriteType.WITH_RESPONSE;
    private boolean controlSubscribeAttempted;
    private boolean ready;
    private boolean released;
    private boolean videoSubscribed;
    private boolean audioSubscribed;
    private boolean videoSubscribeAttempted;
    private boolean audioSubscribeAttempted;
    private boolean staleBondRecoveryAttempted;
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
        BleConfig config = BleConfig.builder()
                .callbackOnMainThread(false)
                .allowHiddenApiBondRemoval(true)
                .build();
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
            staleBondRecoveryAttempted = false;
            videoRxBytes.set(0L);
            audioRxBytes.set(0L);
        }
        retired.cancel(client);
        startGattConnect(currentGeneration, target);
    }

    private boolean tryRecoverStaleBond(int currentGeneration, @NonNull BleFailure failure) {
        BleErrorCode code = failure.errorCode();
        boolean bondMismatch = code == BleErrorCode.AUTHENTICATION_FAILED
                || code == BleErrorCode.AUTHORIZATION_FAILED
                || code == BleErrorCode.ENCRYPTION_FAILED
                || code == BleErrorCode.GATT_ERROR_133;
        if (!bondMismatch) {
            return false;
        }
        BleDeviceId target;
        synchronized (lock) {
            if (currentGeneration != generation || released || deviceId == null || staleBondRecoveryAttempted) {
                return false;
            }
            target = deviceId;
            if (!isBonded(target)) {
                return false;
            }
            Result<BleConnectionSnapshot> snap = client.getConnectionSnapshot(target);
            if (snap != null && snap.isSuccess() && snap.getValue() != null
                    && snap.getValue().bondState() == BleBondState.BONDING) {
                return false;
            }
            staleBondRecoveryAttempted = true;
        }
        RecordLog.w(TAG, "Recovering stale BLE bond after " + code + ": " + target.value());
        Retired retired;
        int nextGeneration;
        synchronized (lock) {
            if (currentGeneration != generation || released) {
                return false;
            }
            retired = retireLocked();
            nextGeneration = generation;
            deviceId = target;
            staleBondRecoveryAttempted = true;
        }
        retired.cancel(client);
        Result<Void> removed = client.removeBond(target);
        if (removed.isSuccess()) {
            waitUnbondThenConnect(nextGeneration, target);
            return true;
        }
        RecordLog.w(TAG, "removeBond recovery failed: "
                + (removed.getFailure() != null ? removed.getFailure().message() : "unknown"));
        return false;
    }

    private void startGattConnect(int currentGeneration, @NonNull BleDeviceId target) {
        if (!isCurrent(currentGeneration)) {
            return;
        }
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

    private boolean isBonded(@NonNull BleDeviceId target) {
        Result<List<BleDeviceSnapshot>> bonded = client.getBondedDevices();
        if (!bonded.isSuccess() || bonded.getValue() == null) {
            return false;
        }
        for (BleDeviceSnapshot snapshot : bonded.getValue()) {
            if (snapshot.deviceId().equals(target)) {
                return true;
            }
        }
        return false;
    }

    private void waitUnbondThenConnect(int currentGeneration, @NonNull BleDeviceId target) {
        AtomicBoolean started = new AtomicBoolean(false);
        Handler handler = new Handler(Looper.getMainLooper());
        final BleOperationHandle[] bondHandle = new BleOperationHandle[1];
        Runnable proceed = () -> {
            if (!started.compareAndSet(false, true)) {
                return;
            }
            if (bondHandle[0] != null) {
                bondHandle[0].cancel();
            }
            startGattConnect(currentGeneration, target);
        };
        bondHandle[0] = client.observeBondState((deviceId1, previousState, currentState, rawReason) -> {
            if (deviceId1.equals(target) && currentState == BleBondState.NONE) {
                handler.removeCallbacks(proceed);
                proceed.run();
            }
        });
        handler.postDelayed(proceed, 600L);
    }

    public void disconnect() {
        disconnectInternal(true);
    }

    /** 断开并回收当前链路世代，不回调 {@link Listener#onDisconnected()}，避免调用方重复清理或覆盖失败原因。 */
    public void disconnectQuietly() {
        disconnectInternal(false);
    }

    private void disconnectInternal(boolean notifyListener) {
        Retired retired;
        synchronized (lock) {
            retired = retireLocked();
        }
        retired.cancel(client);
        if (notifyListener) {
            Listener current = listener;
            if (current != null) {
                current.onDisconnected();
            }
        }
    }

    public boolean isReady() {
        synchronized (lock) {
            return ready && !released;
        }
    }

    public boolean isProtocolLink() {
        synchronized (lock) {
            return protocolSubscription != null;
        }
    }

    /** 调试：连接后手动请求 MTU（ATT Exchange MTU）。 */
    public void requestMtu(int mtu) {
        BleDeviceId target;
        int currentGeneration;
        synchronized (lock) {
            if (deviceId == null || released) {
                return;
            }
            target = deviceId;
            currentGeneration = generation;
        }
        RecordLog.i(TAG, "requestMtu: requested=" + mtu);
        client.requestMtu(target, mtu, new BleValueObserver<Integer>() {
            @Override
            public void onSuccess(@NonNull Integer value) {
                if (isCurrent(currentGeneration)) {
                    RecordLog.i(TAG, "requestMtu: success actual=" + value);
                }
            }

            @Override
            public void onFailed(@NonNull BleFailure failure) {
                if (isCurrent(currentGeneration)) {
                    RecordLog.w(TAG, "requestMtu: failed " + failure.message());
                }
            }
        });
    }

    public void writeRxText(@NonNull String text) {        byte[] payload = text.getBytes(StandardCharsets.US_ASCII);
        if (payload.length == 0) {
            return;
        }
        writeBytes(payload);
    }

    public void writeBytes(@NonNull byte[] payload) {
        writeBytes(payload, null);
    }

    /**
     * 写入 BLE 字节；单次 GATT 写入失败仅通过 {@code onWriteError} 回调结算当前指令，
     * 不再直接触发整条 BLE 链路断连（真正的链路断开由连接状态监听统一上报）。
     */
    public void writeBytes(@NonNull byte[] payload, @Nullable Consumer<String> onWriteError) {
        if (payload.length == 0) {
            return;
        }
        BleDeviceId target;
        int currentGeneration;
        BleGattTarget writeTarget;
        BleWriteType writeType;
        synchronized (lock) {
            if (!ready || deviceId == null || released) {
                if (onWriteError != null) {
                    onWriteError.accept("BLE 链路未就绪");
                }
                return;
            }
            target = deviceId;
            currentGeneration = generation;
            writeTarget = protocolWriteTarget != null ? protocolWriteTarget : RX;
            writeType = protocolWriteTarget != null ? protocolWriteType : BleWriteType.WITH_RESPONSE;
        }
        if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
            RecordLog.i(TAG, "BLE TX [" + writeTarget.characteristicUuid()
                    + "] len=" + payload.length + " hex=" + toHex(payload));
        }
        int mtu = BleConnectionSnapshot.DEFAULT_ATT_MTU;
        Result<BleConnectionSnapshot> snap = client.getConnectionSnapshot(target);
        if (snap != null && snap.isSuccess() && snap.getValue() != null) {
            mtu = snap.getValue().mtu();
        }
        int maxChunk = Math.max(1, Math.min(mtu - 3, 512));
        if (payload.length > maxChunk) {
            RecordLog.i(TAG, "BLE TX split: len=" + payload.length + " maxChunk=" + maxChunk
                    + " mtu=" + mtu + " type=" + writeType);
            client.writeSplit(target, writeTarget, payload, writeType, null,
                    new BleTransferProgressObserver() {
                        @Override
                        public void onFailed(@NonNull BleFailure failure) {
                            if (isCurrent(currentGeneration)) {
                                String reason = "RX 写入失败: " + failure.message();
                                RecordLog.w(TAG, reason);
                                if (onWriteError != null) {
                                    onWriteError.accept(reason);
                                }
                            }
                        }
                    });
            return;
        }
        client.write(target, writeTarget, payload, writeType, new BleGattObserver() {
            @Override
            public void onFailed(@NonNull BleFailure failure) {
                if (isCurrent(currentGeneration)) {
                    String reason = "RX 写入失败: " + failure.message();
                    RecordLog.w(TAG, reason);
                    if (onWriteError != null) {
                        onWriteError.accept(reason);
                    }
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
            if (videoSubscribeAttempted || audioSubscribeAttempted || protocolSubscription != null) {
                return;
            }
            target = deviceId;
            videoSubscribeError = null;
            audioSubscribeError = null;
        }
        Result<BleGattDatabaseSnapshot> result = client.getServices(target);
        if (!result.isSuccess() || result.getValue() == null) {
            String detail = result.getFailure() == null ? "无 GATT 快照" : result.getFailure().message();
            RecordLog.w(TAG, "getServices failed: " + detail);
            markNotReady(currentGeneration, "GATT 服务未就绪: " + detail);
            return;
        }
        BleGattDatabaseSnapshot database = result.getValue();
        RecordLog.i(TAG, summarizeGatt(database));

        BleGattServiceInfo ambiqService = database.findService(SERVICE_UUID);
        if (ambiqService != null) {
            synchronized (lock) {
                if (currentGeneration != generation || released) {
                    return;
                }
                videoSubscribeAttempted = true;
            }
            String precheck = checkAmbiqCharacteristics(ambiqService);
            if (precheck != null) {
                markNotReady(currentGeneration, precheck);
                return;
            }
            subscribeVideo(currentGeneration, target);
            return;
        }

        BleGattServiceInfo protocolService = database.findService(CG01_SERVICE_UUID);
        if (protocolService == null) {
            protocolService = database.findService(BES_SERVICE_UUID);
        }
        if (protocolService != null) {
            subscribeProtocolService(currentGeneration, target, protocolService);
            return;
        }

        markNotReady(currentGeneration, "设备 GATT 中未找到可用服务"
                + "。已发现: " + listServiceUuids(database)
                + "。请确认连接的是 AI Record 设备（广播名常含 bes_ble）");
    }

    @Nullable
    private String checkAmbiqCharacteristics(@NonNull BleGattServiceInfo service) {
        boolean hasVideo = service.findCharacteristic(VIDEO_TX_UUID) != null;
        boolean hasAudio = service.findCharacteristic(AUDIO_TX_UUID) != null;
        if (!hasVideo && !hasAudio) {
            return "Ambiq 服务存在，但未找到视频/音频 TX 特征。chars="
                    + listCharacteristicUuids(service);
        }
        return null;
    }

    private void subscribeProtocolService(int currentGeneration,
                                          @NonNull BleDeviceId target,
                                          @NonNull BleGattServiceInfo service) {
        BleGattCharacteristicInfo notifyChar = null;
        BleGattCharacteristicInfo writeChar = null;
        RecordLog.i(TAG, "Protocol service=" + service.uuid());
        for (BleGattCharacteristicInfo ch : service.characteristics()) {
            RecordLog.i(TAG, "  char " + ch.uuid()
                    + " props=0x" + Integer.toHexString(ch.properties())
                    + " notify=" + ch.isNotifiable()
                    + " indicate=" + ch.isIndicatable()
                    + " write=" + ch.isWritableWithResponse()
                    + " writeNoResp=" + ch.isWritableWithoutResponse());
            if (notifyChar == null && (ch.isNotifiable() || ch.isIndicatable())) {
                notifyChar = ch;
            }
            if (writeChar == null && (ch.isWritableWithResponse() || ch.isWritableWithoutResponse())) {
                writeChar = ch;
            }
        }
        if (notifyChar == null) {
            markNotReady(currentGeneration, "协议服务 " + service.uuid()
                    + " 缺少 Notify 特征。chars=" + listCharacteristicUuids(service));
            return;
        }
        BleGattTarget notifyTarget = BleGattTarget.characteristic(service.uuid(), notifyChar.uuid());
        BleGattTarget writeTarget = writeChar != null
                ? BleGattTarget.characteristic(service.uuid(), writeChar.uuid())
                : null;
        RecordLog.i(TAG, "Protocol selected notify=" + notifyChar.uuid()
                + " write=" + (writeChar != null ? writeChar.uuid() : "null"));
        BleWriteType writeType = writeChar != null && writeChar.isWritableWithResponse()
                ? BleWriteType.WITH_RESPONSE
                : BleWriteType.WITHOUT_RESPONSE;
        synchronized (lock) {
            if (currentGeneration != generation || released) {
                return;
            }
            protocolWriteTarget = writeTarget;
            protocolWriteType = writeType;
        }
        BleOperationHandle handle = client.subscribe(
                target, notifyTarget, TX_SETUP,
                new ProtocolNotifyWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            protocolSubscription = handle;
        }
        subscribeProtocolMedia(currentGeneration, target, service);
    }

    /** BES 服务的音视频流 notify（04000400）：单独订阅、单独 demux；不影响 READY。 */
    private void subscribeProtocolMedia(int currentGeneration, @NonNull BleDeviceId target,
                                        @NonNull BleGattServiceInfo service) {
        BleGattCharacteristicInfo mediaChar = service.findCharacteristic(BES_MEDIA_TX_UUID);
        if (mediaChar == null) {
            RecordLog.i(TAG, "BES media TX 特征(04000400)不存在，跳过订阅");
            return;
        }
        BleGattTarget mediaTarget = BleGattTarget.characteristic(service.uuid(), mediaChar.uuid());
        RecordLog.i(TAG, "Protocol MEDIA notify=" + mediaChar.uuid());
        BleOperationHandle handle = client.subscribe(
                target, mediaTarget, TX_SETUP, new ProtocolMediaNotifyWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            protocolMediaSubscription = handle;
        }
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
        BleOperationHandle protocolHandle;
        BleOperationHandle protocolMediaHandle;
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
            protocolHandle = protocolSubscription;
            protocolMediaHandle = protocolMediaSubscription;
            videoSubscription = null;
            audioSubscription = null;
            controlSubscription = null;
            protocolSubscription = null;
            protocolMediaSubscription = null;
            protocolWriteTarget = null;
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
        if (protocolHandle != null) {
            protocolHandle.cancel();
        }
        if (protocolMediaHandle != null) {
            protocolMediaHandle.cancel();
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
                controlSubscription, protocolSubscription, protocolMediaSubscription);
        deviceId = null;
        connection = null;
        videoSubscription = null;
        audioSubscription = null;
        controlSubscription = null;
        protocolSubscription = null;
        protocolMediaSubscription = null;
        protocolWriteTarget = null;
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
                boolean shouldBegin;
                synchronized (lock) {
                    if (currentGeneration != generation || deviceId == null || released || ready) {
                        return;
                    }
                    shouldBegin = !videoSubscribeAttempted
                            && !audioSubscribeAttempted
                            && protocolSubscription == null;
                }
                if (shouldBegin) {
                    Listener current = listener;
                    if (current != null) {
                        current.onConnected();
                    }
                    beginSubscriptions(currentGeneration);
                }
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
        public void onMtuChanged(@NonNull BleDeviceId deviceId, int mtu) {
            if (!isCurrent(currentGeneration)) {
                return;
            }
            RecordLog.i(TAG, "MTU negotiated: actual=" + mtu);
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
            if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
                RecordLog.i(TAG, "BLE RX [" + target.characteristicUuid()
                        + "] len=" + value.length + " hex=" + toHex(value));
            }
            String text = new String(value, StandardCharsets.US_ASCII).trim();
            if (text.isEmpty()) {
                return;
            }
            RecordLog.i(TAG, "BLE RX CTRL [" + target.characteristicUuid()
                    + "] len=" + value.length + " text=" + text);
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
            if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
                RecordLog.i(TAG, "BLE RX [" + shortUuid(target.characteristicUuid())
                        + "] len=" + value.length + " hex=" + toHex(value));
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

    private final class ProtocolNotifyWatcher implements BleNotificationObserver {
        private final int currentGeneration;

        private ProtocolNotifyWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onNotificationEnabled(@NonNull BleDeviceId deviceId, @NonNull BleGattTarget target) {
            RecordLog.i(TAG, "Protocol TX notify enabled: service="
                    + target.serviceUuid() + " char=" + target.characteristicUuid());
            markReady(currentGeneration);
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId deviceId,
                                            @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            boolean looksMedia = value.length >= 2
                    && (value[0] & 0xFF) == 0xFF
                    && (value[1] & 0xFF) == 0xFF;
            if (looksMedia) {
                audioRxBytes.addAndGet(value.length);
                if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
                    RecordLog.i(TAG, "BLE RX SHARED MEDIA [" + target.characteristicUuid()
                            + "] len=" + value.length
                            + " head=" + toHex(value, Math.min(8, value.length)));
                }
            } else if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
                RecordLog.i(TAG, "BLE RX PROTOCOL [" + target.characteristicUuid()
                        + "] len=" + value.length + " hex=" + toHex(value));
            }
            Listener current = listener;
            if (current != null) {
                current.onProtocolBytes(value);
            }
        }

        @Override
        public void onNotificationFailed(@NonNull BleFailure failure) {
            if (tryRecoverStaleBond(currentGeneration, failure)) {
                return;
            }
            String detail = failure.errorCode() + ": " + failure.message();
            RecordLog.w(TAG, "Protocol notify subscribe failed: " + detail);
            markNotReady(currentGeneration, "协议通道订阅失败: " + detail);
        }
    }

    private final class ProtocolMediaNotifyWatcher implements BleNotificationObserver {
        private final int currentGeneration;
        private long rxCount;

        private ProtocolMediaNotifyWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onNotificationEnabled(@NonNull BleDeviceId deviceId, @NonNull BleGattTarget target) {
            RecordLog.i(TAG, "Protocol MEDIA notify enabled: service="
                    + target.serviceUuid() + " char=" + target.characteristicUuid());
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId deviceId,
                                            @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            rxCount++;
            if (RecordVariantBindings.isVerboseBleHexLoggingEnabled()) {
                // 热路径节流：仅首 3 包、JPEG START/END 边界帧及每 100 包抽样打日志，避免高频 hex 格式化拖慢 GATT 回调线程。
                boolean isJpegBoundary = value.length >= 6
                        && (value[0] & 0xFF) == 0xFF
                        && (value[1] & 0xFF) == 0xFF
                        && (value[2] & 0xFF) == 0x02
                        && (value[5] & 0xFF) != 0x00;
                if (rxCount <= 3 || isJpegBoundary || (rxCount % 100L) == 0L) {
                    RecordLog.i(TAG, "BLE RX PROTOCOL MEDIA [" + target.characteristicUuid()
                            + "] #" + rxCount
                            + " len=" + value.length
                            + " head=" + toHex(value, Math.min(8, value.length)));
                }
            }
            Listener current = listener;
            if (current != null) {
                current.onProtocolMediaBytes(value);
            }
        }

        @Override
        public void onNotificationFailed(@NonNull BleFailure failure) {
            RecordLog.w(TAG, "Protocol MEDIA notify subscribe failed: "
                    + failure.errorCode() + ": " + failure.message());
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
        @Nullable
        private final BleOperationHandle protocolSubscription;
        @Nullable
        private final BleOperationHandle protocolMediaSubscription;

        private Retired(@Nullable BleDeviceId deviceId,
                        @Nullable BleOperationHandle connection,
                        @Nullable BleOperationHandle videoSubscription,
                        @Nullable BleOperationHandle audioSubscription,
                        @Nullable BleOperationHandle controlSubscription,
                        @Nullable BleOperationHandle protocolSubscription,
                        @Nullable BleOperationHandle protocolMediaSubscription) {
            this.deviceId = deviceId;
            this.connection = connection;
            this.videoSubscription = videoSubscription;
            this.audioSubscription = audioSubscription;
            this.controlSubscription = controlSubscription;
            this.protocolSubscription = protocolSubscription;
            this.protocolMediaSubscription = protocolMediaSubscription;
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
            if (protocolSubscription != null) {
                protocolSubscription.cancel();
            }
            if (protocolMediaSubscription != null) {
                protocolMediaSubscription.cancel();
            }
            if (connection != null) {
                connection.cancel();
            }
            if (deviceId != null) {
                client.disconnect(deviceId);
            }
        }
    }

    @NonNull
    private static String toHex(@NonNull byte[] bytes) {
        return toHex(bytes, bytes.length);
    }

    @NonNull
    private static String toHex(@NonNull byte[] bytes, int count) {
        int n = Math.min(count, bytes.length);
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            int v = bytes[i] & 0xFF;
            if (v < 0x10) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v).toUpperCase());
        }
        return sb.toString();
    }
}
