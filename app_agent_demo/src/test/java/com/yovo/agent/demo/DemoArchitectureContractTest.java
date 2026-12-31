package com.yovo.agent.demo;

import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeSessionKind;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 验证独立测试 Demo 所依赖的模型归类与 Live / Realtime / Qwen 三路协议隔离契约。
 */
public final class DemoArchitectureContractTest {

    @Test
    public void separatesChatGptRealtimeChatGptLiveAndQwenOmniCleanly() {
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("gpt-realtime"));
        assertEquals(YoModelCategory.LIVE, YoModelInference.categoryOf("gpt-live-1.1"));
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("qwen3.8-omni-flash-realtime"));

        YoRealtimeCapabilities gptRt = YoRealtimeCapabilities.resolve("https://api.openai.com", "gpt-realtime");
        YoRealtimeCapabilities gptLive = YoRealtimeCapabilities.resolve("https://api.openai.com", "gpt-live-1.1");
        YoRealtimeCapabilities qwenRt = YoRealtimeCapabilities.resolve(
                "https://dashscope.aliyuncs.com", "qwen3.8-omni-flash-realtime");

        assertEquals(YoRealtimeDialect.OPENAI_GA, gptRt.dialect());
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, gptRt.sessionKind());
        assertTrue(gptRt.toolCalling());
        assertTrue(gptRt.visionInput());
        assertFalse(gptRt.delegationSupported());

        assertEquals(YoRealtimeDialect.OPENAI_LIVE, gptLive.dialect());
        assertEquals(YoRealtimeSessionKind.FULL_DUPLEX_LIVE, gptLive.sessionKind());
        assertTrue(gptLive.nativeFullDuplex());
        assertTrue(gptLive.delegationSupported());
        assertTrue(gptLive.commentaryAppendSupported());
        assertFalse(gptLive.toolCalling());
        assertFalse(gptLive.visionInput());

        assertEquals(YoRealtimeDialect.QWEN, qwenRt.dialect());
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, qwenRt.sessionKind());
        assertTrue(qwenRt.visionInput());
    }

    @Test
    public void demoToolsDeclareDisplayNamesOutputSchemasAndStrictInputBounds() {
        DemoTools tools = new DemoTools();
        for (ToolExecutor exec : tools.createAll()) {
            assertNotNull("DemoTool must declare displayName: " + exec.spec().name(), exec.spec().displayName());
            assertNotNull("DemoTool must declare outputSchemaJson: " + exec.spec().name(), exec.spec().outputSchemaJson());
            assertTrue("DemoTool schema must set additionalProperties:false: " + exec.spec().name(),
                    exec.spec().parametersJsonSchema().contains("\"additionalProperties\":false"));
        }
    }
}
