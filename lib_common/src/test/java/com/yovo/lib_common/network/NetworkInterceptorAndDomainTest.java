package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkLogLevel;
import com.yovo.lib_common.network.model.NetworkMetrics;
import com.yovo.lib_common.network.model.NetworkProgress;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

public final class NetworkInterceptorAndDomainTest {

    private MockWebServer primary;
    private MockWebServer secondary;

    @Before
    public void setUp() throws Exception {
        primary = new MockWebServer();
        secondary = new MockWebServer();
        primary.start();
        secondary.start();
    }

    @After
    public void tearDown() throws Exception {
        primary.shutdown();
        secondary.shutdown();
    }

    @Test
    public void supportsInterceptorDomainRouterLogRedactionProgressAndMetrics() throws Exception {
        List<String> logs = new ArrayList<>();
        AtomicReference<NetworkMetrics> metricsRef = new AtomicReference<>();
        List<NetworkProgress> uploadEvents = new ArrayList<>();
        List<NetworkProgress> downloadEvents = new ArrayList<>();

        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(primary.url("/").toString())
                .domain("alt", secondary.url("/").toString())
                .logLevel(NetworkLogLevel.HEADERS)
                .logger((tag, msg) -> logs.add(msg))
                .metricsListener(metricsRef::set)
                .retryPolicy(NetworkRetryPolicy.none())
                .addInterceptor(chain -> chain.proceed(
                        chain.request().toBuilder().header("X-Intercepted", "true").build()))
                .progressRefreshIntervalMillis(0L)
                .build());
        try {
            secondary.enqueue(new MockResponse().setResponseCode(200).setBody("from-alt-server"));
            try (NetworkResponse res = client.execute(NetworkRequest.post("/route")
                    .domainName("alt")
                    .header("Authorization", "Bearer super-secret")
                    .jsonBody("{\"msg\":\"hi\"}")
                    .uploadProgressListener(uploadEvents::add)
                    .downloadProgressListener(downloadEvents::add)
                    .build())) {
                assertEquals("from-alt-server", res.bodyString());
            }
            RecordedRequest rec = secondary.takeRequest();
            assertEquals("true", rec.getHeader("X-Intercepted"));
            assertEquals(0, primary.getRequestCount());
            assertTrue(logs.stream().anyMatch(l -> l.contains("Authorization: ██")));
            assertFalse(logs.stream().anyMatch(l -> l.contains("super-secret")));
            assertTrue(uploadEvents.stream().anyMatch(NetworkProgress::done));
            assertTrue(downloadEvents.stream().anyMatch(NetworkProgress::done));
            assertEquals(200, metricsRef.get().statusCode());
        } finally {
            client.close();
        }
    }
}
