package com.ggec.iot.provider.biz_ggec_record;

import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.record.model.DeviceRecordStatus;
import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.domain.record.model.PendantPcmFile;
import com.ggec.iot.domain.record.model.RecordNearbyDevice;
import com.ggec.iot.domain.record.model.RecordVideoCodec;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.domain.record.port.RecordScanObserver;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.yovo.biz_ggec_record.api.RecordConnectionObserver;
import com.yovo.biz_ggec_record.api.RecordMediaDownloadObserver;
import com.yovo.biz_ggec_record.api.RecordNearbyObserver;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.RecordSessionObserver;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.api.YoRecordNearby;
import com.yovo.biz_ggec_record.model.RecordDeviceRecordStatus;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * biz_ggec_record 运行时的唯一适配器：实现 app 的 {@link RecordControlPort} 与 {@link RecordScanPort}，
 * 把 biz 的两组 observer 归并为领域单一 {@link RecordObserver}，并把不透明 Surface 句柄向下转型。
 * 不含业务策略，只做类型翻译与生命周期转发。
 */
public final class RecordPortAdapter implements RecordControlPort, RecordScanPort {

    private final RecordRuntime runtime;
    private final YoRecordClient client;
    private final YoRecordNearby nearby;
    private final Object observerLock = new Object();

    @Nullable
    private volatile RecordObserver observer;
    private boolean bridgesRegistered;

    /** 最近一次 WIFI CmdStatus 上报的设备 ip（供下载卡片显示）。 */
    @Nullable
    private volatile String lastWifiIp;

    private final RecordConnectionObserver connectionBridge = new RecordConnectionObserver() {
        @Override
        public void onConnectionStateChanged(
                @NonNull com.yovo.biz_ggec_record.model.RecordConnectionState state) {
            RecordObserver target = observer;
            if (target != null) {
                target.onConnectionStateChanged(RecordMappers.state(state));
            }
        }

        @Override
        public void onConnectionFailed(@NonNull String message) {
            RecordObserver target = observer;
            if (target != null) {
                target.onConnectionFailed(message);
            }
        }
    };

