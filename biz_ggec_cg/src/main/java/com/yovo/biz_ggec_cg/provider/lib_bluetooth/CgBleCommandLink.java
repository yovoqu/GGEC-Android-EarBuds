package com.yovo.biz_ggec_cg.provider.lib_bluetooth;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_cg.internal.center.port.CgCommandLink;
import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleConnectionConfig;
import com.yovo.lib_bluetooth.model.ble.BleConnectionObserver;
import com.yovo.lib_bluetooth.model.ble.BleConnectionSnapshot;
import com.yovo.lib_bluetooth.model.ble.BleConnectionState;
import com.yovo.lib_bluetooth.model.ble.BleDeviceId;
import com.yovo.lib_bluetooth.model.ble.BleFailure;
import com.yovo.lib_bluetooth.model.ble.BleGattObserver;
import com.yovo.lib_bluetooth.model.ble.BleGattTarget;
import com.yovo.lib_bluetooth.model.ble.BleNotificationObserver;
import com.yovo.lib_bluetooth.model.ble.BleNotificationSetupMode;
import com.yovo.lib_bluetooth.model.ble.BleOperationHandle;
import com.yovo.lib_bluetooth.model.ble.BleTransferProgressObserver;
import com.yovo.lib_bluetooth.model.ble.BleWriteType;

import java.util.UUID;

/**
 * BLE GATT binding for CG01 normal command channel (write char 0600..., notify char 0500...)
 * and audio stream/cmd channels (820003/820001).
 * Only this provider file touches lib_bluetooth; the protocol layer sees raw bytes.
 */
public final class CgBleCommandLink implements CgCommandLink {

    public static final String SERVICE_UUID = "04000400-0000-1000-8000-009078563412";
    public static final String WRITE_CHARACTERISTIC_UUID = "06000600-0000-1000-8000-009278563412";
    public static final String NOTIFY_CHARACTERISTIC_UUID = "05000500-0000-1000-8000-009178563412";
    public static final String AUDIO_SERVICE_UUID = "65786365-6c70-6f69-6e74-2e636f820000";
    public static final String AUDIO_STREAM_CHARACTERISTIC_UUID = "65786365-6c70-6f69-6e74-2e636f820003";
    public static final String AUDIO_CMD_CHARACTERISTIC_UUID = "65786365-6c70-6f69-6e74-2e636f820001";

    private static final BleGattTarget WRITE_TARGET = BleGattTarget.characteristic(
            UUID.fromString(SERVICE_UUID), UUID.fromString(WRITE_CHARACTERISTIC_UUID));
    private static final BleGattTarget NOTIFY_TARGET = BleGattTarget.characteristic(
            UUID.fromString(SERVICE_UUID), UUID.fromString(NOTIFY_CHARACTERISTIC_UUID));
    private static final BleGattTarget AUDIO_STREAM_TARGET = BleGattTarget.characteristic(
            UUID.fromString(AUDIO_SERVICE_UUID), UUID.fromString(AUDIO_STREAM_CHARACTERISTIC_UUID));
    private static final BleGattTarget AUDIO_CMD_TARGET = BleGattTarget.characteristic(
            UUID.fromString(AUDIO_SERVICE_UUID), UUID.fromString(AUDIO_CMD_CHARACTERISTIC_UUID));
    private static final int FALLBACK_MAX_PAYLOAD = 20;

    private final YoBleClient client;
    private final Object lock = new Object();

    private int generation;
    @Nullable
    private BleDeviceId deviceId;
    @Nullable
    private BleOperationHandle connectionHandle;
    @Nullable
    private BleOperationHandle notifyHandle;
    @Nullable
    private BleOperationHandle audioStreamHandle;
    @Nullable
    private BleOperationHandle audioCmdHandle;
    private boolean ready;
    private boolean released;
    @Nullable
    private volatile Listener listener;

    private CgBleCommandLink(YoBleClient client) {
        this.client = client;
    }

    public static CgBleCommandLink open(Context context) {
        Context app = context.getApplicationContext();
        return new CgBleCommandLink(YoBluetoothSDK.ble(app != null ? app : context));
    }

