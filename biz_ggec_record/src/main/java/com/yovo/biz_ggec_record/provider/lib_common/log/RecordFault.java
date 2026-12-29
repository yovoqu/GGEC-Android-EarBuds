package com.yovo.biz_ggec_record.provider.lib_common.log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.fault.SafeExecutors;
import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultSeverity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Record 模块统一异常/面包屑与异常感知线程池接入点（桥接 {@code lib_common.fault}）。
 */
public final class RecordFault {

    public enum Domain {
        BLE(FaultDomain.BLE),
        PROTOCOL(FaultDomain.PROTOCOL),
        WIFI(FaultDomain.WIFI),
        RTSP(FaultDomain.RTSP),
        MEDIA(FaultDomain.MEDIA),
        AUDIO(FaultDomain.AUDIO),
        SYSTEM(FaultDomain.SYSTEM);

        final FaultDomain common;

        Domain(FaultDomain common) {
            this.common = common;
        }
    }

    private RecordFault() {
    }

    public static void report(
            @NonNull Domain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable Throwable cause) {
        YoFaultBus.publish(
                FaultSeverity.ERROR,
                domain.common,
                FaultHandling.DIAGNOSTIC_ONLY,
                code,
                source,
                message,
                retryable,
                null,
                null,
                null,
                null,
                cause);
    }

    public static void warn(
            @NonNull Domain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable Map<String, String> attributes) {
        YoFaultBus.publish(
                FaultSeverity.WARN,
                domain.common,
                FaultHandling.DIAGNOSTIC_ONLY,
                code,
                source,
                message,
                retryable,
                null,
                null,
                null,
                attributes,
                null);
    }

    public static void protocolNck(
            int biz,
            int cmd,
            @NonNull String cmdName,
            int sid,
            int errorCode,
            @NonNull String symbol,
            @NonNull String category) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("biz", String.valueOf(biz));
        attrs.put("cmd", String.valueOf(cmd));
        attrs.put("cmdName", cmdName);
        attrs.put("sid", String.valueOf(sid));
        attrs.put("nckCode", String.valueOf(errorCode));
        attrs.put("category", category);
        YoFaultBus.publish(
                FaultSeverity.WARN,
                FaultDomain.PROTOCOL,
                FaultHandling.DIAGNOSTIC_ONLY,
                "NCK_" + symbol,
                "YoRecordClientImpl",
                "Protocol NCK " + cmdName + "(biz=" + biz + ",cmd=" + cmd + ",sid=" + sid
                        + ") -> " + symbol + "(" + errorCode + ")",
                errorCode == 11 || errorCode == 16,
                null,
                null,
                null,
                attrs,
                null);
    }

    public static void protocolTimeout(int biz, int cmd, @NonNull String cmdName, int sid) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("biz", String.valueOf(biz));
        attrs.put("cmd", String.valueOf(cmd));
        attrs.put("cmdName", cmdName);
        attrs.put("sid", String.valueOf(sid));
        YoFaultBus.publish(
                FaultSeverity.WARN,
                FaultDomain.PROTOCOL,
                FaultHandling.SILENT_RETRY,
                "PROTOCOL_TIMEOUT",
                "YoRecordClientImpl",
                "Protocol timeout waiting for " + cmdName + "(biz=" + biz + ",cmd=" + cmd + ",sid=" + sid + ")",
                true,
                null,
                null,
                null,
                attrs,
                null);
    }

    public static void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
        YoFaultBus.breadcrumb(domain.common, category, message);
    }

    @NonNull
    public static ExecutorService newSingleThreadExecutor(@NonNull Domain domain, @NonNull String name) {
        return SafeExecutors.newSingleThreadExecutor(domain.common, name);
    }

    @NonNull
    public static ThreadPoolExecutor newBoundedExecutor(
            @NonNull Domain domain,
            int coreThreads,
            int maxThreads,
            long keepAliveMs,
            @NonNull BlockingQueue<Runnable> queue,
            @NonNull String namePrefix,
            @NonNull RejectedExecutionHandler rejectedHandler) {
        return SafeExecutors.newBoundedExecutor(
                domain.common, coreThreads, maxThreads, keepAliveMs, queue, namePrefix, rejectedHandler);
    }
}