    private final RecordSessionObserver sessionBridge = new RecordSessionObserver() {
        @Override
        public void onLinkStats(@NonNull com.yovo.biz_ggec_record.model.RecordLinkStats stats) {
            RecordObserver target = observer;
            if (target != null) {
                target.onLinkStats(RecordMappers.stats(stats));
            }
        }

        @Override
        public void onSessionError(@NonNull String message) {
            RecordObserver target = observer;
            if (target != null) {
                target.onSessionError(message);
            }
        }

        @Override
        public void onRecordingStarted(@NonNull String path) {
            RecordObserver target = observer;
            if (target != null) {
                target.onRecordingStarted(path);
            }
        }

        @Override
        public void onRecordingFinished(@NonNull String path, long bytes, long durationMs) {
            RecordObserver target = observer;
            if (target != null) {
                target.onRecordingFinished(path, bytes, durationMs);
            }
        }

        @Override
        public void onRecordingFailed(@NonNull String message) {
            RecordObserver target = observer;
            if (target != null) {
                target.onRecordingFailed(message);
            }
        }

        @Override
        public void onPreviewModeChanged(
                @NonNull com.yovo.biz_ggec_record.model.RecordPreviewMode mode,
                @NonNull String rtspUrl) {
            RecordObserver target = observer;
            if (target != null) {
                target.onPreviewModeChanged(RecordMappers.previewMode(mode), rtspUrl);
            }
        }

        @Override
        public void onRtspPlaying() {
            RecordObserver target = observer;
            if (target != null) {
                target.onRtspPlaying();
            }
        }

        @Override
        public void onAvParamsUpdated(
                @NonNull com.yovo.biz_ggec_record.model.RecordAvParams params) {
            RecordObserver target = observer;
            if (target != null) {
                target.onAvParamsUpdated(RecordMappers.avParams(params));
            }
        }

        @Override
        public void onAvStatusUpdated(
                @NonNull com.yovo.biz_ggec_record.model.RecordAvStatus status) {
            RecordObserver target = observer;
            if (target != null) {
                target.onAvStatusUpdated(RecordMappers.avStatus(status));
            }
        }

        @Override
        public void onLiveStatusUpdated(int status) {
            RecordObserver target = observer;
            if (target != null) {
                target.onLiveStatusUpdated(status);
            }
        }

        @Override
        public void onWifiStatusUpdated(
                @NonNull com.yovo.biz_ggec_record.model.RecordWifiStatus status) {
            RecordObserver target = observer;
            if (target != null) {
                RecordWifiStatus mapped = RecordMappers.wifiStatus(status);
                lastWifiIp = mapped.ip();
                target.onWifiStatusUpdated(mapped);
            }
        }

        @Override
        public void onDeviceRecordStatusUpdated(@NonNull RecordDeviceRecordStatus status) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDeviceRecordStatusUpdated(new DeviceRecordStatus(
                        status.status(), status.durationSec(), status.filename()));
            }
        }

        @Override
        public void onDeviceRecordStopped(@NonNull String filename, double durationSec,
                                          @NonNull String url) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDeviceRecordStopped(filename, durationSec, url);
            }
        }

        @Override
        public void onDeviceRecordCountUpdated(int count) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDeviceRecordCountUpdated(count);
            }
        }

        @Override
        public void onDeviceRecordDeleted(@NonNull String filename) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDeviceRecordDeleted(filename);
            }
        }

        @Override
        public void onPendantOpusStats(long opusBytes, int frames, int dropped, int seqMissing,
                                       boolean finished) {
            RecordObserver target = observer;
            if (target != null) {
                target.onPendantOpusStats(opusBytes, frames, dropped, seqMissing, finished);
            }
        }

        @Override
        public void onPendantJpegSaved(@NonNull String absolutePath) {
            RecordObserver target = observer;
            if (target != null) {
                target.onPendantJpegSaved(absolutePath);
            }
        }
    };

    private final RecordMediaDownloadObserver downloadBridge = new RecordMediaDownloadObserver() {
        @Override
        public void onDownloadStarted() {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadStarted();
            }
        }

        @Override
        public void onManifestLoaded(int audioCount) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadManifestLoaded(audioCount);
            }
        }

        @Override
        public void onFileStarted(int index, int total, @NonNull String fileName) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadFileStarted(index, total, fileName);
            }
        }

        @Override
        public void onFileProgress(int index, int total, @NonNull String fileName,
                                   long downloadedBytes, long totalBytes) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadFileProgress(index, total, fileName, downloadedBytes, totalBytes);
            }
        }

        @Override
        public void onFileSuccess(int index, int total, @NonNull String fileName,
                                  @NonNull File file, long bytes) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadFileSuccess(index, total, fileName,
                        file == null ? "" : file.getAbsolutePath(), bytes);
            }
        }

        @Override
        public void onFileFailed(int index, int total, @NonNull String fileName,
                                 @NonNull String reason) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadFileFailed(index, total, fileName, reason);
            }
        }

        @Override
        public void onDownloadFinished(int successCount, int failedCount) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadFinished(successCount, failedCount);
            }
        }

        @Override
        public void onDownloadError(@NonNull String message) {
            RecordObserver target = observer;
            if (target != null) {
                target.onDownloadError(message);
            }
        }
    };

    public RecordPortAdapter(@NonNull RecordRuntime runtime) {
        this.runtime = runtime;
        this.client = runtime.client();
        this.nearby = runtime.nearby();
    }

    // ---- RecordControlPort ----

    @Override
    public void connect(String macAddress, String deviceName) {
        client.connect(macAddress, deviceName);
    }

    @Override
    public void disconnect() {
        client.disconnect();
    }

    @Override
    public boolean isReady() {
        return client.isReady();
    }

    @Override
    public void setMuted(boolean muted) {
        client.setMuted(muted);
    }

    @Override
    public void setVideoCodec(RecordVideoCodec codec) {
        client.setVideoCodec(RecordMappers.codec(codec));
    }

    @Override
    public void setVideoSurface(Object surface) {
        client.setVideoSurface(surface == null ? null : (Surface) surface);
    }

    @Override
    public void setVideoSurface(Object surface, int width, int height) {
        client.setVideoSurface(surface == null ? null : (Surface) surface, width, height);
    }

    @Override
    public void startRtspPreview(String rtspUrl) {
        client.startRtspPreview(rtspUrl != null ? rtspUrl : "");
    }

    @Override
    public void previewRtsp(String url) {
        client.previewRtsp(url != null ? url : "");
    }

    @Override
    public void stopRtspPreview() {
        client.stopRtspPreview();
    }

    @Override
    public void startRecording() {
        client.startRecording();
    }

    @Override
    public void stopRecording() {
        client.stopRecording();
    }

    @Override
    public boolean isRecording() {
        return client.isRecording();
    }

    @Override
    public void refreshAvParams() {
        client.refreshAvParams();
    }

    @Override
    public void setAvParams(int audioRateKbps, double videoFps) {
        client.setAvParams(audioRateKbps, videoFps);
    }

    @Override
    public void startAvStream() {
        client.startAvStream();
    }

    @Override
    public void stopAvStream() {
        client.stopAvStream();
    }

    @Override
    public void refreshAvStatus() {
        client.refreshAvStatus();
    }

    @Override
    public void startLive() {
        client.startLive();
    }

    @Override
    public void stopLive() {
        client.stopLive();
    }

    @Override
    public void refreshLiveStatus() {
        client.refreshLiveStatus();
    }

    @Override
    public void wifiStaStart(String ssid, String password) {
        client.wifiStaStart(ssid != null ? ssid : "", password);
    }

    @Override
    public void refreshWifiStatus() {
        client.refreshWifiStatus();
    }

    @Override
    public void wifiStaStop() {
        client.wifiStaStop();
    }

    @Override
    public void wifiHttpStop() {
        client.wifiHttpStop();
    }

    @Override
    public void recordStart() {
        client.recordStart();
    }

    @Override
    public void recordStop() {
        client.recordStop();
    }

    @Override
    public void refreshRecordStatus() {
        client.refreshRecordStatus();
    }

    @Override
    public void refreshRecordCount() {
        client.refreshRecordCount();
    }

    @Override
    public void deleteRecordFile(String filename) {
        client.deleteRecordFile(filename != null ? filename : "");
    }

    @Override
    @androidx.annotation.Nullable
    public String wifiStatusIp() {
        return lastWifiIp;
    }

    @Override
    public void requestMtu(int mtu) {
        client.requestMtu(mtu);
    }

    @Override
    public void otaStart() {
        client.otaStart();
    }

    @Override
    public void otaStart(int mode) {
        client.otaStart(mode);
    }

    @Override
    public void otaStop() {
        client.otaStop();
    }

    @Override
    public void wifiHttpStart(String ssid, String password) {
        client.wifiHttpStart(ssid != null ? ssid : "", password);
    }

    @Override
    public void startMediaDownload(String ssid, String password, String targetDir) {
        File dir = (targetDir == null || targetDir.isEmpty()) ? null : new File(targetDir);
        client.startMediaDownload(ssid != null ? ssid : "", password, dir);
    }

    @Override
    public void cancelMediaDownload() {
        client.cancelMediaDownload();
    }

    @Override
    public void sendRawBytes(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return;
        }
        client.sendRawBytes(payload);
    }

    @Override
    public String pendantStorageDirectory() {
        File dir = client.pendantStorageDirectory();
        return dir == null ? "" : dir.getAbsolutePath();
    }

    @Override
    public List<PendantPcmFile> listPendantPcmFiles() {
        List<File> files = client.listPendantPcmFiles();
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        List<PendantPcmFile> items = new ArrayList<>(files.size());
        for (File file : files) {
            if (file == null) {
                continue;
            }
            items.add(new PendantPcmFile(
                    file.getAbsolutePath(),
                    file.getName(),
                    file.length()));
        }
        return items;
    }

    @Override
    public List<PendantMediaItem> listPendantMediaItems() {
        List<File> files = client.listPendantMediaFiles();
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        List<PendantMediaItem> items = new ArrayList<>(files.size());
        for (File file : files) {
            if (file == null) {
                continue;
            }
            String name = file.getName();
            items.add(new PendantMediaItem(
                    file.getAbsolutePath(),
                    name,
                    file.length(),
                    file.lastModified(),
                    isImageFile(name) ? PendantMediaItem.Kind.IMAGE : PendantMediaItem.Kind.AUDIO));
        }
        return items;
    }

    private static boolean isImageFile(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png");
    }

    @Override
    public void setDebugFileCaptureEnabled(boolean enabled) {
        client.setDebugFileCaptureEnabled(enabled);
    }

    @Override
    public int clearPendantStorage() {
        return client.clearPendantStorage();
    }

    @Override
    public void setObserver(RecordObserver observer) {
        synchronized (observerLock) {
            this.observer = observer;
            if (observer == null) {
                if (bridgesRegistered) {
                    bridgesRegistered = false;
                    client.removeConnectionObserver(connectionBridge);
                    client.removeSessionObserver(sessionBridge);
                    client.setMediaDownloadObserver(null);
                }
            } else if (!bridgesRegistered) {
                bridgesRegistered = true;
                client.addConnectionObserver(connectionBridge);
                client.addSessionObserver(sessionBridge);
                client.setMediaDownloadObserver(downloadBridge);
            }
        }
    }

    @Override
    public void close() {
        // runtime 由 RecordDeviceProviders 单一持有并统一关闭；此处仅解绑本适配器的观察者。
        setObserver(null);
    }

    // ---- RecordScanPort ----

    @Override
    public void start(RecordScanObserver scanObserver) {
        nearby.start(new RecordNearbyObserver() {
            @Override
            public void onDevicesChanged(
                    @NonNull List<com.yovo.biz_ggec_record.model.RecordNearbyDevice> devices) {
                List<RecordNearbyDevice> mapped = new ArrayList<>(devices.size());
                for (com.yovo.biz_ggec_record.model.RecordNearbyDevice device : devices) {
                    mapped.add(RecordMappers.device(device));
                }
                scanObserver.onDevicesChanged(mapped);
            }

            @Override
            public void onScanFailed(
                    @NonNull com.yovo.biz_ggec_record.model.RecordScanFailure failure) {
                scanObserver.onScanFailed(RecordMappers.failure(failure));
            }
        });
    }

    @Override
    public void stop() {
        nearby.stop();
    }
}
