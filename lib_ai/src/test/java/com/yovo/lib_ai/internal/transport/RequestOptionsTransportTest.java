package com.yovo.lib_ai.internal.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.lib_ai.api.YoRequestOptions;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.LibCommonNetworkProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

public class RequestOptionsTransportTest {

    private MockWebServer server;
    private AiNetworkPort port;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        port = LibCommonNetworkProvider.create(5_000, 5_000, 5_000, 0, 0, 0, false, Thread::sleep);
    }

    @After
    public void tearDown() throws Exception {
        port.close();
        server.shutdown();
    }

    @Test
    public void writesIdempotencyKeyHeader() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        AiHttpRequest request = AiHttpRequest.builder("POST", server.url("/x").toString())
                .header("Content-Type", "application/json")
                .jsonBody("{}")
                .timeoutMillis(5_000L)
                .idempotencyKey("idem-123")
                .cancellation(new CancelToken())
                .build();
        AiHttpResponse response = port.execute(request);
        assertEquals(200, response.statusCode());
        RecordedRequest recorded = server.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("idem-123", recorded.getHeader("Idempotency-Key"));
    }

    @Test
    public void perRequestTimeoutInterruptsLongCall() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{}")
                .setBodyDelay(800, TimeUnit.MILLISECONDS));
        AiHttpRequest request = AiHttpRequest.builder("POST", server.url("/slow").toString())
                .header("Content-Type", "application/json")
                .jsonBody("{}")
                .timeoutMillis(100L)
                .cancellation(new CancelToken())
                .build();
        try {
            port.execute(request);
            fail("expected timeout");
        } catch (YoAiTransportException exception) {
            assertEquals(YoAiErrorKind.TIMEOUT, YoAiErrors.kindOf(exception));
        }
    }

    @Test
    public void optionsBuilderRejectsNonPositiveTimeout() {
        try {
            YoRequestOptions.builder().timeoutMillis(0L).build();
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("timeoutMillis"));
        }
    }

    @Test
    public void optionsHeadersAreDefensiveCopies() {
        Map<String, String> base = new LinkedHashMap<>();
        base.put("X-Base", "1");
        YoRequestOptions options = YoRequestOptions.builder().header("X-Extra", "2").build();
        base.putAll(options.headers());
        assertEquals("2", base.get("X-Extra"));
        assertEquals("1", base.get("X-Base"));
    }
}
