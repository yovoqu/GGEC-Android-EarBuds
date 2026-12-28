package com.yovo.lib_ai.internal.gemini;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoEmbeddings;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.retrieval.RetrievalCalls;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoEmbeddingRequest;
import com.yovo.lib_ai.retrieval.YoEmbeddingResult;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Gemini 向量化资源：单条输入走 {@code :embedContent}，多条输入走 {@code :batchEmbedContents}。
 */
public final class GeminiEmbeddingsResource implements YoEmbeddings {

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;

    public GeminiEmbeddingsResource(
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
            boolean batch = request.inputs().size() > 1;
            JSONObject body;
            try {
                body = batch
                        ? GeminiCodec.encodeBatchEmbeddings(request)
                        : GeminiCodec.encodeSingleEmbedding(request);
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode Gemini embedding request", null, exception);
            }
            String path = batch
                    ? WirePaths.geminiBatchEmbedContents(request.model())
                    : WirePaths.geminiEmbedContent(request.model());
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", path, body, token);
            ProtocolSupport.requireSuccess(response);
            return batch
                    ? GeminiCodec.decodeBatchEmbeddings(response.bodyString(), request.model())
                    : GeminiCodec.decodeSingleEmbedding(response.bodyString(), request.model());
        } finally {
            registry.unregister(token);
        }
    }
}