    public YoBleClient bleClient() {
        return client;
    }

    @Override
    public void open(String macAddress) {
        if (!BleDeviceId.isValid(macAddress)) {
            throw new IllegalArgumentException("invalid BLE address: " + macAddress);
        }
        Retired retired;
        int currentGeneration;
        BleDeviceId target = new BleDeviceId(macAddress);
        synchronized (lock) {
            if (released) {
                throw new IllegalStateException("CG BLE link released");
            }
            retired = retireLocked();
            currentGeneration = generation;
            deviceId = target;
        }
        retired.cancel(client);
        BleConnectionConfig config = BleConnectionConfig.builder()
                .autoDiscoverServices(true)
                .requestMtu(517)
                .build();
        BleOperationHandle handle = client.connect(target, config, new ConnectionWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                handle.cancel();
                return;
            }
            connectionHandle = handle;
        }
    }

    @Override
    public boolean write(byte[] payload) {
        BleDeviceId target;
        synchronized (lock) {
            if (!ready || deviceId == null || released) {
                return false;
            }
            target = deviceId;
        }
        byte[] copy = payload.clone();
        int maxPayload = maxWritePayloadBytes(target);
        if (copy.length <= maxPayload) {
            BleOperationHandle handle = client.write(target, WRITE_TARGET, copy,
                    BleWriteType.WITHOUT_RESPONSE, new BleGattObserver() {
                    });
            return handle != null;
        }
        BleOperationHandle handle = client.writeSplit(target, WRITE_TARGET, copy,
                BleWriteType.WITHOUT_RESPONSE, null, new BleTransferProgressObserver() {
                });
        return handle != null;
    }

    @Override
    public void close() {
        Retired retired;
        synchronized (lock) {
            retired = retireLocked();
        }
        retired.cancel(client);
        notifyReady(false);
    }

    @Override
    public void release() {
        synchronized (lock) {
            released = true;
        }
        close();
        client.release();
    }

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    private int maxWritePayloadBytes(@NonNull BleDeviceId target) {
        var result = client.getConnectionSnapshot(target);
        if (result.isSuccess()) {
            return Math.max(FALLBACK_MAX_PAYLOAD,
                    result.requireValue().maxWritePayloadBytes(BleWriteType.WITHOUT_RESPONSE));
        }
        return FALLBACK_MAX_PAYLOAD;
    }

    private void ensureSubscribed(int currentGeneration) {
        BleDeviceId target;
        synchronized (lock) {
            if (currentGeneration != generation || deviceId == null || notifyHandle != null || released) {
                return;
            }
            target = deviceId;
        }
        BleOperationHandle cmdSub = client.subscribe(target, NOTIFY_TARGET,
                BleNotificationSetupMode.DEFAULT, new NotifyWatcher(currentGeneration));
        BleOperationHandle streamSub = client.subscribe(target, AUDIO_STREAM_TARGET,
                BleNotificationSetupMode.DEFAULT, new AudioStreamWatcher(currentGeneration));
        BleOperationHandle audioCmdSub = client.subscribe(target, AUDIO_CMD_TARGET,
                BleNotificationSetupMode.DEFAULT, new AudioCmdWatcher(currentGeneration));
        synchronized (lock) {
            if (currentGeneration != generation) {
                if (cmdSub != null) cmdSub.cancel();
                if (streamSub != null) streamSub.cancel();
                if (audioCmdSub != null) audioCmdSub.cancel();
                return;
            }
            notifyHandle = cmdSub;
            audioStreamHandle = streamSub;
            audioCmdHandle = audioCmdSub;
        }
    }

    private void markReady(int currentGeneration) {
        synchronized (lock) {
            if (currentGeneration != generation || deviceId == null || ready) {
                return;
            }
            ready = true;
        }
        notifyReady(true);
    }

    private void markNotReady(int currentGeneration, @Nullable String error) {
        boolean changed;
        BleOperationHandle cmdSub;
        BleOperationHandle streamSub;
        BleOperationHandle audioCmdSub;
        synchronized (lock) {
            if (currentGeneration != generation) {
                return;
            }
            changed = ready;
            ready = false;
            cmdSub = notifyHandle;
            streamSub = audioStreamHandle;
            audioCmdSub = audioCmdHandle;
            notifyHandle = null;
            audioStreamHandle = null;
            audioCmdHandle = null;
        }
        if (cmdSub != null) cmdSub.cancel();
        if (streamSub != null) streamSub.cancel();
        if (audioCmdSub != null) audioCmdSub.cancel();
        if (error != null) {
            Listener current = listener;
            if (current != null) {
                current.onLinkError(error);
            }
        }
        if (changed) {
            notifyReady(false);
        }
    }

    private void notifyReady(boolean value) {
        Listener current = listener;
        if (current != null) {
            current.onReady(value);
        }
    }

    private boolean isCurrent(int currentGeneration) {
        synchronized (lock) {
            return currentGeneration == generation && !released;
        }
    }

    private Retired retireLocked() {
        generation++;
        ready = false;
        Retired retired = new Retired(deviceId, connectionHandle, notifyHandle, audioStreamHandle, audioCmdHandle);
        deviceId = null;
        connectionHandle = null;
        notifyHandle = null;
        audioStreamHandle = null;
        audioCmdHandle = null;
        return retired;
    }

    private final class ConnectionWatcher implements BleConnectionObserver {
        private final int currentGeneration;

        private ConnectionWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onConnectionStateChanged(@NonNull BleConnectionSnapshot snapshot) {
            if (snapshot.isReady()) {
                ensureSubscribed(currentGeneration);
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
            markNotReady(currentGeneration, failure.code());
        }
    }

    private final class NotifyWatcher implements BleNotificationObserver {
        private final int currentGeneration;

        private NotifyWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onNotificationEnabled(@NonNull BleDeviceId id, @NonNull BleGattTarget target) {
            markReady(currentGeneration);
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId id, @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            Listener current = listener;
            if (current != null) {
                current.onInbound(value);
            }
        }

        @Override
        public void onNotificationFailed(@NonNull BleFailure failure) {
            markNotReady(currentGeneration, failure.code());
        }
    }

    private final class AudioStreamWatcher implements BleNotificationObserver {
        private final int currentGeneration;

        private AudioStreamWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId id, @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            Listener current = listener;
            if (current != null) {
                current.onAudioStream(value);
            }
        }
    }

    private final class AudioCmdWatcher implements BleNotificationObserver {
        private final int currentGeneration;

        private AudioCmdWatcher(int currentGeneration) {
            this.currentGeneration = currentGeneration;
        }

        @Override
        public void onCharacteristicChanged(@NonNull BleDeviceId id, @NonNull BleGattTarget target,
                                            @NonNull byte[] value) {
            if (!isCurrent(currentGeneration) || value.length == 0) {
                return;
            }
            Listener current = listener;
            if (current != null) {
                current.onAudioCmd(value);
            }
        }
    }

    private static final class Retired {
        @Nullable private final BleDeviceId deviceId;
        @Nullable private final BleOperationHandle connection;
        @Nullable private final BleOperationHandle notify;
        @Nullable private final BleOperationHandle audioStream;
        @Nullable private final BleOperationHandle audioCmd;

        private Retired(@Nullable BleDeviceId deviceId, @Nullable BleOperationHandle connection,
                        @Nullable BleOperationHandle notify, @Nullable BleOperationHandle audioStream,
                        @Nullable BleOperationHandle audioCmd) {
            this.deviceId = deviceId;
            this.connection = connection;
            this.notify = notify;
            this.audioStream = audioStream;
            this.audioCmd = audioCmd;
        }

        private void cancel(@NonNull YoBleClient client) {
            if (notify != null) notify.cancel();
            if (audioStream != null) audioStream.cancel();
            if (audioCmd != null) audioCmd.cancel();
            if (connection != null) connection.cancel();
            if (deviceId != null) client.disconnect(deviceId);
        }
    }
}
