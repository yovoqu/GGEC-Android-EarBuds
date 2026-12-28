package com.yovo.lib_ai.internal.gemini;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoGeminiContent;
import com.yovo.lib_ai.api.YoRequestOptions;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.gemini.YoGeminiPart;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiStreamListener;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.internal.runtime.OrderedCallbacks;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.AiSseEvent;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gemini {@code :generateContent} 与 {@code :streamGenerateContent?alt=sse} 资源实现。
 */
public final class GeminiContentResource implements YoGeminiContent {

    private final AiNetworkPort transport;
    private final YoServiceTarget target;
    private final Executor network;
    private final OrderedCallbacks callbacks;
    private final CallRegistry registry;

    public GeminiContentResource(
            @NonNull AiNetworkPort transport,
            @NonNull YoServiceTarget target,
            @NonNull Executor network,
            @NonNull OrderedCallbacks callbacks,
            @NonNull CallRegistry registry) {
        this.transport = transport;
        this.target = target;
        this.network = network;
        this.callbacks = callbacks;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoGeminiResponse generate(@NonNull YoGeminiRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = transport.execute(spec(request, false, token));
            ProtocolSupport.requireSuccess(response);
            return GeminiCodec.decodeResponse(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public YoAiCall stream(@NonNull YoGeminiRequest request, @NonNull YoGeminiStreamListener listener) {
        CancelToken token = new CancelToken();
        registry.register(token);
        AtomicBoolean settled = new AtomicBoolean();
        network.execute(() -> {
            try {
                read(request, listener, token, settled);
            } catch (RuntimeException exception) {
                ProtocolSupport.fail(callbacks, token, settled, listener::onFailure, ProtocolSupport.asAi(exception));
            } finally {
                registry.unregister(token);
            }
        });
        return token::cancel;
    }

    private void read(
            YoGeminiRequest request,
            YoGeminiStreamListener listener,
            CancelToken token,
            AtomicBoolean settled) {
        GeminiAccumulator accumulator = new GeminiAccumulator();
        try {
            AiHttpResponse response = transport.streamSse(
                    spec(request, true, token),
                    event -> onEvent(event, listener, token, accumulator, settled));
            if (!response.isSuccessful()) {
                ProtocolSupport.fail(
                        callbacks,
                        token,
                        settled,
                        listener::onFailure,
                        ProtocolSupport.httpException(response));
                return;
            }
            if (token.isCancelled() || settled.get()) {
                return;
            }
            if (!settled.compareAndSet(false, true)) {
                return;
            }
            YoGeminiResponse completed = accumulator.toResponse();
            callbacks.submit(() -> listener.onComplete(completed));
        } catch (Exception exception) {
            if (!token.isCancelled()) {
                ProtocolSupport.fail(callbacks, token, settled, listener::onFailure, ProtocolSupport.asAi(exception));
            }
        }
    }

    private void onEvent(
            AiSseEvent event,
            YoGeminiStreamListener listener,
            CancelToken token,
            GeminiAccumulator accumulator,
            AtomicBoolean settled) {
        if (token.isCancelled() || settled.get()) {
            return;
        }
        String data = event.data().trim();
        if (data.isEmpty() || "[DONE]".equals(data)) {
            return;
        }
        YoGeminiResponse chunk = GeminiCodec.decodeResponse(data);
        accumulator.add(chunk);
        callbacks.submit(() -> {
            if (token.isCancelled()) {
                return;
            }
            listener.onChunk(chunk);
            for (YoGeminiPart part : chunk.parts()) {
                if (part.type() == YoGeminiPart.Type.THOUGHT && part.text() != null && !part.text().isEmpty()) {
                    listener.onThoughtDelta(part.text());
                } else if (part.type() == YoGeminiPart.Type.TEXT && part.text() != null && !part.text().isEmpty()) {
                    listener.onTextDelta(part.text());
                } else if (part.type() == YoGeminiPart.Type.FUNCTION_CALL) {
                    listener.onFunctionCall(part);
                }
            }
        });
    }

    private AiHttpRequest spec(YoGeminiRequest request, boolean stream, CancelToken token) {
        try {
            JSONObject body = GeminiCodec.encodeGenerateRequest(request);
            String path = stream
                    ? WirePaths.geminiStreamGenerateContent(request.model())
                    : WirePaths.geminiGenerateContent(request.model());
            Map<String, String> headers =
                    new LinkedHashMap<>(ProtocolSupport.jsonHeaders(target.headers(), stream));
            YoRequestOptions options = request.requestOptions();
            if (options != null) {
                headers.putAll(options.headers());
            }
            return AiHttpRequest.builder("POST", ProtocolSupport.url(target.baseUrl(), path))
                    .headers(headers)
                    .jsonBody(body.toString())
                    .timeoutMillis(options == null ? null : options.timeoutMillis())
                    .idempotencyKey(options == null ? null : options.idempotencyKey())
                    .cancellation(token)
                    .build();
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Failed to encode Gemini request", null, exception);
        }
    }
}
