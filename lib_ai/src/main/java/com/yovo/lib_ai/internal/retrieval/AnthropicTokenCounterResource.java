package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoTokenCounter;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;
import com.yovo.lib_ai.retrieval.YoTokenCountResult;

import org.json.JSONException;
import org.json.JSONObject;

/** Anthropic {@code POST /v1/messages/count_tokens}。 */
public final class AnthropicTokenCounterResource implements YoTokenCounter {

    public static final String PATH = "/v1/messages/count_tokens";

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;

    public AnthropicTokenCounterResource(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull CallRegistry registry) {
        this.port = port;
        this.target = target;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoTokenCountResult count(@NonNull YoTokenCountRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            JSONObject body;
            try {
                body = TokenCodec.encodeAnthropic(request);
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode token count request", null, exception);
            }
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", PATH, body, token);
            ProtocolSupport.requireSuccess(response);
            return TokenCodec.decode(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }
}
