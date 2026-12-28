package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkSseListener;
import com.yovo.lib_common.network.api.NetworkTypedCallback;
import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.model.NetworkCachePolicy;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkLogLevel;
import com.yovo.lib_common.network.model.NetworkProgress;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;
import com.yovo.lib_common.network.model.NetworkSseEvent;
import com.yovo.lib_common.network.model.NetworkWebSocketReconnectPolicy;
import com.yovo.lib_common.network.model.NetworkWebSocketRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

public final class NetworkRefinedFeaturesTest {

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
    public void responseMetricsPopulatedEvenWithoutMetricsListener() {
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("metrics-ok"));
            try (NetworkResponse res = client.execute(NetworkRequest.get("/m").build())) {
                assertNotNull(res.metrics());
                assertEquals(200, res.metrics().statusCode());
                assertEquals("GET", res.metrics().method());
                assertTrue(res.metrics().responseBytes() >= 10L);
            }
        } finally {
            client.close();
        }
    }

    @Test
    public void interceptorSeesResolvedUrlDefaultHeadersQueryParamsAndRunsOnSse() throws Exception {
        List<String> interceptedUrls = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .defaultHeader("X-App", "earbuds")
                .defaultQueryParam("v", "2")
                .redactHeader("X-Secret-Token")
                .logLevel(NetworkLogLevel.HEADERS)
                .logger((tag, msg) -> logs.add(msg))
                .retryPolicy(NetworkRetryPolicy.none())
                .addInterceptor(chain -> {
                    interceptedUrls.add(chain.request().url());
                    assertEquals("earbuds", chain.request().headers().first("X-App"));
                    assertEquals("2", chain.request().queryParams().get("v"));
                    return chain.proceed(chain.request().toBuilder()
                            .header("X-Secret-Token", "top-secret-value")
                            .build());
                })
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
            try (NetworkResponse res = client.execute(NetworkRequest.get("/hello").build())) {
                assertEquals("ok", res.bodyString());
            }
            RecordedRequest httpReq = server.takeRequest();
            assertTrue(httpReq.getPath().startsWith("/hello?v=2"));
            assertTrue(logs.stream().anyMatch(l -> l.contains("X-Secret-Token: ██")));
            assertFalse(logs.stream().anyMatch(l -> l.contains("top-secret-value")));

            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("data: ping\n\n"));
            List<NetworkSseEvent> events = new ArrayList<>();
            client.executeSse(NetworkRequest.get("/stream").build(), events::add);
            assertEquals(1, events.size());
            assertEquals(2, interceptedUrls.size());
            assertTrue(interceptedUrls.get(0).startsWith("http"));
            assertTrue(interceptedUrls.get(1).startsWith("http"));
        } finally {
            client.close();
        }
    }

    @Test
    public void authenticatorRefreshesTokenOn401AndRetries() throws Exception {
        AtomicInteger authCalls = new AtomicInteger();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .retryPolicy(NetworkRetryPolicy.none())
                .authenticator(challenge -> {
                    if (challenge.statusCode() != 401) {
                        return null;
                    }
                    authCalls.incrementAndGet();
                    return NetworkRequest.get(challenge.url())
                            .header("Authorization", "Bearer refreshed-token")
                            .build();
                })
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(401).setBody("expired"));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("unlocked"));
            try (NetworkResponse res = client.execute(
                    NetworkRequest.get("/protected").header("Authorization", "Bearer old").build())) {
                assertEquals(200, res.statusCode());
                assertEquals("unlocked", res.bodyString());
            }
            assertEquals(1, authCalls.get());
            assertEquals("Bearer old", server.takeRequest().getHeader("Authorization"));
            assertEquals("Bearer refreshed-token", server.takeRequest().getHeader("Authorization"));
        } finally {
            client.close();
        }
    }

    @Test
    public void retryListenerIsInvokedOnRetry() {
        List<Integer> codes = new ArrayList<>();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.builder()
                        .maxRetries(2)
                        .initialDelayMillis(0L)
                        .build())
                .retryListener((req, attempt, max, delay, status, cause) -> codes.add(status))
                .sleeper(ms -> {})
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(429));
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(new MockResponse().setResponseCode(200).setBody("done"));
            try (NetworkResponse res = client.execute(NetworkRequest.get(server.url("/r").toString()).build())) {
                assertEquals("done", res.bodyString());
            }
            assertEquals(List.of(429, 503), codes);
        } finally {
            client.close();
        }
    }

    @Test
    public void typedDecoderAndCallbackExecutorWorkAndParseErrorMapsToParseKind() throws Exception {
        AtomicBoolean usedCustomExecutor = new AtomicBoolean();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .retryPolicy(NetworkRetryPolicy.none())
                .callbackExecutor(r -> {
                    usedCustomExecutor.set(true);
                    r.run();
                })
                .build());
        try {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("42"));
            Integer value = client.execute(NetworkRequest.get("/num").build(),
                    res -> Integer.parseInt(res.bodyString().trim()));
            assertEquals(Integer.valueOf(42), value);

            server.enqueue(new MockResponse().setResponseCode(200).setBody("not-a-number"));
            try {
                client.execute(NetworkRequest.get("/bad").build(),
                        res -> Integer.parseInt(res.bodyString().trim()));
                fail("expected PARSE error");
            } catch (NetworkException expected) {
                assertEquals(NetworkErrorKind.PARSE, expected.kind());
            }

            server.enqueue(new MockResponse().setResponseCode(200).setBody("99"));
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<Integer> asyncVal = new AtomicReference<>();
            client.enqueue(
                    NetworkRequest.get("/async").build(),
                    res -> Integer.parseInt(res.bodyString().trim()),
                    new NetworkTypedCallback<>() {
                        @Override
                        public void onSuccess(@NonNull Integer v, @NonNull NetworkResponse response) {
                            asyncVal.set(v);
                            latch.countDown();
                        }

                        @Override
                        public void onFailure(@NonNull NetworkException error) {
                            latch.countDown();
                        }
                    });
            assertTrue(latch.await(3, TimeUnit.SECONDS));
            assertTrue(usedCustomExecutor.get());
            assertEquals(Integer.valueOf(99), asyncVal.get());
        } finally {
            client.close();
        }
    }

    @Test
    public void downloadToFileStreamsAtomicallyWithProgress() throws Exception {
        File dir = Files.createTempDirectory("yo-dl-test").toFile();
        File target = new File(dir, "payload.bin");
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.none())
                .progressRefreshIntervalMillis(0L)
                .build());
        try {
            String payload = "hello-download-".repeat(200);
            server.enqueue(new MockResponse().setResponseCode(200).setBody(payload));
            List<NetworkProgress> progress = new ArrayList<>();
            File saved = client.downloadToFile(
                    NetworkRequest.get(server.url("/file").toString())
                            .downloadProgressListener(progress::add)
                            .build(),
                    target);
            assertEquals(target, saved);
            assertEquals(payload, Files.readString(target.toPath(), StandardCharsets.UTF_8));
            assertTrue(progress.stream().anyMatch(NetworkProgress::done));
        } finally {
            client.close();
            target.delete();
            dir.delete();
        }
    }

    @Test
    public void noCacheModeBypassesOkHttpDiskCache() throws Exception {
        File cacheDir = Files.createTempDirectory("yo-http-cache-test").toFile();
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .httpCache(cacheDir, 1024 * 1024)
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
        try {
            String url = server.url("/cached").toString();
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Cache-Control", "max-age=3600")
                    .setBody("v1"));
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Cache-Control", "max-age=3600")
                    .setBody("v2"));

            try (NetworkResponse r1 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.httpStandard()).build())) {
                assertEquals("v1", r1.bodyString());
            }
            try (NetworkResponse r2 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.httpStandard()).build())) {
                assertEquals("v1", r2.bodyString());
                assertTrue(r2.fromCache());
            }
            try (NetworkResponse r3 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.noCache()).build())) {
                assertEquals("v2", r3.bodyString());
                assertFalse(r3.fromCache());
            }
            assertEquals(2, server.getRequestCount());
        } finally {
            client.close();
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            cacheDir.delete();
        }
    }

    @Test
    public void webSocketAutoReconnectsAfterServerDropAndStopsOnLocalClose() throws Exception {
        AtomicInteger opens = new AtomicInteger();
        CountDownLatch reconnected = new CountDownLatch(2);
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                webSocket.close(1011, "drop");
            }

            @Override
            public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                webSocket.close(code, reason);
            }
        }));
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                webSocket.close(code, reason);
            }
        }));

        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .webSocketReconnectPolicy(NetworkWebSocketReconnectPolicy.builder()
                        .maxReconnectAttempts(2)
                        .initialDelayMillis(50L)
                        .maxDelayMillis(200L)
                        .build())
                .build());
        try {
            Object tag = new Object();
            NetworkWebSocket ws = client.openWebSocket(
                    NetworkWebSocketRequest.builder(server.url("/ws").toString()).tag(tag).build(),
                    new NetworkWebSocketListener() {
                        @Override
                        public void onOpen(@NonNull NetworkWebSocket webSocket, int statusCode,
                                           @NonNull com.yovo.lib_common.network.model.NetworkHeaders headers) {
                            opens.incrementAndGet();
                            reconnected.countDown();
                        }
                    });
            assertTrue(client.activeCallCount() >= 1);
            assertTrue(reconnected.await(3, TimeUnit.SECONDS));
            assertEquals(2, opens.get());
            ws.close();
            assertEquals(0, client.activeCallCount());
            assertFalse(client.isClosed());
            client.close();
            assertTrue(client.isClosed());
        } finally {
            client.close();
        }
    }
}
