package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkSseListener;
import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.internal.sse.SseFrameReader;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;
import com.yovo.lib_common.network.model.NetworkSseEvent;
import com.yovo.lib_common.network.model.NetworkWebSocketRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;

public final class NetworkSseAndWebSocketTest {

    private MockWebServer server;
    private NetworkClient client;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        client = YoNetwork.newClient(NetworkClientConfig.builder()
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
    }

    @After
    public void tearDown() throws Exception {
        client.close();
        server.shutdown();
    }

    @Test
    public void sseFrameReaderParsesCommentsMultiLineDataIdRetryAndEofFlush() throws Exception {
        Buffer buffer = new Buffer();
        buffer.writeUtf8("\uFEFF: heartbeat\r\n"
                + "id: 42\r\n"
                + "retry: 1500\r\n"
                + "event: message_start\r\n"
                + "data: {\"a\":1}\r\n"
                + "data: {\"b\":2}\r\n"
                + "\r\n"
                + "data: [DONE]");

        List<NetworkSseEvent> events = new ArrayList<>();
        SseFrameReader.read(buffer, events::add);

        assertEquals(2, events.size());
        assertEquals("42", events.get(0).id());
        assertEquals(Long.valueOf(1500L), events.get(0).retryMillis());
        assertEquals("message_start", events.get(0).event());
        assertEquals("{\"a\":1}\n{\"b\":2}", events.get(0).data());
        assertEquals("42", events.get(1).id());
        assertNull(events.get(1).event());
        assertEquals("[DONE]", events.get(1).data());
    }

    @Test
    public void executeSseStreamsEventsAndReportsHttpFailure() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody("event: delta\ndata: hi\n\ndata: [DONE]\n\n"));

        List<NetworkSseEvent> events = new ArrayList<>();
        AtomicBoolean closed = new AtomicBoolean();
        client.executeSse(NetworkRequest.get(server.url("/sse").toString()).build(), new NetworkSseListener() {
            @Override
            public void onEvent(@NonNull NetworkSseEvent event) {
                events.add(event);
            }

            @Override
            public void onClosed() {
                closed.set(true);
            }
        });
        assertEquals(2, events.size());
        assertTrue(closed.get());

        server.enqueue(new MockResponse().setResponseCode(401).setBody("{\"error\":\"bad key\"}"));
        AtomicReference<NetworkException> failure = new AtomicReference<>();
        client.executeSse(NetworkRequest.get(server.url("/sse-fail").toString()).build(), new NetworkSseListener() {
            @Override
            public void onEvent(@NonNull NetworkSseEvent event) {
            }

            @Override
            public void onFailure(@NonNull NetworkException error) {
                failure.set(error);
            }
        });
        assertEquals(NetworkErrorKind.HTTP, failure.get().kind());
        assertEquals(401, failure.get().statusCode());
        assertTrue(failure.get().responseBody().contains("bad key"));
    }

    @Test
    public void connectWebSocketExchangesMessagesAndPreservesHandshakeHttpError() throws Exception {
        BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                webSocket.send("echo:" + text);
            }

            @Override
            public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                webSocket.close(code, reason);
            }
        }));
        try (NetworkWebSocket ws = client.connectWebSocket(
                NetworkWebSocketRequest.builder(server.url("/ws").toString()).build(),
                new NetworkWebSocketListener() {
                    @Override
                    public void onTextMessage(@NonNull NetworkWebSocket webSocket, @NonNull String text) {
                        incoming.add(text);
                    }
                },
                3_000L)) {
            assertTrue(ws.sendText("ping"));
            assertEquals("echo:ping", incoming.poll(3, TimeUnit.SECONDS));
        }

        server.enqueue(new MockResponse().setResponseCode(403).setBody("denied"));
        try {
            client.connectWebSocket(
                    NetworkWebSocketRequest.builder(server.url("/ws-deny").toString()).build(),
                    new NetworkWebSocketListener() {
                        @Override
                        public void onOpen(@NonNull NetworkWebSocket webSocket, int statusCode, @NonNull NetworkHeaders headers) {
                        }
                    },
                    3_000L);
            fail("Expected HTTP handshake error");
        } catch (NetworkException expected) {
            assertEquals(NetworkErrorKind.HTTP, expected.kind());
            assertEquals(403, expected.statusCode());
        }
    }
}
