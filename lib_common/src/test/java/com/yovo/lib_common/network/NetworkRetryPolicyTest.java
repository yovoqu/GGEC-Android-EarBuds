package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.model.NetworkCancelToken;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

public final class NetworkRetryPolicyTest {

    private MockWebServer server;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void retriesRetryableStatusesAndRespectsRetryAfterHeaders() {
        List<Long> sleeps = new ArrayList<>();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.builder()
                        .maxRetries(3)
                        .initialDelayMillis(100L)
                        .maxDelayMillis(5_000L)
                        .build())
                .sleeper(sleeps::add)
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(429).addHeader("retry-after-ms", "120"));
            server.enqueue(new MockResponse().setResponseCode(503).addHeader("Retry-After", "1"));
            server.enqueue(new MockResponse().setResponseCode(500));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

            try (NetworkResponse res = client.execute(NetworkRequest.get(server.url("/r").toString()).build())) {
                assertEquals(200, res.statusCode());
                assertEquals("ok", res.bodyString());
            }
            long totalSlept = sleeps.stream().mapToLong(Long::longValue).sum();
            assertEquals(120L + 1000L + 400L, totalSlept);
        } finally {
            client.close();
        }
    }

    @Test
    public void respectsRetryOnTimeoutFalse() {
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.builder()
                        .maxRetries(2)
                        .retryOnTimeout(false)
                        .build())
                .sleeper(ms -> {})
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("slow").setBodyDelay(500, TimeUnit.MILLISECONDS));
            try {
                client.execute(NetworkRequest.get(server.url("/t").toString()).callTimeoutMillis(80L).build());
                fail("expected timeout");
            } catch (NetworkException expected) {
                assertTrue(expected.isTimeout());
                assertEquals(1, server.getRequestCount());
            }
        } finally {
            client.close();
        }
    }

    @Test
    public void cancelsDuringRetryBackoffSleep() {
        NetworkCancelToken token = new NetworkCancelToken();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.builder()
                        .maxRetries(2)
                        .initialDelayMillis(1_000L)
                        .build())
                .sleeper(ms -> token.cancel())
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(500));
            try {
                client.execute(NetworkRequest.get(server.url("/c").toString()).cancelToken(token).build());
                fail("expected cancelled");
            } catch (NetworkException expected) {
                assertEquals(NetworkErrorKind.CANCELLED, expected.kind());
                assertTrue(expected.isCancelled());
            }
        } finally {
            client.close();
        }
    }
}
