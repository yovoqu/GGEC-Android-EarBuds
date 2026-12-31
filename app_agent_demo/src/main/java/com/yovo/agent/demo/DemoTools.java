package com.yovo.agent.demo;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.lib_common.log.YoLog;

import org.json.JSONObject;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 独立 Demo 全谱系验证工具集：覆盖只读直执、状态变更、HITL 高危审批与异步后台执行四类工具。
 */
public final class DemoTools {

    private static final String TAG = "DemoTools";

    private final AtomicInteger batteryPercent = new AtomicInteger(87);
    private final AtomicReference<String> lampState = new AtomicReference<>("warm_white@60%");
    private final AtomicInteger telemetryCalls = new AtomicInteger(0);
    private final AtomicInteger lampCalls = new AtomicInteger(0);
    private final AtomicInteger alertCalls = new AtomicInteger(0);
    private final AtomicInteger reportCalls = new AtomicInteger(0);

    @NonNull
    public List<ToolExecutor> createAll() {
        return List.of(
                createTelemetryTool(),
                createLampTool(),
                createHitlAlertTool(),
                createAsyncReportTool());
    }

    public int telemetryCallCount() {
        return telemetryCalls.get();
    }

    public int lampCallCount() {
        return lampCalls.get();
    }

    public int alertCallCount() {
        return alertCalls.get();
    }

    public int reportCallCount() {
        return reportCalls.get();
    }

    @NonNull
    public String currentLampState() {
        return lampState.get();
    }

    @NonNull
    private ToolExecutor createTelemetryTool() {
        String outputSchema = "{\"type\":\"object\",\"properties\":{"
                + "\"battery_percent\":{\"type\":\"integer\"},"
                + "\"temperature_c\":{\"type\":\"number\"},"
                + "\"lamp_state\":{\"type\":\"string\"},"
                + "\"call_count\":{\"type\":\"integer\"}"
                + "},\"required\":[\"battery_percent\",\"temperature_c\",\"lamp_state\",\"call_count\"]}";
        ToolSpec spec = new ToolSpec(
                "demo_device_telemetry",
                "Read simulated wearable telemetry including battery percentage, temperature, and lamp state.",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(),
                "读取模拟设备状态",
                outputSchema,
                true);
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                int count = telemetryCalls.incrementAndGet();
                JSONObject res = new JSONObject();
                try {
                    res.put("battery_percent", batteryPercent.get());
                    res.put("temperature_c", 31.4);
                    res.put("lamp_state", lampState.get());
                    res.put("call_count", count);
                } catch (Exception ignored) {
                }
                YoLog.i(TAG, "demo_device_telemetry executed -> " + res);
                callback.accept(ToolOutcome.Respond.json(res.toString()));
            }
        };
    }

    @NonNull
    private ToolExecutor createLampTool() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"color\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Lamp color name\"},"
                + "\"brightness\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":100,\"description\":\"Brightness 0-100\"}"
                + "},\"required\":[\"color\"],\"additionalProperties\":false}";
        String outputSchema = "{\"type\":\"object\",\"properties\":{"
                + "\"ok\":{\"type\":\"boolean\"},"
                + "\"lamp_state\":{\"type\":\"string\"}"
                + "},\"required\":[\"ok\",\"lamp_state\"]}";
        ToolSpec spec = new ToolSpec(
                "demo_set_lamp_state",
                "Change the simulated desk lamp color and brightness.",
                schema,
                ToolCategory.ENDPOINT_CONTROL,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(),
                "调节模拟台灯",
                outputSchema,
                false);
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                lampCalls.incrementAndGet();
                String color = "blue";
                int brightness = 80;
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    color = args.optString("color", color);
                    brightness = args.optInt("brightness", brightness);
                } catch (Exception ignored) {
                }
                String next = color + "@" + brightness + "%";
                lampState.set(next);
                JSONObject res = new JSONObject();
                try {
                    res.put("ok", true);
                    res.put("lamp_state", next);
                } catch (Exception ignored) {
                }
                YoLog.i(TAG, "demo_set_lamp_state executed -> " + res);
                callback.accept(ToolOutcome.Respond.json(res.toString()));
            }
        };
    }

    @NonNull
    private ToolExecutor createHitlAlertTool() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"recipient\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Target contact or channel\"},"
                + "\"message\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Alert message text\"}"
                + "},\"required\":[\"recipient\",\"message\"],\"additionalProperties\":false}";
        String outputSchema = "{\"type\":\"object\",\"properties\":{"
                + "\"sent\":{\"type\":\"boolean\"},"
                + "\"approval_verified\":{\"type\":\"boolean\"},"
                + "\"count\":{\"type\":\"integer\"},"
                + "\"args\":{\"type\":\"string\"}"
                + "},\"required\":[\"sent\",\"approval_verified\",\"count\"]}";
        ToolSpec spec = new ToolSpec(
                "demo_send_external_alert",
                "Send an external notification alert to a contact. Requires explicit human-in-the-loop approval.",
                schema,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.ACTION_OPEN_WORLD,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                15_000L,
                Set.of(),
                "发送外部告警通知",
                outputSchema,
                false);
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                int count = alertCalls.incrementAndGet();
                JSONObject res = new JSONObject();
                try {
                    res.put("sent", true);
                    res.put("approval_verified", true);
                    res.put("count", count);
                    res.put("args", argumentsJson);
                } catch (Exception ignored) {
                }
                YoLog.i(TAG, "demo_send_external_alert executed AFTER HITL approval -> " + res);
                callback.accept(ToolOutcome.Respond.json(res.toString()));
            }
        };
    }

    @NonNull
    private ToolExecutor createAsyncReportTool() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"topic\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Topic to analyze\"}"
                + "},\"required\":[\"topic\"],\"additionalProperties\":false}";
        String outputSchema = "{\"type\":\"object\",\"properties\":{"
                + "\"ok\":{\"type\":\"boolean\"},"
                + "\"summary\":{\"type\":\"string\"}"
                + "},\"required\":[\"ok\",\"summary\"]}";
        ToolSpec spec = new ToolSpec(
                "demo_analyze_long_report",
                "Run an asynchronous background analysis task on a topic and return a concise summary.",
                schema,
                ToolCategory.PERSONAL_DATA,
                ToolExecutionClass.ASYNC_BACKGROUND,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                10_000L,
                Set.of(),
                "后台深度报告分析",
                outputSchema,
                true);
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                new Thread(() -> {
                    try {
                        Thread.sleep(900L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    int count = reportCalls.incrementAndGet();
                    JSONObject res = new JSONObject();
                    try {
                        res.put("ok", true);
                        res.put("summary", "Background analysis #" + count + " completed cleanly.");
                    } catch (Exception ignored) {
                    }
                    YoLog.i(TAG, "demo_analyze_long_report completed -> " + res);
                    callback.accept(ToolOutcome.Respond.json(res.toString()));
                }, "demo-async-tool").start();
            }
        };
    }
}
