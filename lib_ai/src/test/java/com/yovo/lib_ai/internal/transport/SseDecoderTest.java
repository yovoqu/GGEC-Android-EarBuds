package com.yovo.lib_ai.internal.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.AiSseEvent;
import com.yovo.lib_ai.provider.lib_common.network.LibCommonNetworkProvider;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

public final class SseDecoderTest {

    @Test
    public void splitsNamedEventsAndJoinsDataLines() throws Exception {
        try (MockWebServer server = new MockWebServer();
             AiNetworkPort port = LibCommonNetworkProvider.create(5_000, 5_000, 5_000, 0, 0, 0, false)) {
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("""
                            : heartbeat
                            event: message_start
                            data: {"a":1}
                            data: {"b":2}

                            data: [DONE]

                            """));
            server.start();

            List<AiSseEvent> events = new ArrayList<>();
            AiHttpRequest request = AiHttpRequest.builder("GET", server.url("/sse").toString())
                    .cancellation(new CancelToken())
                    .build();
            AiHttpResponse response = port.streamSse(request, events::add);
            assertEquals(200, response.statusCode());

            assertEquals(2, events.size());
            assertEquals("message_start", events.get(0).event());
            assertEquals("{\"a\":1}\n{\"b\":2}", events.get(0).data());
            assertNull(events.get(1).event());
            assertEquals("[DONE]", events.get(1).data());
        }
    }
}
