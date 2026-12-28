package com.yovo.lib_ai.internal.chat;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoChatCompletions;
import com.yovo.lib_ai.chat.YoChatChunk;
import com.yovo.lib_ai.chat.YoChatCompletion;
import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.chat.YoChatStreamListener;
import com.yovo.lib_ai.chat.YoChatPartEncoder;
import com.yovo.lib_ai.chat.YoChatRequestPolicy;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.internal.runtime.OrderedCallbacks;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.AiSseEvent;

import org.json.JSONException;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ChatCompletionsResource implements YoChatCompletions {

    private final AiNetworkPort transport;
    private final YoServiceTarget target;
    private final YoChatPartEncoder partEncoder;
    private final YoChatRequestPolicy policy;
    private final Executor network;
    private final OrderedCallbacks callbacks;
    private final CallRegistry registry;

    public ChatCompletionsResource(
            AiNetworkPort transport,
            YoServiceTarget target,
            YoChatPartEncoder partEncoder,
            YoChatRequestPolicy policy,
            Executor network,
            OrderedCallbacks callbacks,
            CallRegistry registry) {
        this.transport = transport;
        this.target = target;
        this.partEncoder = partEncoder;
        this.policy = policy;
        this.network = network;
        this.callbacks = callbacks;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoChatCompletion complete(@NonNull YoChatCompletionRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = transport.execute(spec(request, false, token));
            ProtocolSupport.requireSuccess(response);
            return ChatCodec.decodeCompletion(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public YoAiCall stream(@NonNull YoChatCompletionRequest request, @NonNull YoChatStreamListener listener) {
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
            YoChatCompletionRequest request,
            YoChatStreamListener listener,
            CancelToken token,
            AtomicBoolean settled) {
        ChatAccumulator accumulator = new ChatAccumulator();
        AtomicBoolean sawDone = new AtomicBoolean();
        try {
            AiHttpResponse response = transport.streamSse(
                    spec(request, true, token),
                    event -> onEvent(event, listener, token, accumulator, sawDone));
            if (!response.isSuccessful()) {
                ProtocolSupport.fail(
                        callbacks,
                        token,
                        settled,
                        listener::onFailure,
                        ProtocolSupport.httpException(
                                response.statusCode(),
                                response.requestId(),
                                response.bodyString()));
                return;
            }
            if (token.isCancelled() || settled.get()) {
                return;
            }
            YoChatCompletion completion = accumulator.toCompletion();
            if (!settled.compareAndSet(false, true)) {
                return;
            }
            callbacks.submit(() -> listener.onComplete(completion));
        } catch (Exception exception) {
            if (token.isCancelled()) {
                return;
            }
            ProtocolSupport.fail(callbacks, token, settled, listener::onFailure, ProtocolSupport.asAi(exception));
        }
    }

    private void onEvent(
            AiSseEvent event,
            YoChatStreamListener listener,
            CancelToken token,
            ChatAccumulator accumulator,
            AtomicBoolean sawDone) {
        if (token.isCancelled() || sawDone.get()) {
            return;
        }
        String data = event.data().trim();
        if ("[DONE]".equals(data)) {
            sawDone.set(true);
            return;
        }
        YoChatChunk chunk = ChatCodec.decodeChunk(data);
        accumulator.add(chunk);
        callbacks.submit(() -> {
            if (!token.isCancelled()) {
                listener.onChunk(chunk);
            }
        });
    }

    private AiHttpRequest spec(YoChatCompletionRequest request, boolean stream, CancelToken token) {
        policy.check(request);
        try {
            org.json.JSONObject body = ChatCodec.encode(request, stream, partEncoder);
            policy.apply(body);
            java.util.Map<String, String> headers =
                    new java.util.LinkedHashMap<>(ProtocolSupport.jsonHeaders(target.headers(), stream));
            com.yovo.lib_ai.api.YoRequestOptions requestOptions = request.requestOptions();
            if (requestOptions != null) {
                headers.putAll(requestOptions.headers());
            }
            return AiHttpRequest.builder("POST", ProtocolSupport.url(target.baseUrl(), WirePaths.CHAT_COMPLETIONS))
                    .headers(headers)
                    .jsonBody(body.toString())
                    .timeoutMillis(requestOptions == null ? null : requestOptions.timeoutMillis())
                    .idempotencyKey(requestOptions == null ? null : requestOptions.idempotencyKey())
                    .cancellation(token)
                    .build();
        } catch (JSONException exception) {
            throw new com.yovo.lib_ai.error.YoAiProtocolException("Failed to encode chat request", null, exception);
        }
    }
}
