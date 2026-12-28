package com.yovo.lib_ai.internal.gemini;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoTokenCounter;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.retrieval.RetrievalCalls;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;
import com.yovo.lib_ai.retrieval.YoTokenCountResult;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Gemini {@code POST /v1beta/models/{model}:countTokens} 资源实现。
 */
public final class GeminiTokenCounterResource implements YoTokenCounter {

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;

    public GeminiTokenCounterResource(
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
                body = GeminiCodec.encodeCountTokens(request);
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode Gemini token count request", null, exception);
            }
            String path = WirePaths.geminiCountTokens(request.model());
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", path, body, token);
            ProtocolSupport.requireSuccess(response);
            return GeminiCodec.decodeCountTokens(response.bodyString(), request.model());
        } finally {
            registry.unregister(token);
        }
    }
}
