package com.yovo.lib_ai.speech;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiMultipartPart;
import com.yovo.lib_ai.provider.lib_common.network.FakeAiNetworkPort;

import org.junit.Test;

import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * 转写链路的单测：
 * - 假 {@link FakeAiNetworkPort}：钉住 multipart 字段编码、结果解码、错误映射与生命周期；
 * - {@link MockWebServer}：端到端验证 `lib_common.network` 的真实 HTTP、重试与读超时不重试策略。
 */
public final class YoWhisperSpeechTest {

    private static final String BASE_URL = "https://api.openai.com";
    private static final String API_KEY = "sk-test";

    @Test
    public void sendsMultipartWavWithBearerAuth() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok",
                        "{\"text\":\"你好。\",\"language\":\"zh\",\"duration\":1.25}"));
        YoWhisperSpeech speech = new YoWhisperSpeech(port);
        byte[] pcm = new byte[]{1, 2, 3, 4, 5, 6};

        YoTranscription result = speech.transcribe(BASE_URL, API_KEY, YoTranscriptionRequest.builder()
                .pcm16(pcm)
                .model("whisper-1")
                .language("zh")
                .prompt("YoAi 耳机")
                .build());

        assertEquals("你好。", result.text());
        assertEquals("zh", result.language());
        assertNotNull(result.durationSeconds());
        assertEquals(1.25, result.durationSeconds(), 0.0001);
        assertTrue(result.rawJson().contains("你好。"));

        AiHttpRequest call = port.onlyRequest();
        assertEquals(BASE_URL + "/v1/audio/transcriptions", call.url());
        assertEquals("Bearer " + API_KEY, call.headers().get("Authorization"));

        List<AiMultipartPart> parts = call.multipartParts();
        AiMultipartPart filePart = findPart(parts, "file");
        assertNotNull(filePart);
        assertEquals(YoTranscriptionRequest.FILENAME, filePart.filename());
        assertEquals("audio/wav", filePart.contentType());
        assertTrue("裸 PCM 应封装为 wav", Arrays.equals(WavEncoder.encode(pcm), filePart.bytesValue()));
        assertEquals("whisper-1", findPart(parts, "model").textValue());
        assertEquals("json", findPart(parts, "response_format").textValue());
        assertEquals("zh", findPart(parts, "language").textValue());
        assertEquals("YoAi 耳机", findPart(parts, "prompt").textValue());
    }

    @Test
    public void omitsOptionalPartsAndSendsWavAsIs() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "{\"text\":\"\"}"));
        YoWhisperSpeech speech = new YoWhisperSpeech(port);
        byte[] wav = WavEncoder.encode(new byte[]{9, 8, 7, 6});

        speech.transcribe(BASE_URL, API_KEY, YoTranscriptionRequest.wav(wav, "whisper-1"));

        List<AiMultipartPart> parts = port.onlyRequest().multipartParts();
        assertNull(findPart(parts, "language"));
        assertNull(findPart(parts, "prompt"));
        assertTrue(Arrays.equals(wav, findPart(parts, "file").bytesValue()));
    }

    @Test
    public void doesNotDuplicateVersionSegmentInUrl() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "{\"text\":\"ok\"}"));
        new YoWhisperSpeech(port).transcribe(BASE_URL + "/v1", API_KEY, request());
        assertEquals(BASE_URL + "/v1/audio/transcriptions", port.onlyRequest().url());
    }

    @Test
    public void treatsEmptyTextAsSilence() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "{\"text\":\"\"}"));
        YoTranscription result = new YoWhisperSpeech(port).transcribe(BASE_URL, API_KEY, request());
        assertEquals("", result.text());
        assertNull(result.language());
        assertNull(result.durationSeconds());
    }

    @Test
    public void acceptsDurationGivenAsString() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "{\"text\":\"a\",\"duration\":\"2.5\"}"));
        assertEquals(2.5, new YoWhisperSpeech(port).transcribe(BASE_URL, API_KEY, request()).durationSeconds(), 0.0001);
    }

    @Test
    public void failsWhenResponseHasNoTextField() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "{\"language\":\"zh\"}"));
        YoAiException failure = failure(new YoWhisperSpeech(port));
        assertTrue(failure instanceof YoAiProtocolException);
        assertEquals(YoAiErrorKind.PROTOCOL, YoAiErrors.kindOf(failure));
    }

    @Test
    public void failsWhenResponseIsNotJson() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(200, "req_ok", "<html>oops</html>"));
        assertEquals(YoAiErrorKind.PROTOCOL, YoAiErrors.kindOf(failure(new YoWhisperSpeech(port))));
    }

    @Test
    public void mapsUnauthorizedWithoutRetrying() {
        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.json(401, "req_1",
                        "{\"error\":{\"message\":\"bad key\",\"type\":\"authentication_error\"}}"));
        YoAiException failure = failure(new YoWhisperSpeech(port));
        assertTrue(failure instanceof YoAiHttpException);
        YoAiHttpException http = (YoAiHttpException) failure;
        assertEquals(401, http.statusCode());
        assertEquals("req_1", http.requestId());
        assertEquals("bad key", http.getMessage());
        assertEquals(YoAiErrorKind.AUTHENTICATION, YoAiErrors.kindOf(failure));
        assertEquals(1, port.requests.size());
        assertFalse(String.valueOf(http.responseBody()).contains(API_KEY));
    }

    @Test
    public void mapsReadTimeoutAndCancelledCorrectly() {
        FakeAiNetworkPort timeoutPort = new FakeAiNetworkPort()
                .fail(new YoAiTransportException("timeout", new SocketTimeoutException("read timed out")));
        assertEquals(YoAiErrorKind.TIMEOUT, YoAiErrors.kindOf(failure(new YoWhisperSpeech(timeoutPort))));

        FakeAiNetworkPort cancelPort = new FakeAiNetworkPort()
                .fail(YoAiTransportException.cancelled(null));
        assertEquals(YoAiErrorKind.CANCELLED, YoAiErrors.kindOf(failure(new YoWhisperSpeech(cancelPort))));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsBlankApiKeyBeforeSending() {
        FakeAiNetworkPort port = new FakeAiNetworkPort();
        try {
            new YoWhisperSpeech(port).transcribe(BASE_URL, "  ", request());
        } finally {
            assertEquals(0, port.requests.size());
        }
    }

    @Test
    public void refusesWorkAfterClose() {
        FakeAiNetworkPort port = new FakeAiNetworkPort();
        YoWhisperSpeech speech = new YoWhisperSpeech(port);
        speech.close();
        assertTrue(port.closed);
        try {
            speech.transcribe(BASE_URL, API_KEY, request());
            throw new AssertionError("closed instance should not send");
        } catch (IllegalStateException expected) {
            assertEquals(0, port.requests.size());
        }
    }

    @Test
    public void roundTripsOverRealHttp() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"text\":\"真实网络\",\"language\":\"zh\"}"));
            try (YoWhisperSpeech speech = YoWhisperSpeech.builder().initialRetryDelayMillis(0).build()) {
                YoTranscription result = speech.transcribe(
                        server.url("/").toString(),
                        API_KEY,
                        YoTranscriptionRequest.pcm16(new byte[]{0, 0, 0, 0}, "whisper-1"));

                assertEquals("真实网络", result.text());
                RecordedRequest recorded = server.takeRequest();
                assertEquals("/v1/audio/transcriptions", recorded.getPath());
                assertEquals("Bearer " + API_KEY, recorded.getHeader("Authorization"));
                assertTrue(recorded.getHeader("Content-Type").startsWith("multipart/form-data; boundary="));
                assertTrue(recorded.getBody().readUtf8()
                        .contains("name=\"file\"; filename=\"" + YoTranscriptionRequest.FILENAME + "\""));
            }
        }
    }

    @Test
    public void retriesRateLimitAndServerErrorOverRealHttp() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Retry-After", "0")
                    .setBody("{\"error\":{\"message\":\"slow down\",\"type\":\"rate_limit\"}}"));
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(new MockResponse().setBody("{\"text\":\"第三次成功\"}"));
            try (YoWhisperSpeech speech = YoWhisperSpeech.builder()
                    .maxRetries(2)
                    .initialRetryDelayMillis(0)
                    .build()) {
                assertEquals("第三次成功", speech.transcribe(
                        server.url("/").toString(), API_KEY, request()).text());
            }
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test
    public void doesNotRetryReadTimeoutOverRealHttp() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setBody("{\"text\":\"late\"}")
                    .setBodyDelay(500, TimeUnit.MILLISECONDS));
            try (YoWhisperSpeech speech = YoWhisperSpeech.builder()
                    .maxRetries(2)
                    .readTimeoutMillis(120)
                    .initialRetryDelayMillis(0)
                    .build()) {
                YoAiException failure = failure(speech, server.url("/").toString());
                assertEquals(YoAiErrorKind.TIMEOUT, YoAiErrors.kindOf(failure));
            }
            assertEquals(1, server.getRequestCount());
        }
    }

    private static AiMultipartPart findPart(List<AiMultipartPart> parts, String name) {
        for (AiMultipartPart part : parts) {
            if (name.equals(part.name())) {
                return part;
            }
        }
        return null;
    }

    private static YoTranscriptionRequest request() {
        return YoTranscriptionRequest.wav(new byte[]{1, 2, 3, 4}, "whisper-1");
    }

    private static YoAiException failure(YoWhisperSpeech speech) {
        return failure(speech, BASE_URL);
    }

    private static YoAiException failure(YoWhisperSpeech speech, String baseUrl) {
        try {
            speech.transcribe(baseUrl, API_KEY, request());
        } catch (YoAiException expected) {
            return expected;
        }
        throw new AssertionError("expected the request to fail");
    }
}
