package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoModeration;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoModerationRequest;
import com.yovo.lib_ai.retrieval.YoModerationResult;

import org.json.JSONException;
import org.json.JSONObject;

/** OpenAI {@code POST /v1/moderations}。 */
public final class OpenAiModerationResource implements YoModeration {

    public static final String PATH = "/v1/moderations";

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;

    public OpenAiModerationResource(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull CallRegistry registry) {
        this.port = port;
        this.target = target;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoModerationResult moderate(@NonNull YoModerationRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            JSONObject body;
            try {
                body = ModerationCodec.encode(request);
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode moderation request", null, exception);
            }
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", PATH, body, token);
            ProtocolSupport.requireSuccess(response);
            return ModerationCodec.decode(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }
}
