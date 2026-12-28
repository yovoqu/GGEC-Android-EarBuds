package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoEmbeddings;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoEmbeddingRequest;
import com.yovo.lib_ai.retrieval.YoEmbeddingResult;

import org.json.JSONException;
import org.json.JSONObject;

/** DashScope 原生 {@code POST /api/v1/services/embeddings/text-embedding/text-embedding}。 */
public final class QwenEmbeddingsResource implements YoEmbeddings {

    public static final String PATH = "/api/v1/services/embeddings/text-embedding/text-embedding";

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;

    public QwenEmbeddingsResource(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull CallRegistry registry) {
        this.port = port;
        this.target = target;
        this.registry = registry;
    }

    @NonNull
    @Override
    public YoEmbeddingResult embed(@NonNull YoEmbeddingRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            JSONObject body;
            try {
                body = EmbeddingCodec.encodeQwen(request);
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode embedding request", null, exception);
            }
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", PATH, body, token);
            ProtocolSupport.requireSuccess(response);
            return EmbeddingCodec.decodeQwen(response.bodyString());
        } finally {
            registry.unregister(token);
        }
    }
}
