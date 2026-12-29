package com.yovo.lib_ai.internal.messages;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoAnthropicMessages;
import com.yovo.lib_ai.messages.YoMessagesPolicy;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.internal.runtime.OrderedCallbacks;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.messages.YoMessage;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageStreamListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MessagesResource implements YoAnthropicMessages {

    private final AiNetworkPort transport;
    private final YoServiceTarget target;
    private final YoMessagesPolicy policy;
    private final Executor network;
    private final OrderedCallbacks callbacks;
    private final CallRegistry registry;

    public MessagesResource(
            AiNetworkPort transport,
            YoServiceTarget target,
            YoMessagesPolicy policy,
            Executor network,
            OrderedCallbacks callbacks,
            CallRegistry registry) {
        this.transport = transport;
        this.target = target;
        this.policy = policy;
        this.network = network;
        this.callbacks = callbacks;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoMessage create(@NonNull YoMessageRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = transport.execute(spec(request, false, token));
            ProtocolSupport.requireSuccess(response);
            return MessagesCodec.decode(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public YoAiCall stream(@NonNull YoMessageRequest request, @NonNull YoMessageStreamListener listener) {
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
            YoMessageRequest request,
            YoMessageStreamListener listener,
            CancelToken token,
            AtomicBoolean settled) {
        MessageAccumulator accumulator = new MessageAccumulator();
        try {
            AiHttpResponse response = transport.streamSse(
                    spec(request, true, token),
                    event -> onEvent(event.data(), listener, token, accumulator, settled));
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
            YoMessage message = accumulator.toMessage();
            callbacks.submit(() -> listener.onComplete(message));
        } catch (Exception exception) {
            if (!token.isCancelled()) {
                ProtocolSupport.fail(callbacks, token, settled, listener::onFailure, ProtocolSupport.asAi(exception));
            }
        }
    }

    private void onEvent(
            String data,
            YoMessageStreamListener listener,
            CancelToken token,
            MessageAccumulator accumulator,
            AtomicBoolean settled) {
        if (token.isCancelled() || settled.get() || data.isBlank()) {
            return;
        }
        try {
            JSONObject event = new JSONObject(data);
            accumulator.apply(event);
            if ("ping".equals(event.optString("type"))) {
                return;
            }
            callbacks.submit(() -> {
                if (!token.isCancelled()) {
                    listener.onEvent(MessagesCodec.decodeEvent(event));
                }
            });
            if (!accumulator.isStop() && !accumulator.isError()) {
                return;
            }
            if (!settled.compareAndSet(false, true)) {
                return;
            }
            if (accumulator.isError()) {
                String message = accumulator.errorMessage();
                JSONObject errorObj = Jsons.optObject(event, "error");
                callbacks.submit(() -> listener.onFailure(
                        ProtocolSupport.streamErrorException(errorObj, message, event.toString())));
                return;
            }
            YoMessage message = accumulator.toMessage();
            callbacks.submit(() -> listener.onComplete(message));
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Invalid Messages event", data, exception);
        }
    }

    private AiHttpRequest spec(YoMessageRequest request, boolean stream, CancelToken token) {
        policy.check(request);
        try {
            return AiHttpRequest.builder("POST", ProtocolSupport.url(target.baseUrl(), WirePaths.MESSAGES))
                    .headers(ProtocolSupport.jsonHeaders(target.headers(), stream))
                    .jsonBody(MessagesCodec.encode(request, stream).toString())
                    .cancellation(token)
                    .build();
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Failed to encode messages request", null, exception);
        }
    }
}
