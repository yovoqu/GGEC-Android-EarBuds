package com.yovo.biz_ggec_wy.internal.center;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.internal.center.catalog.WyCatalogImpl;
import com.yovo.biz_ggec_wy.internal.link.WySession;
import com.yovo.biz_ggec_wy.internal.record.WyRecordPathResolver;
import com.yovo.biz_ggec_wy.internal.record.WyStreamRecordSession;
import com.yovo.biz_ggec_wy.internal.scan.WyClassicScanner;
import com.yovo.biz_ggec_wy.provider.lib_bluetooth.WyBluetoothProviders;
import com.yovo.biz_ggec_wy.provider.lib_common.log.WyLog;
import com.yovo.biz_ggec_wy.provider.lib_ggec_audiocodec.WyAudioCodecProvider;

/**
 * 组合根：装配 Provider 适配层、中层协议与扫描/会话/录音组件。
 */
public final class WyGraph {

    private final WyBluetoothProviders bluetoothProviders;
    private final WyClassicScanner scanner;
    private final WySession session;
    private final WyCatalogImpl catalog;
    private final WyStreamRecordSession recordSession;

    private WyGraph(@NonNull WyBluetoothProviders bluetoothProviders,
                    @NonNull WyClassicScanner scanner,
                    @NonNull WySession session,
                    @NonNull WyCatalogImpl catalog,
                    @NonNull WyStreamRecordSession recordSession) {
        this.bluetoothProviders = bluetoothProviders;
        this.scanner = scanner;
        this.session = session;
        this.catalog = catalog;
        this.recordSession = recordSession;
    }

    @NonNull
    public static WyGraph open(@NonNull Context context) {
        Context app = context.getApplicationContext();
        Context target = app != null ? app : context;

        WyLog.requireInitialized();

        WyBluetoothProviders bluetoothProviders = WyBluetoothProviders.open(target);
        WyAudioCodecProvider audioCodecProvider = new WyAudioCodecProvider();
        WyCatalogImpl catalog = new WyCatalogImpl();

        WyClassicScanner scanner = new WyClassicScanner(
                bluetoothProviders.classicRadio(),
                bluetoothProviders.bleScanner());
        WySession session = new WySession(bluetoothProviders.classicRadio(), catalog);
        // 录音文件名带产品型号：绑定当前连接型号（连接前为空 → 命名回落 UNKNOWN）。
        WyRecordPathResolver pathResolver = new WyRecordPathResolver(target,
                () -> session.peer().modelId());
        WyStreamRecordSession recordSession = new WyStreamRecordSession(
                bluetoothProviders.classicRadio(), audioCodecProvider, pathResolver);

        // 音频数据路由：Audio SPP 接收到的原始音频字节送入录音会话
        session.setAudioChunkConsumer(recordSession::onAudioChunkReceived);
        // 控制数据路由：Control SPP 接收到的控制流字节送入录音会话以解析 99 EC 协议
        session.setControlDataConsumer(recordSession::onControlDataReceived);

        return new WyGraph(bluetoothProviders, scanner, session, catalog, recordSession);
    }

    @NonNull
    public WyClassicScanner scan() {
        return scanner;
    }

    @NonNull
    public WySession link() {
        return session;
    }

    @NonNull
    public WyCatalogImpl catalog() {
        return catalog;
    }

    @NonNull
    public WyStreamRecordSession record() {
        return recordSession;
    }

    public void close() {
        scanner.stop();
        session.close();
        recordSession.release();
        bluetoothProviders.close();
    }
}
