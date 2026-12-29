package com.yovo.agent.demo;

import android.app.Application;

import androidx.annotation.NonNull;

import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.log.YoLogBootstrap;
import com.yovo.lib_common.log.model.FileNamePolicy;
import com.yovo.lib_common.log.model.LogConfig;
import com.yovo.lib_common.log.model.LogLevel;
import com.yovo.lib_common.log.model.RetentionPolicy;
import com.yovo.lib_common.log.model.RollPolicy;
import com.yovo.lib_common.system.file.model.PathTarget;

/**
 * 独立测试 Demo APP 入口：统一初始化 YoLog（落盘至外部私有目录 YoSdkLog）与 YoFaultBus，
 * 与正式 :app 零共享、零依赖。
 */
public final class AgentDemoApplication extends Application {

    private static final String TAG = "AgentDemoApp";
    private static volatile AgentDemoController controller;

    @Override
    public void onCreate() {
        super.onCreate();
        LogConfig logConfig = new LogConfig.Builder()
                .minLevel(LogLevel.VERBOSE)
                .enableLogcat(true)
                .enableFile(true)
                .logcatMinLevel(LogLevel.DEBUG)
                .fileMinLevel(LogLevel.VERBOSE)
                .defaultTag("AgentDemo")
                .captureThread(true)
                .captureContext(true)
                .fileTarget(PathTarget.externalFiles("YoSdkLog"))
                .fallbackFileTarget(PathTarget.internalFiles("YoSdkLog"))
                .fileNamePolicy(FileNamePolicy.daily("yyyy-MM-dd"))
                .rollPolicy(new RollPolicy(5 * 1024 * 1024, 10))
                .retentionPolicy(new RetentionPolicy(10, 7, 50L * 1024 * 1024))
                .installCrashFlush(true)
                .flushOnBackground(true)
                .redactPii(true)
                .build();
        boolean initialized = YoLogBootstrap.initOnce(this, logConfig);
        YoLog.i(TAG, "YoLog bootstrap initOnce=" + initialized + " result=" + YoLogBootstrap.lastResult());

        YoFaultBus.subscribe(event -> YoLog.w("AgentDemoFault",
                "fault severity=" + event.severity()
                        + " domain=" + event.domain()
                        + " code=" + event.code()
                        + " source=" + event.source()
                        + " msg=" + event.message()));

        controller = new AgentDemoController(this);
        YoLog.i(TAG, "AgentDemoController ready");
    }

    @NonNull
    public static AgentDemoController controller() {
        AgentDemoController instance = controller;
        if (instance == null) {
            throw new IllegalStateException("AgentDemoApplication not initialized");
        }
        return instance;
    }
}
