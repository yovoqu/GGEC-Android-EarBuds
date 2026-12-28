package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoBatch;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CallRegistry;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.retrieval.YoBatchJob;
import com.yovo.lib_ai.retrieval.YoBatchRequest;
import com.yovo.lib_ai.retrieval.YoBatchResult;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.List;

/**
 * 批量任务的阻塞实现。OpenAI / Qwen 走 {@code /v1/batches}，Anthropic 走 {@code /v1/messages/batches}。
 */
public final class BatchResource implements YoBatch {

    public enum Dialect {
        OPENAI("/v1/batches", false),
        ANTHROPIC("/v1/messages/batches", true),
        QWEN("/v1/batches", false);

        private final String path;
        private final boolean anthropic;

        Dialect(String path, boolean anthropic) {
            this.path = path;
            this.anthropic = anthropic;
        }

        @NonNull
        public String path() {
            return path;
        }

        public boolean anthropic() {
            return anthropic;
        }
    }

    private final AiNetworkPort port;
    private final YoServiceTarget target;
    private final CallRegistry registry;
    private final Dialect dialect;

    public BatchResource(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull CallRegistry registry,
            @NonNull Dialect dialect) {
        this.port = port;
        this.target = target;
        this.registry = registry;
        this.dialect = dialect;
    }

    @NonNull
    @Override
    public YoBatchJob submit(@NonNull YoBatchRequest request) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            JSONObject body;
            try {
                body = BatchCodec.encodeSubmit(request, dialect.anthropic());
            } catch (JSONException exception) {
                throw new YoAiProtocolException("Failed to encode batch request", null, exception);
            }
            AiHttpResponse response = RetrievalCalls.json(port, target, "POST", dialect.path(), body, token);
            ProtocolSupport.requireSuccess(response);
            return BatchCodec.decodeJob(response.bodyString(), dialect.anthropic());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public YoBatchJob retrieve(@NonNull String batchId) {
        return get(batchId, "");
    }

    @NonNull
    @Override
    public YoBatchJob cancel(@NonNull String batchId) {
        return get(batchId, "/cancel");
    }

    @NonNull
    private YoBatchJob get(@NonNull String batchId, @NonNull String suffix) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.json(
                    port, target, suffix.isEmpty() ? "GET" : "POST",
                    dialect.path() + "/" + encode(batchId) + suffix, null, token);
            ProtocolSupport.requireSuccess(response);
            return BatchCodec.decodeJob(response.bodyString(), dialect.anthropic());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public List<YoBatchJob> list() {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.json(port, target, "GET", dialect.path(), null, token);
            ProtocolSupport.requireSuccess(response);
            return BatchCodec.decodeList(response.bodyString(), dialect.anthropic());
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    @Override
    public List<YoBatchResult> results(@NonNull String batchId) {
        YoBatchJob job = retrieve(batchId);
        String jsonl;
        if (job.outputFileId() != null) {
            jsonl = fetch("/v1/files/" + encode(job.outputFileId()) + "/content");
        } else if (job.resultsUrl() != null) {
            jsonl = fetch(job.resultsUrl());
        } else {
            jsonl = fetch(dialect.path() + "/" + encode(batchId) + "/results");
        }
        return BatchCodec.decodeResultsJsonl(jsonl);
    }

    @NonNull
    private String fetch(@NonNull String pathOrUrl) {
        CancelToken token = new CancelToken();
        registry.register(token);
        try {
            AiHttpResponse response = RetrievalCalls.raw(port, target, "GET", pathOrUrl, token);
            ProtocolSupport.requireSuccess(response);
            return response.bodyString();
        } finally {
            registry.unregister(token);
        }
    }

    @NonNull
    private static String encode(@Nullable String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("batchId is required");
        }
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException error) {
            throw new IllegalStateException("UTF-8 not supported", error);
        }
    }
}
