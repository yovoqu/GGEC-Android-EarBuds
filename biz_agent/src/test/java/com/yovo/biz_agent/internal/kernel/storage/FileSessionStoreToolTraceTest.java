package com.yovo.biz_agent.internal.kernel.storage;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;
import java.util.Map;

public final class FileSessionStoreToolTraceTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void roundTripsToolTraceContentPartLosslessly() throws Exception {
        FileSessionStore store = new FileSessionStore(tmp.newFolder("agent_store"), () -> 1_000L, AgentLogger.SILENT);
        ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                "call_1",
                "ep__node__get_device_info",
                "get_device_info",
                ToolCategory.ENDPOINT_TELEMETRY,
                ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{\"detail\":true}", "{\"battery\":88}", "battery=88"),
                null,
                new ContentPart.ToolTrace.Metrics(500L, 145L, 1));
        AgentMessage msg = new AgentMessage(
                "m_tool_1",
                AgentMessage.Role.TOOL,
                List.of(trace, new ContentPart.ToolOutput("call_1", "ep__node__get_device_info", "{\"battery\":88}", false)),
                AgentMessage.Status.COMPLETE,
                "yobot",
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                500L,
                645L);
        store.save(new AgentSessionRecord("s_trace", "yobot", "Trace Test", List.of(msg), Map.of(), 500L, 645L, false));

        AgentSessionRecord loaded = store.load("s_trace");
        assertNotNull(loaded);
        assertEquals(1, loaded.messages().size());
        ContentPart firstPart = loaded.messages().get(0).parts().get(0);
        assertTrue(firstPart instanceof ContentPart.ToolTrace);
        assertEquals(trace, firstPart);
    }

    @Test
    public void roundTripsToolPhotoSidecarBlobAndDeletesOnSessionRemoval() throws Exception {
        File rootDir = tmp.newFolder("agent_store_photo");
        FileSessionStore store = new FileSessionStore(rootDir, () -> 2_000L, AgentLogger.SILENT);
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4};
        ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                "call_photo",
                "ep__node__take_photo",
                "take_photo",
                ToolCategory.MEDIA_PERCEPTION,
                ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "ok=true"),
                null,
                new ContentPart.ToolTrace.Metrics(1_000L, 52L, 0));
        AgentMessage msg = new AgentMessage(
                "m_tool_photo",
                AgentMessage.Role.TOOL,
                List.of(
                        trace,
                        new ContentPart.ToolOutput("call_photo", "ep__node__take_photo", "{\"ok\":true}", false),
                        new ContentPart.Image(jpeg, "image/jpeg", 1_052L)),
                AgentMessage.Status.COMPLETE,
                "yobot",
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                1_000L,
                1_052L);
        store.save(new AgentSessionRecord("s_photo", "yobot", "Photo", List.of(msg), Map.of(), 1_000L, 1_052L, false));

        AgentSessionRecord loaded = store.load("s_photo");
        assertNotNull(loaded);
        List<ContentPart> parts = loaded.messages().get(0).parts();
        assertEquals(3, parts.size());
        assertTrue(parts.get(2) instanceof ContentPart.Image);
        ContentPart.Image restoredImg = (ContentPart.Image) parts.get(2);
        assertArrayEquals(jpeg, restoredImg.data());
        assertEquals("image/jpeg", restoredImg.mimeType());
        assertEquals(1_052L, restoredImg.capturedAtMs());

        File mediaDir = new File(new File(rootDir, "sessions"), "media");
        assertTrue(mediaDir.exists());
        File[] blobsBefore = mediaDir.listFiles();
        assertNotNull(blobsBefore);
        assertEquals(1, blobsBefore.length);

        store.delete("s_photo");
        File[] blobsAfter = mediaDir.listFiles();
        assertNotNull(blobsAfter);
        assertFalse(blobsAfter.length > 0);
    }
}
